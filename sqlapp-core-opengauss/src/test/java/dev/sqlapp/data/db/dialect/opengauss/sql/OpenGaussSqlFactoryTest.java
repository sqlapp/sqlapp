/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.sql;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.opengauss.OpenGauss;
import dev.sqlapp.data.db.dialect.opengauss.metadata.OpenGaussIndexReader;
import dev.sqlapp.data.db.dialect.opengauss.metadata.OpenGaussMviewReader;
import dev.sqlapp.data.db.dialect.opengauss.metadata.OpenGaussTableReader;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Mview;
import dev.sqlapp.data.schemas.Table;

class OpenGaussSqlFactoryTest {
	private final OpenGauss dialect = dev.sqlapp.data.db.dialect.opengauss.resolver.OpenGaussDialectResolver.dialect(7, 0, 0,
			dev.sqlapp.data.db.dialect.opengauss.OpenGaussSqlCompatibility.PG);

	private Table table() {
		Table table = new Table("t").setSchemaName("s");
		table.getColumns().add("id", c -> c.setDataType(DataType.INT));
		table.getColumns().add("d", c -> c.setDataType(DataType.DATE));
		return table;
	}

	private String create(Object object) {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		return registry.createSql(object, SqlType.CREATE).get(0).getSqlText();
	}

	@Test
	void addsStorageOptionsTablespaceAndPartitionClauseInGrammarOrder() {
		Table table = table().setTableSpaceName("ts").setUnlogged(true);
		table.getSpecifics().put(OpenGaussTableReader.STORAGE_OPTIONS_SPECIFIC, "orientation=column,compresstype=a b");
		table.getSpecifics().put(OpenGaussTableReader.PARTITION_CLAUSE_SPECIFIC,
				"PARTITION BY RANGE (d)\n(\n    PARTITION p1 VALUES LESS THAN (MAXVALUE)\n)");
		String sql = create(table);
		assertTrue(sql.startsWith("CREATE UNLOGGED TABLE s.t"), sql);
		int with = sql.indexOf("WITH (orientation=column, compresstype='a b')");
		int space = sql.indexOf("TABLESPACE ts");
		int partition = sql.indexOf("PARTITION BY RANGE (d)");
		assertTrue(with > 0 && with < space && space < partition, sql);
	}

	@Test
	void fallsBackToFillfactorAndRejectsMalformedOptions() {
		Table table = table();
		table.getSpecifics().put("fillfactor", "70");
		assertTrue(create(table).endsWith("WITH (fillfactor=70)"), create(table));
		table.getSpecifics().put(OpenGaussTableReader.STORAGE_OPTIONS_SPECIFIC, "orientation");
		assertThrows(IllegalArgumentException.class, () -> create(table));
		table.getSpecifics().put(OpenGaussTableReader.STORAGE_OPTIONS_SPECIFIC, "bad key=1");
		assertThrows(IllegalArgumentException.class, () -> create(table));
	}

	@Test
	void writesLocalGlobalAndInclude() {
		Table table = table();
		Index local = new Index("ix_local").setTableName("t");
		local.setSchemaName("s");
		local.getColumns().add("id");
		local.getSpecifics().put(OpenGaussIndexReader.PARTITIONING_SPECIFIC, "LOCAL(PARTITION p1_ix, PARTITION p2_ix)");
		table.getIndexes().add(local);
		Index global = new Index("ix_global").setTableName("t");
		global.setSchemaName("s");
		global.getColumns().add("d");
		global.getIncludedColumns().add("id");
		global.getSpecifics().put(OpenGaussIndexReader.PARTITIONING_SPECIFIC, "GLOBAL");
		table.getIndexes().add(global);
		String localSql = create(table.getIndexes().get("ix_local"));
		assertTrue(localSql.endsWith(") LOCAL(PARTITION p1_ix, PARTITION p2_ix)"), localSql);
		String globalSql = create(table.getIndexes().get("ix_global"));
		assertTrue(globalSql.indexOf("GLOBAL") < globalSql.indexOf("INCLUDE"), globalSql);
		global.getSpecifics().put(OpenGaussIndexReader.PARTITIONING_SPECIFIC, "SOMETIMES");
		assertThrows(IllegalArgumentException.class, () -> create(table.getIndexes().get("ix_global")));
		global.getSpecifics().put(OpenGaussIndexReader.PARTITIONING_SPECIFIC, "GLOBAL");
		global.setWhere("d > now()");
		assertThrows(IllegalArgumentException.class, () -> create(table.getIndexes().get("ix_global")));
	}

	@Test
	void writesIncrementalMaterializedViews() {
		Mview view = new Mview("mv");
		view.setSchemaName("s");
		view.setStatement("SELECT 1");
		assertTrue(create(view).startsWith("CREATE MATERIALIZED VIEW s.mv"), create(view));
		view.getSpecifics().put(OpenGaussMviewReader.INCREMENTAL_SPECIFIC, "true");
		assertTrue(create(view).startsWith("CREATE INCREMENTAL MATERIALIZED VIEW s.mv"), create(view));
		view.getSpecifics().put(OpenGaussMviewReader.INCREMENTAL_SPECIFIC, "yes");
		assertThrows(IllegalArgumentException.class, () -> create(view));
	}
}
