/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.databricks.model;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.databricks.Databricks;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelColumn;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings.Replacement;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;

/**
 * Checks that need no workspace; builds are verified live in integrationTest.
 */
class DatabricksMigrationModelExecutorTest {
	private final Databricks dialect = Databricks.fromServerVersion("2026.49", true);
	private final DatabricksMigrationModelExecutor executor = new DatabricksMigrationModelExecutor(dialect);

	private static MigrationModelColumn column(String name, DataType type, Long length, Integer scale) {
		return new MigrationModelColumn(name, type, length, scale, false);
	}

	private static MigrationModel table(String name, List<MigrationModelColumn> columns, List<String> keys) {
		return new MigrationModel(name, null, "SELECT 1", MigrationModel.Materialization.TABLE, Map.of(), columns,
				keys);
	}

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
	void providerResolvesDatabricks13_3AndLater() {
		assertInstanceOf(DatabricksMigrationModelExecutor.class, MigrationModelExecutorResolver.resolve(dialect));
		assertInstanceOf(DatabricksMigrationModelExecutor.class,
				MigrationModelExecutorResolver.resolve(Databricks.fromServerVersion("13.3", false)));
		assertFalse(
				new DatabricksMigrationModelExecutorProvider().supports(Databricks.fromServerVersion("12.2", false)));
		assertFalse(executor.supportsTransactions());
		assertFalse(executor.supportsTreeSteps());
	}

	@Test
	void identifiersAndLiterals() {
		assertEquals("`a``b`", executor.identifier("a`b"));
		assertEquals("`s`.`o`", executor
				.relation(new MigrationModel("o", "s", "SELECT 1", MigrationModel.Materialization.TABLE, Map.of())));
		assertEquals("'O\\'Reilly \\\\ x'", DatabricksMigrationModelExecutor.string("O'Reilly \\ x"));
		assertEquals("'a\\u000ab'", DatabricksMigrationModelExecutor.string("a\nb"));
		assertEquals("1", executor.dataTestLiteral(1));
	}

	@Test
	void declaredTypesMapToDeltaTypes() {
		assertEquals("int", DatabricksMigrationModelExecutor.storedType(column("a", DataType.INT, null, null)));
		assertEquals("float", DatabricksMigrationModelExecutor.storedType(column("a", DataType.REAL, null, null)));
		assertEquals("decimal(5,2)", DatabricksMigrationModelExecutor.storedType(column("a", DataType.DECIMAL, 5L, 2)));
		assertEquals("decimal(10,0)",
				DatabricksMigrationModelExecutor.storedType(column("a", DataType.NUMERIC, null, null)));
		assertEquals("string", DatabricksMigrationModelExecutor.storedType(column("a", DataType.VARCHAR, 10L, null)));
		assertEquals("timestamp_ntz",
				DatabricksMigrationModelExecutor.storedType(column("a", DataType.TIMESTAMP, null, null)));
		assertEquals("timestamp",
				DatabricksMigrationModelExecutor.storedType(column("a", DataType.TIMESTAMP_WITH_TIMEZONE, null, null)));
		assertThrows(IllegalArgumentException.class,
				() -> DatabricksMigrationModelExecutor.storedType(column("a", DataType.CHAR, 1L, null)));
	}

	@Test
	void guardsCheckRoundTripsAndLengths() {
		var source = new DatabricksMigrationModelExecutor.Source("v", "double");
		assertEquals("q.`v`", executor.guard(0, column("v", DataType.DOUBLE, null, null), source));
		assertEquals(
				"IF(q.`v` IS NULL OR ((CAST(CAST(q.`v` AS int) AS double) = q.`v`)), CAST(q.`v` AS int),"
						+ " raise_error('sqlapp-guard:2'))",
				executor.guard(2, column("v", DataType.INT, null, null), source));
		assertEquals("IF(q.`v` IS NULL OR ((length(q.`v`) <= 3)), q.`v`, raise_error('sqlapp-guard:0'))",
				executor.guard(0, column("v", DataType.VARCHAR, 3L, null),
						new DatabricksMigrationModelExecutor.Source("v", "string")));
		assertThrows(IllegalArgumentException.class, () -> executor.guard(0, column("v", DataType.VARCHAR, null, null),
				new DatabricksMigrationModelExecutor.Source("v", "array<int>")));
	}

	@Test
	void keyedRowsStopOnDuplicatesAndMergeOnTheKey() {
		var model = new MigrationModel("f", null, "SELECT 1", MigrationModel.Materialization.INCREMENTAL, Map.of(),
				List.of(column("id", DataType.INT, null, null), column("v", DataType.VARCHAR, 10L, null)),
				List.of("id"));
		var targets = List.of(new DatabricksMigrationModelExecutor.Target("id", "int", true, "q.`id`"),
				new DatabricksMigrationModelExecutor.Target("v", "string", false, "q.`v`"));
		String select = executor.select(model, targets, "SELECT 1 AS id, 'a' AS v");
		assertTrue(select.contains("COUNT(1) OVER (PARTITION BY `id`)"), select);
		assertTrue(select.contains("raise_error('sqlapp-duplicate-key')"), select);
		String merge = executor.merge(model, "`f`", targets, "SELECT 1");
		assertTrue(merge.contains("ON t.`id` = s.`id`"), merge);
		assertTrue(merge.contains("WHEN MATCHED THEN UPDATE SET `v` = s.`v`"), merge);
		assertTrue(merge.contains("INSERT (`id`, `v`) VALUES (s.`id`, s.`v`)"), merge);
		assertEquals("SELECT q.`id` AS `id`\nFROM (\nSELECT 1 AS id\n) q",
				executor.select(table("t", List.of(), List.of()), targets.subList(0, 1), "SELECT 1 AS id"));
	}

	@Test
	void newTablesCarryTheOwnershipComment() {
		var model = table("t", List.of(column("id", DataType.INT, null, null), column("d", DataType.DECIMAL, 5L, 2),
				column("ts", DataType.TIMESTAMP, null, null)), List.of("id"));
		var targets = List.of(new DatabricksMigrationModelExecutor.Target("id", "int", true, ""),
				new DatabricksMigrationModelExecutor.Target("d", "decimal(5,2)", false, ""),
				new DatabricksMigrationModelExecutor.Target("ts", "timestamp_ntz", false, ""));
		String sql = String.join("\n", executor.createTableSql(executor.table(model, targets)));
		assertTrue(sql.contains("`id` INT NOT NULL"), sql);
		assertTrue(sql.contains("DECIMAL(5, 2)") || sql.contains("DECIMAL(5,2)"), sql);
		assertTrue(sql.contains("TIMESTAMP_NTZ"), sql);
		assertTrue(sql.contains("COMMENT 'sqlapp-transform:1:T'"), sql);
	}

	@Test
	void failuresNameTheRaisedGuardAndNotTheEchoedStatement() {
		var model = table("t", List.of(column("a", DataType.INT, null, null), column("b", DataType.INT, null, null)),
				List.of("a"));
		var targets = List.of(new DatabricksMigrationModelExecutor.Target("a", "int", true, ""),
				new DatabricksMigrationModelExecutor.Target("b", "int", false, ""));
		String echoed = "Statement execution failed -> INSERT ... raise_error('sqlapp-guard:0') ..."
				+ " raise_error('sqlapp-guard:1') ... raise_error('sqlapp-duplicate-key') FAILED. Error Message: ";
		var guard = executor.translate(model, targets,
				new SQLException(echoed + "[USER_RAISED_EXCEPTION] sqlapp-guard:1 SQLSTATE: P0001", "P0001"));
		assertTrue(guard.getMessage().contains("column b"), guard.getMessage());
		var duplicate = executor.translate(model, targets,
				new SQLException(echoed + "[USER_RAISED_EXCEPTION] sqlapp-duplicate-key SQLSTATE: P0001", "P0001"));
		assertTrue(duplicate.getMessage().contains("duplicate primary key"), duplicate.getMessage());
		assertNull(
				executor.translate(model, targets, new SQLException(echoed + "[TABLE_OR_VIEW_NOT_FOUND] x", "42P01")));
	}

	@Test
	void uncertainFailuresHaveNoServerAnswer() {
		assertTrue(DatabricksMigrationModelExecutor.uncertain(new SQLException("lost")));
		assertTrue(DatabricksMigrationModelExecutor.uncertain(new SQLTimeoutException("slow", "42000")));
		assertTrue(DatabricksMigrationModelExecutor.uncertain(new SQLException("link", "08006")));
		assertFalse(DatabricksMigrationModelExecutor.uncertain(new SQLException("bad", "22003")));
	}

	@Test
	void parametersAreCastToDatabricksTypes() {
		assertEquals("STRING", DatabricksMigrationModelExecutor.parameterType(null));
		assertEquals("BIGINT", DatabricksMigrationModelExecutor.parameterType(1L));
		assertEquals("DECIMAL(4,2)", DatabricksMigrationModelExecutor.parameterType(new java.math.BigDecimal("12.34")));
		assertEquals("DECIMAL(3,3)", DatabricksMigrationModelExecutor.parameterType(new java.math.BigDecimal("0.001")));
		assertEquals("TIMESTAMP_NTZ", DatabricksMigrationModelExecutor.parameterType(java.time.LocalDateTime.MIN));
		assertThrows(IllegalArgumentException.class,
				() -> DatabricksMigrationModelExecutor.parameterType(java.time.LocalTime.NOON));
	}

	@Test
	void unsupportedSettingsAndTransactionsFailBeforeAnyQuery() {
		var calls = new ArrayList<String>();
		var models = List.of(table("t", List.of(), List.of()));
		for (var settings : List.of(new MigrationModelExecutionSettings(Replacement.AUTO, null, true),
				new MigrationModelExecutionSettings(Replacement.TRUNCATE, null),
				new MigrationModelExecutionSettings(Replacement.DELETE, null),
				new MigrationModelExecutionSettings(Replacement.AUTO, Duration.ofSeconds(3))))
			assertThrows(IllegalArgumentException.class,
					() -> executor.beginRun(connection(true, calls), models, settings));
		assertTrue(calls.isEmpty(), calls.toString());
		assertThrows(IllegalArgumentException.class, () -> executor.validateModels(connection(false, calls), models));
		assertEquals(List.of("getAutoCommit"), calls);
		assertThrows(IllegalArgumentException.class, () -> executor.validateModels(connection(true, calls),
				List.of(table("t", List.of(column("d", DataType.DECIMAL, 40L, 2)), List.of()))));
		assertThrows(IllegalStateException.class,
				() -> executor.materialize(connection(true, calls), models.getFirst(), "SELECT 1 AS a"));
	}
}
