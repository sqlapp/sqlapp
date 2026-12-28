/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.spanner.model;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.spanner.DialectHolder;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelColumn;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings.Replacement;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;

/**
 * Checks that need no server; builds are verified against the emulator in
 * dockerTest.
 */
class SpannerMigrationModelExecutorTest {
	private final SpannerMigrationModelExecutor executor = new SpannerMigrationModelExecutor(
			DialectHolder.defaultDialect);

	private static MigrationModelColumn column(String name, DataType type, Long length, Integer scale) {
		return new MigrationModelColumn(name, type, length, scale, false);
	}

	private static MigrationModel table(String name, List<MigrationModelColumn> columns, List<String> keys) {
		return new MigrationModel(name, null, "SELECT 1", MigrationModel.Materialization.TABLE, Map.of(), columns,
				keys);
	}

	/**
	 * A connection that records each call and answers only the auto-commit flag.
	 */
	private static Connection connection(boolean autoCommit, List<String> calls) {
		return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> {
					calls.add(method.getName());
					if (method.getName().equals("getAutoCommit"))
						return autoCommit;
					throw new AssertionError("Unexpected connection operation: " + method.getName());
				});
	}

	@Test
	void providerResolvesTheSpannerDialectOnly() {
		var dialect = DialectResolver.getInstance().getDialect("Google Cloud Spanner", 1, 0, null);
		assertInstanceOf(SpannerMigrationModelExecutor.class, MigrationModelExecutorResolver.resolve(dialect));
		assertFalse(executor.supportsTransactions());
		assertFalse(executor.supportsTreeSteps());
	}

	@Test
	void identifiersAreBackquotedAndOutputsLiveInTheDefaultSchema() {
		assertEquals("`Order`", executor.identifier("Order"));
		assertThrows(IllegalArgumentException.class, () -> executor.identifier("a`b"));
		assertThrows(IllegalArgumentException.class, () -> executor.identifier("x".repeat(129)));
		assertEquals("`o`", executor.relation(table("o", List.of(), List.of())));
		assertThrows(IllegalArgumentException.class, () -> executor
				.relation(new MigrationModel("o", "s", "SELECT 1", MigrationModel.Materialization.TABLE, Map.of())));
	}

	@Test
	void stringLiteralsUseBackslashEscapes() {
		assertEquals("'O\\'Reilly \\\\ x'", SpannerMigrationModelExecutor.string("O'Reilly \\ x"));
		assertEquals("'a\\u000ab'", SpannerMigrationModelExecutor.string("a\nb"));
		assertEquals("'O\\'Reilly'", executor.dataTestLiteral("O'Reilly"));
		assertEquals("1", executor.dataTestLiteral(1));
		assertEquals("TRUE", executor.dataTestLiteral(true).toUpperCase());
	}

	@Test
	void declaredTypesMapToSpannerColumnTypes() {
		assertEquals("INT64", SpannerMigrationModelExecutor.spannerType(column("a", DataType.INT, null, null)));
		assertEquals("FLOAT32", SpannerMigrationModelExecutor.spannerType(column("a", DataType.REAL, null, null)));
		assertEquals("NUMERIC", SpannerMigrationModelExecutor.spannerType(column("a", DataType.DECIMAL, 10L, 2)));
		assertEquals("STRING(10)", SpannerMigrationModelExecutor.spannerType(column("a", DataType.VARCHAR, 10L, null)));
		assertEquals("STRING(MAX)", SpannerMigrationModelExecutor
				.spannerType(column("a", DataType.NVARCHAR, SpannerMigrationModelExecutor.MAX_STRING, null)));
		assertEquals("BYTES(MAX)",
				SpannerMigrationModelExecutor.spannerType(column("a", DataType.VARBINARY, null, null)));
		assertThrows(IllegalArgumentException.class,
				() -> SpannerMigrationModelExecutor.spannerType(column("a", DataType.CHAR, 1L, null)));
	}

	@Test
	void guardsCheckRoundTripsRangesAndScale() {
		var source = new SpannerMigrationModelExecutor.Source("v", "FLOAT64");
		assertEquals("q.`v`", executor.guard(0, column("v", DataType.DOUBLE, null, null), source));
		assertEquals(
				"IF(q.`v` IS NULL OR ((CAST(CAST(q.`v` AS INT64) AS FLOAT64) = q.`v`)"
						+ " AND (CAST(q.`v` AS INT64) BETWEEN -2147483648 AND 2147483647)), CAST(q.`v` AS INT64),"
						+ " ERROR('sqlapp-guard:3'))",
				executor.guard(3, column("v", DataType.INT, null, null), source));
		assertTrue(executor.guard(0, column("v", DataType.REAL, null, null), source).contains("IS_NAN(q.`v`) OR"));
		String decimal = executor.guard(1, column("v", DataType.DECIMAL, 5L, 2),
				new SpannerMigrationModelExecutor.Source("v", "NUMERIC"));
		assertEquals("IF(q.`v` IS NULL OR ((ROUND(q.`v`, 2) = q.`v`) AND (ABS(q.`v`) < NUMERIC '1000')),"
				+ " q.`v`, ERROR('sqlapp-guard:1'))", decimal);
		assertThrows(IllegalArgumentException.class, () -> executor.guard(0, column("v", DataType.INT, null, null),
				new SpannerMigrationModelExecutor.Source("v", "ARRAY<INT64>")));
		assertThrows(IllegalArgumentException.class, () -> executor.guard(0, column("v", DataType.JSON, null, null),
				new SpannerMigrationModelExecutor.Source("v", "STRING")));
	}

	@Test
	void newTablesCarryAHiddenOwnershipColumn() {
		var keyless = table("t", List.of(), List.of());
		var targets = List.of(new SpannerMigrationModelExecutor.Target("v", "STRING(MAX)", false, "q.`v`"),
				new SpannerMigrationModelExecutor.Target("n", "NUMERIC", true, "q.`n`"));
		String sql = String.join(" ", executor.createTableSql(executor.table(keyless, targets, List.of(), "ABC")))
				.replaceAll("\\s+", " ").replace("( ", "(").replace(" )", ")");
		assertTrue(sql.contains("`SQLAPP_ROW_ABC` STRING(36) NOT NULL DEFAULT (GENERATE_UUID()) HIDDEN"), sql);
		assertTrue(sql.contains("PRIMARY KEY (`SQLAPP_ROW_ABC`)"), sql);
		assertTrue(sql.contains("`v` STRING(MAX)") && sql.contains("`n` NUMERIC NOT NULL"), sql);
		var keyed = table("t", List.of(column("n", DataType.NUMERIC, null, null)), List.of("n"));
		sql = String.join(" ", executor.createTableSql(executor.table(keyed, targets, List.of("n"), "ABC")))
				.replaceAll("\\s+", " ").replace("( ", "(").replace(" )", ")");
		assertTrue(sql.contains("`SQLAPP_TABLE_ABC` BOOL HIDDEN") && sql.contains("PRIMARY KEY (`n`)"), sql);
	}

	@Test
	void mutationsCountRowsTimesColumnsAndIndexes() {
		assertEquals(4, SpannerMigrationModelExecutor.mutations(0, 1, 0, 3));
		assertEquals(2 * 3 + 10 * 5 + 4, SpannerMigrationModelExecutor.mutations(2, 3, 10, 5));
		assertTrue(SpannerMigrationModelExecutor.mutations(0, 1, 26_665,
				3) <= SpannerMigrationModelExecutor.MAX_MUTATIONS);
		assertTrue(
				SpannerMigrationModelExecutor.mutations(0, 1, 26_666, 3) > SpannerMigrationModelExecutor.MAX_MUTATIONS);
	}

	@Test
	void parametersAreCastToSpannerTypes() {
		assertEquals("STRING", SpannerMigrationModelExecutor.parameterType(null));
		assertEquals("INT64", SpannerMigrationModelExecutor.parameterType(1));
		assertEquals("NUMERIC", SpannerMigrationModelExecutor.parameterType(java.math.BigDecimal.ONE));
		assertEquals("BYTES", SpannerMigrationModelExecutor.parameterType(new byte[1]));
		assertEquals("TIMESTAMP", SpannerMigrationModelExecutor.parameterType(java.time.Instant.EPOCH));
		assertThrows(IllegalArgumentException.class,
				() -> SpannerMigrationModelExecutor.parameterType(java.time.LocalTime.NOON));
	}

	@Test
	void unsupportedSettingsAndTransactionsFailBeforeAnyCatalogRead() {
		var calls = new ArrayList<String>();
		var models = List.of(table("t", List.of(), List.of()));
		for (var settings : List.of(new MigrationModelExecutionSettings(Replacement.AUTO, null, true),
				new MigrationModelExecutionSettings(Replacement.TRUNCATE, null),
				new MigrationModelExecutionSettings(Replacement.AUTO, Duration.ofSeconds(3))))
			assertThrows(IllegalArgumentException.class,
					() -> executor.beginRun(connection(true, calls), models, settings));
		assertTrue(calls.isEmpty(), calls.toString());
		assertThrows(IllegalArgumentException.class, () -> executor.validateModels(connection(false, calls), models));
		assertEquals(List.of("getAutoCommit"), calls);
		assertThrows(IllegalStateException.class,
				() -> executor.materialize(connection(true, calls), models.getFirst(), "SELECT 1 AS a"));
	}

	@Test
	void declaredDecimalsMustFitSpannerNumeric() {
		var calls = new ArrayList<String>();
		var wide = table("t", List.of(column("d", DataType.DECIMAL, 38L, 10)), List.of());
		var failure = assertThrows(IllegalArgumentException.class,
				() -> executor.validateModels((Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
						new Class<?>[] { Connection.class }, (proxy, method, args) -> {
							calls.add(method.getName());
							return switch (method.getName()) {
							case "getAutoCommit" -> true;
							case "isReadOnly" -> false;
							case "createStatement" -> throw new java.sql.SQLException("no server");
							default -> throw new AssertionError(method.getName());
							};
						}), List.of(wide)));
		assertTrue(failure.getMessage().contains("NUMERIC"), failure.getMessage());
		assertEquals(List.of("getAutoCommit", "isReadOnly"), calls);
	}
}
