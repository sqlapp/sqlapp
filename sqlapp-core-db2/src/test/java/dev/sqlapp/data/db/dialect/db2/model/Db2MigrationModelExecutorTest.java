/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.model;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelColumn;
import dev.sqlapp.data.schemas.migration.MigrationModelUnitTestDefinition;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings.Replacement;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;

class Db2MigrationModelExecutorTest {
	@SuppressWarnings("unchecked")
	private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
		return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler);
	}

	private static ResultSet rows(List<Object[]> values) {
		int[] position = { -1 };
		return proxy(ResultSet.class, (p, m, a) -> switch (m.getName()) {
		case "next" -> ++position[0] < values.size();
		case "getString" -> (String) values.get(position[0])[(Integer) a[0] - 1];
		case "getInt" -> ((Number) values.get(position[0])[(Integer) a[0] - 1]).intValue();
		case "close" -> null;
		default -> throw new AssertionError(m.getName());
		});
	}

	/**
	 * Read-only fake: CURRENT SCHEMA is APP, the catalog returns the given
	 * relation rows and primary keys; any other statement fails the test.
	 */
	private static Connection catalog(int major, int minor, List<Object[]> relations, List<Object[]> keys,
			List<String> queries) {
		var metadata = proxy(DatabaseMetaData.class, (p, m, a) -> switch (m.getName()) {
		case "getDatabaseMajorVersion" -> major;
		case "getDatabaseMinorVersion" -> minor;
		case "getDatabaseProductVersion" -> "SQL" + major + "0" + minor + "0";
		default -> throw new AssertionError(m.getName());
		});
		return proxy(Connection.class, (p, m, a) -> switch (m.getName()) {
		case "getMetaData" -> metadata;
		case "isReadOnly" -> false;
		case "createStatement" -> proxy(Statement.class, (s, sm, sa) -> switch (sm.getName()) {
		case "executeQuery" -> {
			queries.add(sa[0].toString());
			assertEquals("VALUES (CURRENT SCHEMA)", sa[0]);
			yield rows(List.<Object[]>of(new Object[] { "APP     " }));
		}
		case "close" -> null;
		default -> throw new AssertionError(sm.getName());
		});
		case "prepareStatement" -> {
			String sql = a[0].toString();
			queries.add(sql);
			yield proxy(PreparedStatement.class, (s, sm, sa) -> switch (sm.getName()) {
			case "setString" -> null;
			case "executeQuery" -> rows(sql.contains("SYSCAT.TABCONST") ? keys : relations);
			case "close" -> null;
			default -> throw new AssertionError(sm.getName());
			});
		}
		default -> throw new AssertionError("Unexpected connection operation: " + m.getName());
		});
	}

	private static Object[] relation(String schema, String name, String type, String remarks, int foreignKeys) {
		return new Object[] { schema, name, type, remarks, "N", "N", " ", 0, foreignKeys, 0, 0, 0 };
	}

	private static MigrationModel declared() {
		return new MigrationModel("Order", "MART", "SELECT 1 AS id", MigrationModel.Materialization.TABLE, Map.of(),
				List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
						new MigrationModelColumn("total", DataType.DECIMAL, 12L, 2, false)),
				List.of("id"));
	}

	private static Db2MigrationModelExecutor executor() {
		return new Db2MigrationModelExecutor(DialectResolver.getInstance().getDialect("DB2", 11, 5, null));
	}

	@Test
	void providerResolvesLuw115AndLaterOnly() {
		for (int[] version : new int[][] { { 11, 5 }, { 12, 1 } }) {
			var dialect = DialectResolver.getInstance().getDialect("DB2", version[0], version[1], null);
			assertInstanceOf(Db2MigrationModelExecutor.class, MigrationModelExecutorResolver.resolve(dialect));
		}
		for (int[] version : new int[][] { { 11, 1 }, { 10, 5 } }) {
			var dialect = DialectResolver.getInstance().getDialect("DB2", version[0], version[1], null);
			assertTrue(MigrationModelExecutorResolver.find(dialect).isEmpty());
		}
		var executor = executor();
		assertTrue(executor.supportsTransactions());
		assertFalse(executor.supportsTreeSteps());
		assertFalse(executor.supportsStorage(MigrationModel.Storage.COLUMNSTORE));
	}

	@Test
	void markerFitsTheTableCommentAndRejectsOtherText() {
		String text = Db2MigrationModelExecutor.markerText("MART", "Order", "a".repeat(128));
		assertTrue(text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 254, text);
		var marker = Db2MigrationModelExecutor.Marker.parse(text);
		assertEquals(Db2MigrationModelExecutor.Marker.id("MART", "Order"), marker.id());
		assertEquals("a".repeat(128), marker.lineage());
		assertNotEquals(marker.id(), Db2MigrationModelExecutor.Marker.id("MART", "ORDER"));
		assertNotEquals(marker.id(), Db2MigrationModelExecutor.Marker.id("MAR", "TOrder"));
		String real = "sha256:" + "0123456789abcdef".repeat(4);
		assertTrue(Db2MigrationModelExecutor.LINEAGE.matcher(real).matches());
		assertEquals(real, Db2MigrationModelExecutor.Marker
				.parse(Db2MigrationModelExecutor.markerText("MART", "Order", real)).lineage());
		assertFalse(Db2MigrationModelExecutor.LINEAGE.matcher("has space").matches());
		assertNull(Db2MigrationModelExecutor.Marker.parse(null));
		assertNull(Db2MigrationModelExecutor.Marker.parse("orders of the day"));
		assertNull(Db2MigrationModelExecutor.Marker.parse("sqlapp-db2-transform:1 lineage=x"));
		assertNull(Db2MigrationModelExecutor.Marker.parse("sqlapp-db2-transform:1 id=a id=b"));
		assertNull(Db2MigrationModelExecutor.Marker.parse("sqlapp-db2-transform:1 id=a owner=b"));
		assertNull(Db2MigrationModelExecutor.Marker.parse("sqlapp-transform:1 id=a"));
	}

	@Test
	void lockTimeoutIsWholeSecondsAndTimeoutsAreRecognised() {
		assertEquals(3, Db2MigrationModelExecutor.lockTimeoutSeconds(null));
		assertEquals(10, Db2MigrationModelExecutor.lockTimeoutSeconds(Duration.ofSeconds(10)));
		for (var invalid : List.of(Duration.ofMillis(1500), Duration.ZERO, Duration.ofSeconds(32768)))
			assertThrows(IllegalArgumentException.class, () -> Db2MigrationModelExecutor.lockTimeoutSeconds(invalid));
		assertTrue(Db2MigrationModelExecutor.lockTimedOut(new SQLException("timeout", "40001", -911)));
		assertTrue(Db2MigrationModelExecutor
				.lockTimedOut(new SQLException("wrapped", "XX000", 0, new SQLException("t", "40001", -911))));
		assertFalse(Db2MigrationModelExecutor.lockTimedOut(new SQLException("duplicate", "23505", -803)));
	}

	@Test
	void settingsTheEngineCannotHonourFailBeforeAnyStatement() {
		var queries = new ArrayList<String>();
		var connection = proxy(Connection.class, (p, m, a) -> switch (m.getName()) {
		case "getAutoCommit" -> false;
		default -> throw new AssertionError("Unexpected connection operation: " + m.getName());
		});
		for (var settings : List.of(new MigrationModelExecutionSettings(Replacement.TRUNCATE, null),
				new MigrationModelExecutionSettings(Replacement.AUTO, null, true),
				new MigrationModelExecutionSettings(Replacement.DELETE, Duration.ofMillis(10))))
			assertThrows(IllegalArgumentException.class, () -> executor().beginRun(connection, List.of(declared()), settings));
		var autoCommit = proxy(Connection.class, (p, m, a) -> m.getName().equals("getAutoCommit") ? true : null);
		assertThrows(IllegalArgumentException.class,
				() -> executor().beginRun(autoCommit, List.of(declared()), MigrationModelExecutionSettings.DEFAULT));
		assertTrue(queries.isEmpty());
	}

	@Test
	void validatesVersionNamesTypesAndViewParameters() {
		var queries = new ArrayList<String>();
		assertThrows(IllegalArgumentException.class,
				() -> executor().validateModels(catalog(11, 1, List.of(), List.of(), queries), List.of(declared())));
		var connection = catalog(11, 5, List.of(), List.of(), queries);
		var reserved = new MigrationModel(Db2MigrationModelExecutor.LOCK_TABLE, "SELECT 1 AS X FROM SYSIBM.SYSDUMMY1",
				MigrationModel.Materialization.TABLE);
		assertThrows(IllegalArgumentException.class, () -> executor().validateModels(connection, List.of(reserved)));
		var view = new MigrationModel("v", "MART", "SELECT /*value*/1 AS X FROM SYSIBM.SYSDUMMY1",
				MigrationModel.Materialization.VIEW, Map.of("value", 1));
		assertThrows(IllegalArgumentException.class, () -> executor().validateModels(connection, List.of(view)));
		var clob = new MigrationModel("t", "MART", "SELECT 1", MigrationModel.Materialization.TABLE, Map.of(),
				List.of(new MigrationModelColumn("c", DataType.CLOB, null, null, false)), List.of());
		assertThrows(IllegalArgumentException.class, () -> executor().validateModels(connection, List.of(clob)));
		var floating = new MigrationModel("t", "MART", "SELECT 1", MigrationModel.Materialization.TABLE, Map.of(),
				List.of(new MigrationModelColumn("c", DataType.DOUBLE, null, null, false)), List.of("c"));
		assertThrows(IllegalArgumentException.class, () -> executor().validateModels(connection, List.of(floating)));
		var binary = new MigrationModel("t", "MART", "SELECT 1", MigrationModel.Materialization.TABLE, Map.of(),
				List.of(new MigrationModelColumn("c", DataType.VARBINARY, null, null, false)), List.of());
		assertThrows(IllegalArgumentException.class, () -> executor().validateModels(connection, List.of(binary)));
		var tooLong = new MigrationModel("t" + "x".repeat(128), "SELECT 1", MigrationModel.Materialization.TABLE);
		assertThrows(IllegalArgumentException.class, () -> executor().validateModels(connection, List.of(tooLong)));
	}

	@Test
	void catalogIsReadOnceForTheSetAndOwnershipIsChecked() throws Exception {
		var queries = new ArrayList<String>();
		var executor = executor();
		executor.validateModels(catalog(11, 5, List.of(), List.of(), queries), List.of(declared()));
		assertEquals("\"MART\".\"Order\"", executor.relation(declared()));
		assertEquals(3, queries.size(), queries.toString());
		assertTrue(queries.get(1).contains("SYSCAT.TABCONST"));
		assertTrue(queries.get(2).contains("SYSCAT.TABLES"));

		String managed = Db2MigrationModelExecutor.markerText("MART", "Order", null);
		executor.validateModels(catalog(11, 5, List.<Object[]>of(relation("MART", "Order", "T", managed, 0)),
				List.<Object[]>of(new Object[] { "MART", "Order", "id" }), queries), List.of(declared()));

		var refusals = List.<Object[]>of(relation("MART", "Order", "T", null, 0),
				relation("MART", "Order", "T", "a user comment", 0),
				relation("MART", "Order", "T", Db2MigrationModelExecutor.markerText("MART", "Orders", null), 0),
				relation("MART", "Order", "T", managed, 1), relation("MART", "Order", "V", managed, 0),
				relation("MART", "Order", "S", managed, 0),
				relation("MART", Db2MigrationModelExecutor.LOCK_TABLE, "T", "not ours", 0));
		for (Object[] refused : refusals) {
			var failure = assertThrows(IllegalArgumentException.class, () -> executor
					.validateModels(catalog(11, 5, List.<Object[]>of(refused), List.of(), queries), List.of(declared())));
			assertTrue(failure.getMessage().contains("nothing was changed"), failure.getMessage());
		}
	}

	@Test
	void fixturesPredicatesAndTypesUseDb2Syntax() {
		var executor = executor();
		assertEquals("(SELECT CAST(NULL AS VARCHAR(1)) AS \"a\", CAST(NULL AS VARCHAR(1)) AS \"b\" FROM SYSIBM.SYSDUMMY1 WHERE 1=0)",
				executor.fixtureRelation(new MigrationModelUnitTestDefinition.Fixture(List.of("a", "b"), List.of(), null)));
		assertEquals("(SELECT * FROM (VALUES (1, 'O''Reilly')) AS fixture(\"a\", \"b\"))", executor.fixtureRelation(
				new MigrationModelUnitTestDefinition.Fixture(List.of("a", "b"), List.of(List.of(1, "O'Reilly")), null)));
		assertEquals("CASE WHEN (x > 0) THEN 0 ELSE 1 END = 1", executor.predicateNotTrue("x > 0"));
		assertEquals("DECIMAL(12,2)", executor.type(new Column("c").setDataType(DataType.DECIMAL).setLength(12L).setScale(2)));
		assertEquals("VARCHAR(10)", executor.type(new Column("c").setDataType(DataType.VARCHAR).setLength(10L)));
		assertEquals("INTEGER", executor.type(new Column("c").setDataType(DataType.INT)));
	}

	@Test
	void parameterTypesGiveTheStageDefiniteColumns() {
		assertEquals("VARCHAR(32672)", Db2MigrationModelExecutor.parameterType("x"));
		assertEquals("VARCHAR(32672)", Db2MigrationModelExecutor.parameterType(null));
		assertEquals("INTEGER", Db2MigrationModelExecutor.parameterType(1));
		assertEquals("BIGINT", Db2MigrationModelExecutor.parameterType(1L));
		assertEquals("BOOLEAN", Db2MigrationModelExecutor.parameterType(true));
		assertEquals("DECIMAL(31,2)", Db2MigrationModelExecutor.parameterType(new java.math.BigDecimal("12.34")));
		assertEquals("DATE", Db2MigrationModelExecutor.parameterType(java.time.LocalDate.of(2026, 1, 1)));
		assertEquals("TIMESTAMP(9)", Db2MigrationModelExecutor.parameterType(java.time.LocalDateTime.of(2026, 1, 1, 0, 0)));
		assertThrows(IllegalArgumentException.class,
				() -> Db2MigrationModelExecutor.parameterType(new java.math.BigDecimal("1e40")));
		assertThrows(IllegalArgumentException.class, () -> Db2MigrationModelExecutor.parameterType(new Object()));
	}

	@Test
	void buildsRequireBeginRun() {
		var connection = proxy(Connection.class, (p, m, a) -> m.getName().equals("getAutoCommit") ? false : null);
		assertThrows(IllegalStateException.class, () -> executor().materialize(connection, declared(), "SELECT 1"));
	}

	@Test
	void evidenceNamesTheResolvedReplacementWithoutTransactionId() {
		var evidence = executor().transactionEvidence(null);
		assertEquals("DB2", evidence.product());
		assertEquals(Replacement.DELETE, evidence.replacement());
		assertEquals(3000L, evidence.lockTimeoutMillis());
		assertNull(evidence.transactionId());
		assertNull(evidence.statusQuery());
	}
}
