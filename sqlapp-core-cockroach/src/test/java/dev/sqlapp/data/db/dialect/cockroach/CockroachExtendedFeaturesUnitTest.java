/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.cockroach.bulk.CockroachSetBasedMigrationSnapshotExecutor;
import dev.sqlapp.data.db.dialect.cockroach.health.CockroachHealthCatalogReader;
import dev.sqlapp.data.db.dialect.cockroach.indexusage.CockroachIndexUsageReader;
import dev.sqlapp.data.db.dialect.cockroach.metadata.CockroachObjectPrivilegeReader;
import dev.sqlapp.data.db.dialect.cockroach.metadata.CockroachRoleMemberReader;
import dev.sqlapp.data.db.dialect.cockroach.metadata.CockroachRoleReader;
import dev.sqlapp.data.db.dialect.cockroach.metadata.CockroachRoutinePrivilegeReader;
import dev.sqlapp.data.db.dialect.cockroach.metadata.CockroachSettingReader;
import dev.sqlapp.data.db.dialect.cockroach.metadata.CockroachTriggerReader;
import dev.sqlapp.data.db.dialect.cockroach.metadata.CockroachUserReader;
import dev.sqlapp.data.db.dialect.cockroach.slowquery.CockroachSlowQueryReader;
import dev.sqlapp.data.db.health.HealthCheckRules;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.*;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotResolver;

class CockroachExtendedFeaturesUnitTest {
	private static final CockroachDB DIALECT = (CockroachDB) DialectResolver.getInstance()
			.getDialect("CockroachDB", 25, 4, null);

	@Test
	void supportsTableRenameAndDeregistersUnsupportedOperations() {
		assertTrue(DIALECT.supportsTableRename());
		var registry = DIALECT.createSqlFactoryRegistry();
		var table = new Table("orders").setSchemaName("public");
		assertThrows(UnsupportedOperationException.class, () -> registry.createSqlRequired(table, SqlType.DEFRAG));
		assertThrows(UnsupportedOperationException.class, () -> registry.createSqlRequired(table, SqlType.DEFRAG_FULL));
		var colPriv = new ColumnPrivilege();
		colPriv.setTableName("orders");
		colPriv.setColumnName("id");
		colPriv.setGranteeName("r1");
		colPriv.setPrivilege("SELECT");
		assertThrows(UnsupportedOperationException.class, () -> registry.createSqlRequired(colPriv, SqlType.GRANT));
		assertThrows(UnsupportedOperationException.class, () -> registry.createSqlRequired(colPriv, SqlType.REVOKE));
		assertFalse(registry.createSqlRequired(table, SqlType.LOCK).isEmpty());
	}

	@Test
	void resolvesCockroachScd2SnapshotExecutor() {
		var executor = SetBasedMigrationSnapshotResolver.resolve(DIALECT);
		assertInstanceOf(CockroachSetBasedMigrationSnapshotExecutor.class, executor);
		assertFalse(executor.supportsCallerTransactionAtomicity());
	}

	@Test
	void exposesSecuritySettingsAndTriggerReaders() {
		var catalogReader = DIALECT.getCatalogReader();
		assertInstanceOf(CockroachRoleReader.class, catalogReader.getRoleReader());
		assertInstanceOf(CockroachUserReader.class, catalogReader.getUserReader());
		assertInstanceOf(CockroachRoleMemberReader.class, catalogReader.getRoleMemberReader());
		assertInstanceOf(CockroachObjectPrivilegeReader.class, catalogReader.getObjectPrivilegeReader());
		assertInstanceOf(CockroachRoutinePrivilegeReader.class, catalogReader.getRoutinePrivilegeReader());
		assertInstanceOf(CockroachSettingReader.class, catalogReader.getSettingReader());
		assertNull(catalogReader.getColumnPrivilegeReader());
		assertInstanceOf(CockroachTriggerReader.class, catalogReader.getSchemaReader().getTriggerReader());
	}

	@Test
	void exposesHealthIndexUsageAndSlowQueryReaders() {
		var health = DIALECT.createHealthCatalogReader();
		assertInstanceOf(CockroachHealthCatalogReader.class, health);
		assertEquals(Set.of(HealthCheckRules.SEQUENCE_USAGE_WARNING.id(), HealthCheckRules.SEQUENCE_USAGE_ERROR.id(),
				HealthCheckRules.INVALID_INDEX.id(), HealthCheckRules.CONSTRAINT_NOT_VALIDATED.id()),
				health.supportedRules());
		assertInstanceOf(CockroachIndexUsageReader.class, DIALECT.createIndexUsageReader());
		assertInstanceOf(CockroachSlowQueryReader.class, DIALECT.createSlowQueryReader());
	}

	@Test
	void generatesProcedureAlterAndRejectsKindMismatch() {
		var registry = DIALECT.createSqlFactoryRegistry();
		var before = new Function("p1").setSchemaName("public").setSpecificName("p1(int8)");
		before.getSpecifics().put("ROUTINE_KIND", "PROCEDURE");
		before.setDefinition("CREATE PROCEDURE public.p1(x INT8) LANGUAGE SQL AS $$ SELECT x; $$");

		var after = (Function) before.clone();
		after.setDefinition("CREATE PROCEDURE public.p1(x INT8) LANGUAGE SQL AS $$ SELECT x + 1; $$");
		var ops = registry.createSql(before.diff(after));
		assertEquals(1, ops.size());
		assertTrue(ops.getFirst().getSqlText().startsWith("CREATE OR REPLACE PROCEDURE "));

		var wrongKind = (Function) before.clone();
		wrongKind.getSpecifics().remove("ROUTINE_KIND");
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(before.diff(wrongKind)));
	}

	@Test
	void generatesListAndRangePartitionDefinitions() {
		var registry = DIALECT.createSqlFactoryRegistry();
		var listTable = new Table("events").setSchemaName("public");
		listTable.getColumns().add(new Column("region").setDataType(DataType.VARCHAR).setNotNull(true));
		listTable.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setNotNull(true));
		listTable.setPrimaryKey("events_pkey", listTable.getColumns().get("region"), listTable.getColumns().get("id"));
		var listPart = new Partitioning();
		listPart.setPartitioningType(PartitioningType.List);
		listPart.getPartitioningColumns().add(new Column("region"));
		listPart.getPartitions().add(new Partition("p_east").setHighValue("('east')"));
		listPart.getPartitions().add(new Partition("p_default").setHighValue("(DEFAULT)"));
		listTable.setPartitioning(listPart);

		String listSql = registry.createSqlRequired(listTable, SqlType.CREATE).getFirst().getSqlText();
		assertTrue(listSql.contains("PARTITION BY LIST (\"region\")"), listSql);
		assertTrue(listSql.contains("PARTITION \"p_east\" VALUES IN ('east')"), listSql);
		assertTrue(listSql.contains("PARTITION \"p_default\" VALUES IN (DEFAULT)"), listSql);

		var rangeTable = new Table("logs").setSchemaName("public");
		rangeTable.getColumns().add(new Column("dt").setDataType(DataType.DATE).setNotNull(true));
		rangeTable.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setNotNull(true));
		rangeTable.setPrimaryKey("logs_pkey", rangeTable.getColumns().get("dt"), rangeTable.getColumns().get("id"));
		var rangePart = new Partitioning();
		rangePart.setPartitioningType(PartitioningType.Range);
		rangePart.getPartitioningColumns().add(new Column("dt"));
		rangePart.getPartitions().add(new Partition("p_2025").setLowValue("(MINVALUE)").setHighValue("('2026-01-01')"));
		rangeTable.setPartitioning(rangePart);

		String rangeSql = registry.createSqlRequired(rangeTable, SqlType.CREATE).getFirst().getSqlText();
		assertTrue(rangeSql.contains("PARTITION BY RANGE (\"dt\")"), rangeSql);
		assertTrue(rangeSql.contains("PARTITION \"p_2025\" VALUES FROM (MINVALUE) TO ('2026-01-01')"), rangeSql);
	}
}
