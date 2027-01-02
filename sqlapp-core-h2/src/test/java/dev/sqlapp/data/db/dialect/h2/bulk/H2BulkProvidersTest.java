/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.bulk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkInsertMethod;
import dev.sqlapp.jdbc.bulk.BulkInsertResolver;
import dev.sqlapp.jdbc.bulk.BulkOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertResolver;
import dev.sqlapp.jdbc.bulk.migration.AtomicTableReplacementProvider;

class H2BulkProvidersTest {
	private Connection connection;

	@BeforeEach
	void open() throws SQLException {
		connection = DriverManager.getConnection("jdbc:h2:mem:bulk_" + UUID.randomUUID(), "SA", "");
	}

	@AfterEach
	void close() throws SQLException {
		connection.close();
	}

	@Test
	void onlyH2Version2HasProviders() {
		var resolver = DialectResolver.getInstance();
		var v2 = resolver.getDialect("H2", 2, 0);
		var v1 = resolver.getDialect("H2", 1, 4);
		assertInstanceOf(H2BulkInsertExecutor.class, BulkInsertResolver.resolve(v2, BulkInsertMethod.NATIVE));
		assertInstanceOf(H2BulkUpsertExecutor.class, BulkUpsertResolver.resolve(v2));
		assertInstanceOf(H2AtomicTableReplacementProvider.class, AtomicTableReplacementProvider.resolve(v2));
		assertThrows(IllegalArgumentException.class, () -> BulkInsertResolver.resolve(v1, BulkInsertMethod.NATIVE));
		assertTrue(BulkUpsertResolver.find(v1).isEmpty());
	}

	@Test
	void keepsTheValuesOfEveryTypeOnInsertAndUpdate() throws Exception {
		execute("CREATE DOMAIN SHORT_TEXT AS VARCHAR(5)");
		execute("CREATE TABLE \"all types\" (ID INT PRIMARY KEY, \"a \"\"b\" VARCHAR(5), C CHAR(3), N DECIMAL(9, 2), "
				+ "B VARBINARY(4), F BINARY(3), U UUID, J JSON, T TIMESTAMP(9) WITH TIME ZONE, D SHORT_TEXT, "
				+ "A VARCHAR(3) ARRAY, E ENUM('x', 'y'), L CLOB, I INTERVAL DAY(3), G INT GENERATED ALWAYS AS (ID * 2))");
		execute("CREATE TABLE SOURCE AS SELECT * FROM \"all types\"");
		execute("INSERT INTO \"all types\" (ID, \"a \"\"b\", C, N, B, F, U, J, T, D, A, E, L, I) VALUES (1, 'é', 'ab', 1.25, "
				+ "X'00FF', X'0102', RANDOM_UUID(), JSON '{\"k\":[1]}', TIMESTAMP WITH TIME ZONE "
				+ "'2026-01-02 03:04:05.123456789+09:00', 'dom', ARRAY['p', NULL], 'y', 'long', INTERVAL '30' DAY)");
		execute("INSERT INTO \"all types\" (ID) VALUES (2)");
		Table table = read("all types");
		String expected = values("all types");
		execute("UPDATE \"all types\" SET \"a \"\"b\" = 'x', N = 0, J = NULL, B = X'01', A = NULL, D = NULL, T = NULL WHERE ID = 1");
		execute("DELETE FROM \"all types\" WHERE ID = 2");

		assertEquals(2, BulkUpsertResolver.execute(connection, table, BulkUpsertOption.defaults()));
		assertEquals(expected, values("all types"));

		execute("DELETE FROM \"all types\"");
		assertEquals(2, BulkInsertResolver.execute(connection, table,
				BulkOption.builder().insertMethod(BulkInsertMethod.NATIVE).build()));
		assertEquals(expected, values("all types"));
	}

	@Test
	void failsInsteadOfCuttingAndRollsBack() throws Exception {
		execute("CREATE TABLE T (ID INT PRIMARY KEY, V VARCHAR(3))");
		execute("INSERT INTO T VALUES (1, 'old')");
		Table table = read("T");
		table.getRows().clear();
		row(table, Map.of("ID", 1, "V", "new"));
		row(table, Map.of("ID", 2, "V", "long"));
		assertThrows(SQLException.class, () -> BulkUpsertResolver.execute(connection, table, BulkUpsertOption.defaults()));
		assertEquals("1|old|;", values("T"));
		assertTrue(connection.getAutoCommit());
	}

	@Test
	void followsThePoliciesAndMatchesPaddedKeys() throws Exception {
		execute("CREATE TABLE T (K BINARY(3), C CHAR(4), V INT, W INT, PRIMARY KEY (K, C))");
		execute("INSERT INTO T VALUES (X'01', 'a', 1, 1)");
		Table table = read("T");
		table.getRows().clear();
		row(table, Map.of("K", new byte[] { 1 }, "C", "a", "V", 2, "W", 2));
		row(table, Map.of("K", new byte[] { 2 }, "C", "a", "V", 3, "W", 3));

		BulkUpsertResolver.execute(connection, table, BulkUpsertOption.builder().updateWhenMatched(false).build());
		assertEquals("X'010000'|1|1|;X'020000'|3|3|;", values("SELECT K, V, W FROM T ORDER BY K", true));
		execute("DELETE FROM T WHERE V = 3");
		BulkUpsertResolver.execute(connection, table,
				BulkUpsertOption.builder().updateColumn("V").insertWhenNotMatched(false).build());
		assertEquals("X'010000'|2|1|;", values("SELECT K, V, W FROM T ORDER BY K", true));
	}

	@Test
	void writesKeptIdentitiesOfGeneratedAlwaysColumns() throws Exception {
		execute("CREATE TABLE T (ID INT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, V INT)");
		Table table = read("T");
		row(table, Map.of("ID", 50, "V", 1));
		var keep = BulkOption.builder().keepIdentity(true).build();
		BulkInsertResolver.execute(connection, table, keep);
		assertEquals("50|1|;", values("T"));
		table.getRows().clear();
		row(table, Map.of("ID", 50, "V", 2));
		row(table, Map.of("ID", 60, "V", 3));
		BulkUpsertResolver.execute(connection, table, BulkUpsertOption.builder().bulkOption(keep).build());
		assertEquals("50|2|;60|3|;", values("T"));
	}

	@Test
	void staysInTheTransactionOfTheCaller() throws Exception {
		execute("CREATE TABLE T (ID INT PRIMARY KEY, V INT)");
		Table table = read("T");
		row(table, Map.of("ID", 1, "V", 1));
		connection.setAutoCommit(false);
		var option = BulkUpsertOption.builder().useTransaction(false).build();
		BulkUpsertResolver.execute(connection, table, option);
		BulkInsertResolver.resolve(connection);
		assertEquals("1|1|;", values("T"));
		connection.rollback();
		assertEquals("", values("T"));
	}

	@Test
	void replacesOrdinaryTablesOnly() throws Exception {
		execute("CREATE TABLE PLAIN (ID INT)");
		execute("CREATE TABLE TRIG (ID INT)");
		execute("CREATE TRIGGER TR BEFORE INSERT ON TRIG FOR EACH ROW CALL \"" + Noop.class.getName() + "\"");
		execute("CREATE VIEW V AS SELECT * FROM PLAIN");
		execute("CREATE LOCAL TEMPORARY TABLE TEMP (ID INT)");
		var provider = AtomicTableReplacementProvider.resolve(DialectResolver.getInstance().getDialect(connection));
		provider.validate(connection);
		assertEquals(Connection.TRANSACTION_READ_COMMITTED, provider.transactionIsolation());
		provider.validateTables(connection, List.of());
		provider.validateTables(connection, List.of(new Table("PLAIN"), new Table("PLAIN").setSchemaName("PUBLIC")));
		for (var entry : Map.of("TRIG", "trigger", "V", "ordinary", "TEMP", "ordinary", "plain", "case-sensitive")
				.entrySet()) {
			var e = assertThrows(IllegalArgumentException.class, () -> provider.validateTables(connection,
					List.of(new Table("PLAIN"), new Table(entry.getKey()).setSchemaName("PUBLIC"))));
			assertTrue(e.getMessage().contains(entry.getValue()), e.getMessage());
		}
	}

	public static class Noop implements org.h2.api.Trigger {
		@Override
		public void fire(Connection connection, Object[] oldRow, Object[] newRow) {
			// Only its existence matters
		}
	}

	private static void row(Table table, Map<String, Object> values) {
		table.getRows().add(row -> values.forEach(row::put));
	}

	private void execute(String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	/** The table as the catalog has it, with its rows. */
	private Table read(String name) throws SQLException {
		var dialect = DialectResolver.getInstance().getDialect(connection);
		var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
		reader.setSchemaName("PUBLIC");
		reader.setObjectName(name);
		Table table = reader.getAllFull(connection).getFirst();
		try (var statement = connection.createStatement();
				var rs = statement.executeQuery("SELECT * FROM \"" + name + "\" ORDER BY 1")) {
			while (rs.next()) {
				var row = table.newRow();
				for (var column : table.getColumns()) {
					Object value = java.util.Set.of("I", "J").contains(column.getName())
							? dialect.getDbDataType(column).getJdbcTypeHandler().getObject(rs, column.getName())
							: rs.getObject(column.getName());
					row.put(column.getName(), value instanceof java.sql.Array array ? array.getArray()
							: value instanceof java.sql.Clob clob ? clob.getSubString(1, (int) clob.length()) : value);
				}
				table.getRows().add(row);
			}
		}
		return table;
	}

	private String values(String table) throws SQLException {
		return values("SELECT * FROM \"" + table + "\" ORDER BY 1", false);
	}

	private String values(String sql, boolean hex) throws SQLException {
		var result = new StringBuilder();
		try (var statement = connection.createStatement(); var rs = statement.executeQuery(sql)) {
			while (rs.next()) {
				for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
					Object value = rs.getObject(i);
					result.append(value instanceof byte[] bytes ? "X'" + java.util.HexFormat.of().formatHex(bytes) + "'"
							: value instanceof BigDecimal number ? number.toPlainString() : rs.getString(i)).append('|');
				}
				result.append(';');
			}
		}
		return result.toString();
	}
}
