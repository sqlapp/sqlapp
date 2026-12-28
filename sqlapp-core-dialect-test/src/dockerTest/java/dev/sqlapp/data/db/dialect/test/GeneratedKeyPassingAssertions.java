/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.sql.DataSource;

import dev.sqlapp.data.db.command.generator.GenerateDataInsertCommand;
import dev.sqlapp.data.db.command.generator.config.ColumnGeneratorConfig;
import dev.sqlapp.data.db.command.generator.config.TableGeneratorConfig;

/**
 * Generates parents and children with one {@code insertSql}: each child must refer
 * to the key that the database generated for its own parent.
 */
public final class GeneratedKeyPassingAssertions {

	private GeneratedKeyPassingAssertions() {
	}

	/** Statements end with a semicolon. */
	public static void verify(final DataSource dataSource, final String identity, final String fromDummy,
			final boolean upperCase) throws Exception {
		verify(dataSource, identity, fromDummy, upperCase, ";\n");
	}

	/**
	 * @param identity  type and options of the generated key column
	 * @param fromDummy {@code FROM} clause for a query of one row, or empty
	 * @param upperCase whether the database stores plain identifiers in upper case
	 * @param separator text that ends a statement in a script of the database
	 */
	public static void verify(final DataSource dataSource, final String identity, final String fromDummy,
			final boolean upperCase, final String separator) throws Exception {
		verify(dataSource, "CREATE TABLE gk_orders (id " + identity + ", name VARCHAR(20))",
				"CREATE TABLE gk_lines (order_id INTEGER, name VARCHAR(20))", fromDummy, upperCase, separator);
	}

	static void verify(final DataSource dataSource, final String createOrders, final String createLines,
			final String fromDummy, final boolean upperCase, final String separator) throws Exception {
		for (final int batchSize : new int[] { 1, 2, 500 }) {
			verify(dataSource, createOrders, createLines, batchSize, () -> insert(dataSource, fromDummy, upperCase,
					"/*%statement generatedKeys=true*/\n", "/*" + name("id", upperCase) + "*/0", separator, batchSize));
		}
	}

	/** The driver returns no keys, so the later statement calls a function. */
	static void verifyFunction(final DataSource dataSource, final String identity, final String fromDummy,
			final boolean upperCase, final String function) throws Exception {
		final String createOrders = "CREATE TABLE gk_orders (id " + identity + ", name VARCHAR(20))";
		final String createLines = "CREATE TABLE gk_lines (order_id INTEGER, name VARCHAR(20))";
		final var error = assertThrows(RuntimeException.class,
				() -> verify(dataSource, createOrders, createLines, fromDummy, upperCase, ";\n"));
		assertTrue(String.valueOf(error).contains("returns no generated keys"), error.toString());
		verify(dataSource, createOrders, createLines, 1,
				() -> insert(dataSource, fromDummy, upperCase, "", function, ";\n", 1));
	}

	private static void verify(final DataSource dataSource, final String createOrders, final String createLines,
			final int batchSize, final Runnable insert) throws Exception {
		execute(dataSource, createOrders);
		try {
			execute(dataSource, createLines);
			try {
				// Keys and row numbers differ from the start.
				execute(dataSource, "INSERT INTO gk_orders (name) VALUES ('first')");
				insert.run();
				assertEquals(6, count(dataSource, "SELECT COUNT(DISTINCT name) FROM gk_orders"), "batch " + batchSize);
				assertEquals(5, count(dataSource,
						"SELECT COUNT(*) FROM gk_orders o INNER JOIN gk_lines l ON l.order_id = o.id AND l.name = o.name"),
						"batch " + batchSize);
				assertEquals(5, count(dataSource, "SELECT COUNT(*) FROM gk_lines"), "batch " + batchSize);
			} finally {
				execute(dataSource, "DROP TABLE gk_lines");
			}
		} finally {
			execute(dataSource, "DROP TABLE gk_orders");
		}
	}

	private static void insert(final DataSource dataSource, final String fromDummy, final boolean upperCase,
			final String directive, final String key, final String separator, final int batchSize) {
		final String table = name("gk_orders", upperCase);
		final var config = new TableGeneratorConfig();
		config.setName(table);
		config.setStartValueSql("SELECT 0 AS id " + fromDummy);
		config.setDataSourceExpression("iterator(5)");
		config.setColumnMappingExpression("new java.util.HashMap()");
		final String nameBind = "/*" + name("name", upperCase) + "*/'x'";
		config.setInsertSql(directive + "INSERT INTO gk_orders (name) VALUES (" + nameBind + ")" + separator
				+ "INSERT INTO gk_lines (order_id, name) VALUES (" + key + ", " + nameBind + ")" + separator);
		final var column = new ColumnGeneratorConfig();
		column.setName(name("name", upperCase));
		column.setMinValue("'n0'");
		column.setNextValue("_previous." + column.getName() + " + 'x'");
		config.addColumn(column);
		final var command = new GenerateDataInsertCommand();
		command.setDataSource(dataSource);
		command.setCloseDataSource(false);
		command.setIncludeTables(table);
		command.setDmlBatchSize(batchSize);
		command.setTableConfigs(Map.of(table, List.of(config)));
		command.run();
	}

	private static String name(final String name, final boolean upperCase) {
		return upperCase ? name.toUpperCase(Locale.ROOT) : name;
	}

	private static void execute(final DataSource dataSource, final String sql) throws SQLException {
		try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
			statement.execute(sql);
			if (!connection.getAutoCommit()) {
				connection.commit();
			}
		}
	}

	private static int count(final DataSource dataSource, final String sql) throws SQLException {
		try (var connection = dataSource.getConnection();
				var statement = connection.createStatement();
				var rows = statement.executeQuery(sql)) {
			rows.next();
			return rows.getInt(1);
		}
	}
}
