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
	}
}
