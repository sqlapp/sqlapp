/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ServiceLoader;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.bigquery.bulk.BigQueryBulkInsertExecutor;
import dev.sqlapp.data.db.dialect.bigquery.bulk.BigQueryBulkInsertProvider;
import dev.sqlapp.data.db.dialect.bigquery.bulk.BigQueryTablePublicationProvider;
import dev.sqlapp.data.db.dialect.bigquery.sql.BigQueryGrantObjectPrivilegeFactory;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.SchemaPrivilege;
import dev.sqlapp.jdbc.bulk.BulkInsertProvider;
import dev.sqlapp.jdbc.bulk.migration.TablePublicationProvider;

class BigQueryBulkAndDclTest {

	private final Dialect dialect = DialectHolder.defaultDialect;

	@Test
	void generatesObjectAndSchemaGrantRevokeDcl() {
		final ObjectPrivilege objPriv = new ObjectPrivilege();
		objPriv.setSchemaName("analytics");
		objPriv.setObjectName("orders");
		objPriv.setPrivilege("roles/bigquery.dataViewer");
		objPriv.setGranteeName("user:alice@example.com");
		objPriv.getSpecifics().put(BigQueryGrantObjectPrivilegeFactory.OBJECT_TYPE, "TABLE");

		final var grantOps = dialect.createSqlFactoryRegistry().createSql(objPriv, SqlType.GRANT);
		assertEquals(1, grantOps.size());
		assertEquals(
				"GRANT `roles/bigquery.dataViewer` ON TABLE `analytics`.`orders` TO 'user:alice@example.com'",
				grantOps.get(0).getSqlText());

		final var revokeOps = dialect.createSqlFactoryRegistry().createSql(objPriv, SqlType.REVOKE);
		assertEquals(1, revokeOps.size());
		assertEquals(
				"REVOKE `roles/bigquery.dataViewer` ON TABLE `analytics`.`orders` FROM 'user:alice@example.com'",
				revokeOps.get(0).getSqlText());

		final SchemaPrivilege schemaPriv = new SchemaPrivilege();
		schemaPriv.setSchemaName("analytics");
		schemaPriv.setPrivilege("roles/bigquery.dataEditor");
		schemaPriv.setGranteeName("group:engineers@example.com");
		final var grantSchema = dialect.createSqlFactoryRegistry().createSql(schemaPriv, SqlType.GRANT);
		assertEquals(
				"GRANT `roles/bigquery.dataEditor` ON SCHEMA `analytics` TO 'group:engineers@example.com'",
				grantSchema.get(0).getSqlText());
		final var revokeSchema = dialect.createSqlFactoryRegistry().createSql(schemaPriv, SqlType.REVOKE);
		assertEquals(
				"REVOKE `roles/bigquery.dataEditor` ON SCHEMA `analytics` FROM 'group:engineers@example.com'",
				revokeSchema.get(0).getSqlText());

		objPriv.getSpecifics().put(BigQueryGrantObjectPrivilegeFactory.OBJECT_TYPE, "FUNCTION");
		assertThrows(IllegalArgumentException.class,
				() -> dialect.createSqlFactoryRegistry().createSql(objPriv, SqlType.GRANT));
	}

	@Test
	void registersBulkInsertAndTablePublicationProviders() {
		final var pub = ServiceLoader.load(TablePublicationProvider.class).stream()
				.map(ServiceLoader.Provider::get)
				.filter(p -> p.supports(dialect))
				.findFirst()
				.orElseThrow();
		assertInstanceOf(BigQueryTablePublicationProvider.class, pub);

		final var bulk = ServiceLoader.load(BulkInsertProvider.class).stream()
				.map(ServiceLoader.Provider::get)
				.filter(p -> p.supports(dialect))
				.findFirst()
				.orElseThrow();
		assertInstanceOf(BigQueryBulkInsertProvider.class, bulk);
		final var executor = bulk.create(dialect);
		assertInstanceOf(BigQueryBulkInsertExecutor.class, executor);
		assertFalse(executor.supportsCallerTransactionAtomicity());
		assertTrue(pub.supports(dialect));

		final var upsert = ServiceLoader.load(dev.sqlapp.jdbc.bulk.BulkUpsertProvider.class).stream()
				.map(ServiceLoader.Provider::get)
				.filter(p -> p.supports(dialect))
				.findFirst()
				.orElseThrow();
		assertFalse(upsert.create(dialect).supportsCallerTransactionAtomicity());

		final var snapshot = ServiceLoader.load(dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotProvider.class)
				.stream()
				.map(ServiceLoader.Provider::get)
				.filter(p -> p.supports(dialect))
				.findFirst()
				.orElseThrow();
		final var snapshotExec = snapshot.create(dialect);
		assertInstanceOf(dev.sqlapp.data.db.dialect.bigquery.bulk.BigQuerySetBasedMigrationSnapshotExecutor.class,
				snapshotExec);
		assertFalse(snapshotExec.supportsCallerTransactionAtomicity());
	}

	@Test
	void inspectsAndDropsDatePartitions() {
		final var inspector = dialect.createPartitionInspector();
		final var ddlFactory = dialect.createPartitionDdlFactory();
		assertTrue(inspector.isAutoPartitioned(new dev.sqlapp.data.schemas.Table("events")));
		assertTrue(ddlFactory.supportedOperations()
				.contains(dev.sqlapp.data.db.maintenance.partition.PartitionOperation.DROP_PARTITION));

		final var table = new dev.sqlapp.data.schemas.Table("events").setSchemaName("analytics");
		table.getSpecifics().put(dev.sqlapp.data.db.dialect.bigquery.sql.BigQueryCreateTableFactory.PARTITION_BY,
				"event_date");
		table.getSpecifics().put(
				dev.sqlapp.data.db.dialect.bigquery.partition.BigQueryPartitionInspector.ACTIVE_PARTITIONS_KEY,
				"20261201\n202612\n__NULL__\n2025");

		assertTrue(inspector.validateTable(table, java.util.List.of(table)).isEmpty());
		final var parts = inspector.partitionsOf(table, java.util.List.of(table));
		assertEquals(3, parts.size());
		assertEquals("20261201", parts.get(0).name());
		assertEquals(java.time.LocalDate.of(2026, 12, 1), parts.get(0).bound().lower().get(0).value());
		assertEquals(java.time.LocalDate.of(2026, 12, 2), parts.get(0).bound().upper().get(0).value());

		final var ops = ddlFactory.dropPartition(table, new dev.sqlapp.data.schemas.Table("20261201"));
		assertEquals(1, ops.size());
		assertEquals(
				"DELETE FROM `analytics`.`events` WHERE event_date >= DATE '2026-12-01' AND event_date < DATE '2026-12-02'",
				ops.get(0).getSqlText());

		final var tsTable = new dev.sqlapp.data.schemas.Table("ts_events").setSchemaName("analytics");
		tsTable.getSpecifics().put(dev.sqlapp.data.db.dialect.bigquery.sql.BigQueryCreateTableFactory.PARTITION_BY,
				"TIMESTAMP_TRUNC(created_at, DAY)");
		final var tsOps = ddlFactory.dropPartition(tsTable, new dev.sqlapp.data.schemas.Table("20261201"));
		assertEquals(
				"DELETE FROM `analytics`.`ts_events` WHERE TIMESTAMP_TRUNC(created_at, DAY) >= TIMESTAMP '2026-12-01 00:00:00+00' AND TIMESTAMP_TRUNC(created_at, DAY) < TIMESTAMP '2026-12-02 00:00:00+00'",
				tsOps.get(0).getSqlText());

		final var bucketTable = new dev.sqlapp.data.schemas.Table("bucket_events").setSchemaName("analytics");
		bucketTable.getSpecifics().put(dev.sqlapp.data.db.dialect.bigquery.sql.BigQueryCreateTableFactory.PARTITION_BY,
				"RANGE_BUCKET(customer_id, GENERATE_ARRAY(0, 100, 10))");
		assertThrows(IllegalArgumentException.class,
				() -> ddlFactory.dropPartition(bucketTable, new dev.sqlapp.data.schemas.Table("0")));
	}
}
