/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.migration.transfer;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.data.schemas.DomainReferenceSemantics;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

class TransferNamedTypePreparationTest {

	private static Connection mockPostgresTargetWithoutTables() {
		final ResultSet emptyRs = (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(),
				new Class<?>[] { ResultSet.class }, (proxy, method, args) -> switch (method.getName()) {
				case "next" -> false;
				case "isClosed" -> false;
				default -> null;
				});
		final var schemaRows = new java.util.concurrent.atomic.AtomicInteger();
		final ResultSet schemaRs = (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(),
				new Class<?>[] { ResultSet.class }, (proxy, method, args) -> switch (method.getName()) {
				case "next" -> schemaRows.getAndIncrement() == 0;
				case "getString" -> "TABLE_SCHEM".equals(args[0]) || Integer.valueOf(1).equals(args[0]) ? "sales" : null;
				case "isClosed" -> false;
				default -> null;
				});
		final DatabaseMetaData meta = (DatabaseMetaData) Proxy.newProxyInstance(DatabaseMetaData.class.getClassLoader(),
				new Class<?>[] { DatabaseMetaData.class }, (proxy, method, args) -> switch (method.getName()) {
				case "getDatabaseProductName" -> "PostgreSQL";
				case "getDatabaseProductVersion" -> "18.0";
				case "getDatabaseMajorVersion" -> 18;
				case "getDatabaseMinorVersion" -> 0;
				case "getTables" -> emptyRs;
				case "getSchemas" -> {
					schemaRows.set(0);
					yield schemaRs;
				}
				case "getIdentifierQuoteString" -> "\"";
				case "supportsSchemasInTableDefinitions" -> true;
				default -> method.getReturnType() == boolean.class ? false
						: method.getReturnType() == int.class ? 0 : null;
				});
		return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> switch (method.getName()) {
				case "getMetaData" -> meta;
				case "getCatalog" -> "app";
				case "getSchema" -> "sales";
				default -> null;
				});
	}

	@Test
	void createMissingKeepsNamedEnumCommentWarningOutOfStatementsAndDoesNotThrow() throws Exception {
		final var pg = DialectResolver.getInstance().getDialect("postgres", 18, 0);
		final Schema sourceSchema = new Schema("sales");
		sourceSchema.setProductName("PostgreSQL");
		sourceSchema.setDialect(pg);

		final Domain mood = new Domain("mood").setDataType(DataType.ENUM);
		mood.getValues().addAll(List.of("OPEN", "CLOSED"));
		sourceSchema.getDomains().add(mood);

		final Table orders = new Table("orders");
		final Column id = new Column("id").setDataType(DataType.INT).setNotNull(true);
		final Column status = new Column("status").setDataType(DataType.DOMAIN).setDomainName("mood")
				.setDomainReferenceSemantics(DomainReferenceSemantics.TYPE_NAME);
		orders.getColumns().add(id);
		orders.getColumns().add(status);
		orders.setPrimaryKey("pk_orders", id);
		sourceSchema.getTables().add(orders);

		final var selections = List.of(new TransferSchemaPreparation.Selection("task-1", orders, orders));
		final var plan = TransferSchemaPreparation.plan(mockPostgresTargetWithoutTables(), sourceSchema, selections,
				"fp-1", TransferJobConfiguration.SchemaMode.CREATE_MISSING,
				TransferJobConfiguration.CompatibilityPolicy.WARN, null, TransferKeylessChecks.GENERATED_COLUMN, true,
				null, false, null);

		assertEquals(1, plan.statements().size(), plan.statements().toString());
		assertTrue(plan.statements().getFirst().sql().contains("CREATE TABLE"));
		assertTrue(plan.statements().getFirst().sql().contains("sales.mood"), plan.statements().getFirst().sql());
		assertTrue(plan.warnings().stream().anyMatch(w -> w.startsWith("-- WARNING:")),
				"Expected trailing COMMENT warning to be retained in plan warnings: " + plan.warnings());
	}
}
