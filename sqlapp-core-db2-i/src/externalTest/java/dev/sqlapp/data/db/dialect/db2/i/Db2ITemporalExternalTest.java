/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.dialect.db2.common.Db2HostTables;
import dev.sqlapp.data.db.dialect.db2.i.Db2IExternalTest.Fixture;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.TemporalPeriodType;

/** Owned system-period/history pairs, including generated schema DDL ordering. */
class Db2ITemporalExternalTest {
	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void systemPeriodAndHistorySurviveSchemaXmlAndDdl(boolean extraRow) throws Exception {
		try (var fixture = new Fixture()) {
			fixture.connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
			fixture.prepareJournal();
			String base = fixture.name("A"), history = fixture.name("Z");
			fixture.create("TABLE", base, "CREATE TABLE " + fixture.qualified(base)
					+ " (ID INTEGER NOT NULL PRIMARY KEY, TXT VARCHAR(20),"
					+ " SB TIMESTAMP(12) NOT NULL GENERATED ALWAYS AS ROW BEGIN IMPLICITLY HIDDEN,"
					+ " SE TIMESTAMP(12) NOT NULL GENERATED ALWAYS AS ROW END IMPLICITLY HIDDEN,"
					+ " TX TIMESTAMP(12) NOT NULL GENERATED ALWAYS AS TRANSACTION START ID IMPLICITLY HIDDEN,"
					+ " PERIOD SYSTEM_TIME(SB,SE))");
			fixture.create("TABLE", history, "CREATE TABLE " + fixture.qualified(history) + " LIKE " + fixture.qualified(base));
			fixture.journal(base);
			fixture.journal(history);
			fixture.sql("ALTER TABLE " + fixture.qualified(base) + " ADD VERSIONING USE HISTORY TABLE "
					+ fixture.qualified(history) + (extraRow ? " ON DELETE ADD EXTRA ROW" : ""));
			registerUnlink(fixture, base);
			var tables = read(fixture, List.of(base, history));
			assertTemporal(tables, base, history, extraRow);
			var schema = new Schema(fixture.schema);
			// Put the temporal table first to exercise deferred linking to the history table.
			schema.getTables().add(tables.stream().filter(t -> t.getName().equals(base)).findFirst().orElseThrow());
			schema.getTables().add(tables.stream().filter(t -> t.getName().equals(history)).findFirst().orElseThrow());
			Schema copy = SchemaUtils.readXml(new StringReader(schema.asXml()));
			var operations = fixture.dialect.createSqlFactoryRegistry().createSql(copy, SqlType.CREATE).stream()
					.filter(op -> op.getOriginal() instanceof Table).toList();
			assertEquals(2, operations.stream().filter(op -> op.getSqlType() == SqlType.CREATE).count());
			assertEquals(1, operations.stream().filter(op -> op.getSqlType() == SqlType.ALTER).count());
			assertTrue(operations.getLast().getSqlText().contains(" ADD VERSIONING USE HISTORY TABLE "));
			unlink(fixture, base);
			fixture.drop("TABLE", history);
			fixture.drop("TABLE", base);
			for (var operation : operations) {
				Table table = operation.getOriginal();
				if (operation.getSqlType() == SqlType.CREATE) {
					fixture.create("TABLE", table.getName(), operation.getSqlText());
					fixture.journal(table.getName());
				} else {
					fixture.sql(operation.getSqlText());
					if (operation.getSqlType() == SqlType.ALTER) registerUnlink(fixture, base);
				}
			}
			assertTemporal(read(fixture, List.of(base, history)), base, history, extraRow);
			fixture.sql("INSERT INTO " + fixture.qualified(base) + " VALUES(1,'old')");
			fixture.sql("UPDATE " + fixture.qualified(base) + " SET TXT='new' WHERE ID=1");
			assertEquals(1, count(fixture, "SELECT COUNT(*) FROM " + fixture.qualified(history) + " WHERE TXT='old' AND SB<SE"));
			assertEquals(1, count(fixture, "SELECT COUNT(*) FROM " + fixture.qualified(base)
					+ " FOR SYSTEM_TIME FROM TIMESTAMP('2000-01-01 00:00:00') TO CURRENT TIMESTAMP WHERE TXT='old'"));
			fixture.sql("DELETE FROM " + fixture.qualified(base) + " WHERE ID=1");
			assertEquals(0, count(fixture, "SELECT COUNT(*) FROM " + fixture.qualified(base)));
			assertEquals(extraRow ? 3 : 2, count(fixture, "SELECT COUNT(*) FROM " + fixture.qualified(history)));
			assertEquals(extraRow ? 1 : 0, count(fixture, "SELECT COUNT(*) FROM " + fixture.qualified(history) + " WHERE SB=SE"));
		}
	}

	private static void registerUnlink(Fixture fixture, String base) {
		fixture.drops.put("VERSIONING:" + base, "ALTER TABLE " + fixture.qualified(base) + " DROP VERSIONING");
	}

	private static void unlink(Fixture fixture, String base) throws Exception {
		fixture.sql(fixture.drops.get("VERSIONING:" + base));
		fixture.drops.remove("VERSIONING:" + base);
	}

	private static int count(Fixture fixture, String sql) throws Exception {
		try (var statement = fixture.connection.createStatement(); var rows = statement.executeQuery(sql)) {
			assertTrue(rows.next());
			return rows.getInt(1);
		}
	}

	private static void assertTemporal(List<Table> tables, String base, String history, boolean extraRow) {
		var table = tables.stream().filter(t -> t.getName().equals(base)).findFirst().orElseThrow();
		assertEquals(1, table.getTemporalPeriods().size());
		var period = table.getTemporalPeriods().get(0);
		assertEquals(TemporalPeriodType.SYSTEM_TIME, period.getPeriodType());
		assertEquals("SB", period.getStartColumnName());
		assertEquals("SE", period.getEndColumnName());
		assertNotNull(table.getSystemVersioning());
		assertTrue(table.getSystemVersioning().isEnabled());
		assertEquals(history, table.getSystemVersioning().getHistoryTableName());
		assertEquals(table.getSchemaName(), table.getSystemVersioning().getHistoryTableSchemaName());
		assertEquals("TX", table.getSystemVersioning().getTransactionIdColumnName());
		assertEquals(extraRow ? "Y" : null, table.getSpecifics().get(Db2HostTables.VERSIONING_EXTRA_ROW));
		for (String column : List.of("SB", "SE", "TX")) {
			assertEquals(12L, table.getColumns().get(column).getLength());
			assertEquals("Y", table.getColumns().get(column).getSpecifics().get(Db2HostTables.HIDDEN));
		}
		var historical = tables.stream().filter(t -> t.getName().equals(history)).findFirst().orElseThrow();
		assertTrue(historical.getTemporalPeriods().isEmpty());
		assertTrue(historical.getSystemVersioning() == null || !historical.getSystemVersioning().isEnabled());
	}

	private static List<Table> read(Fixture fixture, List<String> names) {
		var queries = new AtomicInteger();
		Connection counting = (Connection) Proxy.newProxyInstance(Db2ITemporalExternalTest.class.getClassLoader(),
				new Class<?>[] {Connection.class}, (proxy, method, args) -> {
					if (method.getName().equals("prepareStatement")) queries.incrementAndGet();
					try { return method.invoke(fixture.connection, args); }
					catch (InvocationTargetException e) { throw e.getCause(); }
				});
		var context = new ParametersContext();
		context.put("schemaName", fixture.schema);
		context.put("tableName", names);
		var tables = fixture.dialect.getCatalogReader().getSchemaReader().getTableReader().getAllFull(counting, context);
		assertEquals(names.size(), tables.size(), "Temporal and history tables must both be returned");
		assertEquals(6, queries.get(), "Full metadata must use six queries for both tables");
		return tables;
	}
}
