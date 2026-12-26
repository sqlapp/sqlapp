/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.model;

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

class SapHanaMigrationModelExecutorTest {
	private static final int FLAGS = 18;

	@SuppressWarnings("unchecked")
	private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
		return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler);
	}

	private static ResultSet rows(List<Object[]> values) {
		int[] position = { -1 };
		return proxy(ResultSet.class, (p, m, a) -> switch (m.getName()) {
		case "next" -> ++position[0] < values.size();
		case "getString" -> (String) values.get(position[0])[(Integer) a[0] - 1];
		case "getLong" -> ((Number) values.get(position[0])[(Integer) a[0] - 1]).longValue();
		case "close" -> null;
		default -> throw new AssertionError(m.getName());
		});
	}

	/**
	 * Read-only fake: CURRENT_SCHEMA is APP, the catalog returns the given relation
	 * rows and primary keys; any other statement fails the test.
	 */
	private static Connection catalog(int major, List<Object[]> relations, List<Object[]> keys, List<String> queries) {
		var metadata = proxy(DatabaseMetaData.class, (p, m, a) -> switch (m.getName()) {
		case "getDatabaseMajorVersion" -> major;
		case "getDatabaseProductVersion" -> major + ".00.088.00";
		default -> throw new AssertionError(m.getName());
		});
		return proxy(Connection.class, (p, m, a) -> switch (m.getName()) {
		case "getMetaData" -> metadata;
		case "isReadOnly" -> false;
		case "createStatement" -> proxy(Statement.class, (s, sm, sa) -> switch (sm.getName()) {
		case "executeQuery" -> {
			queries.add(sa[0].toString());
			assertEquals("SELECT CURRENT_SCHEMA FROM DUMMY", sa[0]);
			yield rows(List.<Object[]>of(new Object[] { "APP" }));
		}
		case "close" -> null;
		default -> throw new AssertionError(sm.getName());
		});
		case "prepareStatement" -> {
			String sql = a[0].toString();
			queries.add(sql);
			yield proxy(PreparedStatement.class, (s, sm, sa) -> switch (sm.getName()) {
			case "setString" -> null;
			case "executeQuery" -> rows(sql.contains("FROM CONSTRAINTS") ? keys : relations);
			case "close" -> null;
			default -> throw new AssertionError(sm.getName());
			});
		}
		default -> throw new AssertionError("Unexpected connection operation: " + m.getName());
		});
	}

	/** A catalog row; flag is the index of one unsafe feature to set, or -1. */
	private static Object[] relation(String schema, String name, String kind, String store, String comment, int flag) {
		Object[] row = new Object[5 + FLAGS];
		row[0] = schema;
		row[1] = name;
		row[2] = kind;
		row[3] = store;
		row[4] = comment;
		for (int i = 0; i < FLAGS; i++)
			row[5 + i] = i == flag ? 1L : 0L;
		return row;
	}

	private static MigrationModel declared(MigrationModel.Storage storage) {
		return new MigrationModel("Order", "MART", "SELECT 1 AS id FROM DUMMY", MigrationModel.Materialization.TABLE,
				Map.of(), List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
						new MigrationModelColumn("total", DataType.DECIMAL, 12L, 2, false)),
				List.of("id"), storage);
	}

	private static MigrationModel declared() {
		return declared(MigrationModel.Storage.DEFAULT);
	}

	private static SapHanaMigrationModelExecutor executor() {
		return new SapHanaMigrationModelExecutor(DialectResolver.getInstance().getDialect("HDB", 2, 0, null));
	}

	@Test
	void providerResolvesSapHana2ButNotCloud() {
		var dialect = DialectResolver.getInstance().getDialect("HDB", 2, 0, null);
		assertInstanceOf(SapHanaMigrationModelExecutor.class, MigrationModelExecutorResolver.resolve(dialect));
		var cloud = DialectResolver.getInstance().getDialect("HDB", 4, 0, null);
		assertTrue(MigrationModelExecutorResolver.find(cloud).isEmpty());
		var executor = executor();
		assertTrue(executor.supportsTransactions());
		assertFalse(executor.supportsTreeSteps());
		assertTrue(executor.supportsStorage(MigrationModel.Storage.ROWSTORE));
		assertTrue(executor.supportsStorage(MigrationModel.Storage.COLUMNSTORE));
	}

	@Test
	void markerIdentifiesTheResolvedRelationAndRejectsOtherText() {
		String real = "sha256:" + "0123456789abcdef".repeat(4);
		var marker = SapHanaMigrationModelExecutor.Marker
				.parse(SapHanaMigrationModelExecutor.markerText("MART", "Order", real));
		assertEquals(SapHanaMigrationModelExecutor.Marker.id("MART", "Order"), marker.id());
		assertEquals(real, marker.lineage());
		assertTrue(SapHanaMigrationModelExecutor.LINEAGE.matcher(real).matches());
		assertFalse(SapHanaMigrationModelExecutor.LINEAGE.matcher("has space").matches());
		assertNotEquals(marker.id(), SapHanaMigrationModelExecutor.Marker.id("MART", "ORDER"));
		assertNotEquals(marker.id(), SapHanaMigrationModelExecutor.Marker.id("MAR", "TOrder"));
		assertNull(SapHanaMigrationModelExecutor.Marker.parse(null));
		assertNull(SapHanaMigrationModelExecutor.Marker.parse("orders of the day"));
		assertNull(SapHanaMigrationModelExecutor.Marker.parse("sqlapp-hana-transform:1 lineage=x"));
		assertNull(SapHanaMigrationModelExecutor.Marker.parse("sqlapp-hana-transform:1 id=a id=b"));
		assertNull(SapHanaMigrationModelExecutor.Marker.parse("sqlapp-hana-transform:1 id=a owner=b"));
		assertNull(SapHanaMigrationModelExecutor.Marker.parse("sqlapp-db2-transform:1 id=a"));
	}

	@Test
	void lockTimeoutIsWholeMillisecondsAndRollbacksAreRecognised() {
		assertEquals(3000, SapHanaMigrationModelExecutor.lockTimeoutMillis(null));
		assertEquals(1500, SapHanaMigrationModelExecutor.lockTimeoutMillis(Duration.ofMillis(1500)));
		for (var invalid : List.of(Duration.ofNanos(1500), Duration.ZERO, Duration.ofMillis(-1),
				Duration.ofMillis(Integer.MAX_VALUE + 1L)))
			assertThrows(IllegalArgumentException.class,
					() -> SapHanaMigrationModelExecutor.lockTimeoutMillis(invalid));
		assertTrue(SapHanaMigrationModelExecutor.rolledBack(new SQLException("timeout", "HY000", 131)));
		assertTrue(SapHanaMigrationModelExecutor.rolledBack(new SQLException("deadlock", "HY000", 133)));
		assertTrue(SapHanaMigrationModelExecutor
				.rolledBack(new SQLException("wrapped", "XX000", 0, new SQLException("t", "HY000", 131))));
		assertFalse(SapHanaMigrationModelExecutor.rolledBack(new SQLException("duplicate", "23000", 301)));
	}

	@Test
	void settingsTheEngineCannotHonourFailBeforeAnyStatement() {
		var connection = proxy(Connection.class, (p, m, a) -> switch (m.getName()) {
		case "getAutoCommit" -> false;
		default -> throw new AssertionError("Unexpected connection operation: " + m.getName());
		});
		for (var settings : List.of(new MigrationModelExecutionSettings(Replacement.AUTO, null, true),
				new MigrationModelExecutionSettings(Replacement.DELETE, Duration.ofNanos(10))))
			assertThrows(IllegalArgumentException.class,
					() -> executor().beginRun(connection, List.of(declared()), settings));
		var autoCommit = proxy(Connection.class, (p, m, a) -> m.getName().equals("getAutoCommit") ? true : null);
		assertThrows(IllegalArgumentException.class,
				() -> executor().beginRun(autoCommit, List.of(declared()), MigrationModelExecutionSettings.DEFAULT));
	}

	@Test
	void validatesVersionNamesTypesAndViewParameters() {
		var queries = new ArrayList<String>();
		assertThrows(IllegalArgumentException.class,
				() -> executor().validateModels(catalog(1, List.of(), List.of(), queries), List.of(declared())));
		var connection = catalog(2, List.of(), List.of(), queries);
		var reserved = new MigrationModel(SapHanaMigrationModelExecutor.LOCK_TABLE, "SELECT 1 AS X FROM DUMMY",
				MigrationModel.Materialization.TABLE);
		assertThrows(IllegalArgumentException.class, () -> executor().validateModels(connection, List.of(reserved)));
		var view = new MigrationModel("v", "MART", "SELECT /*value*/1 AS X FROM DUMMY",
				MigrationModel.Materialization.VIEW, Map.of("value", 1));
		assertThrows(IllegalArgumentException.class, () -> executor().validateModels(connection, List.of(view)));
		// The model itself already requires text lengths; the executor adds the rest.
		for (var type : List.of(DataType.NCLOB, DataType.DECIMAL, DataType.VARBINARY))
			assertThrows(IllegalArgumentException.class, () -> executor().validateModels(connection,
					List.of(new MigrationModel("t", "MART", "SELECT 1 FROM DUMMY", MigrationModel.Materialization.TABLE,
							Map.of(), List.of(new MigrationModelColumn("c", type, null, null, false)), List.of()))),
					type.toString());
		var floating = new MigrationModel("t", "MART", "SELECT 1 FROM DUMMY", MigrationModel.Materialization.TABLE,
				Map.of(), List.of(new MigrationModelColumn("c", DataType.DOUBLE, null, null, false)), List.of("c"));
		assertThrows(IllegalArgumentException.class, () -> executor().validateModels(connection, List.of(floating)));
		var tooLong = new MigrationModel("t" + "x".repeat(127), "SELECT 1 FROM DUMMY",
				MigrationModel.Materialization.TABLE);
		assertThrows(IllegalArgumentException.class, () -> executor().validateModels(connection, List.of(tooLong)));
	}

	@Test
	void catalogIsReadOnceForTheSetAndOwnershipIsChecked() throws Exception {
		var queries = new ArrayList<String>();
		var executor = executor();
		executor.validateModels(catalog(2, List.of(), List.of(), queries), List.of(declared()));
		assertEquals("\"MART\".\"Order\"", executor.relation(declared()));
		assertEquals(3, queries.size(), queries.toString());
		assertTrue(queries.get(1).contains("FROM CONSTRAINTS"));
		assertTrue(queries.get(2).contains("FROM TABLES T") && queries.get(2).contains("FROM VIEWS V"));

		String managed = SapHanaMigrationModelExecutor.markerText("MART", "Order", null);
		List<Object[]> key = List.<Object[]>of(new Object[] { "MART", "Order", "id" });
		executor.validateModels(
				catalog(2, List.<Object[]>of(relation("MART", "Order", "T", "COLUMN", managed, -1)), key, queries),
				List.of(declared()));
		executor.validateModels(
				catalog(2, List.<Object[]>of(relation("MART", "Order", "T", "ROW", managed, -1)), key, queries),
				List.of(declared(MigrationModel.Storage.ROWSTORE)));

		var refusals = new ArrayList<Object[]>(List.of(relation("MART", "Order", "T", "COLUMN", null, -1),
				relation("MART", "Order", "T", "COLUMN", "a user comment", -1),
				relation("MART", "Order", "T", "COLUMN",
						SapHanaMigrationModelExecutor.markerText("MART", "Orders", null), -1),
				relation("MART", "Order", "V", "ROW", managed, -1),
				relation("MART", SapHanaMigrationModelExecutor.LOCK_TABLE, "T", "COLUMN", "not ours", -1)));
		for (int flag = 0; flag < FLAGS; flag++)
			refusals.add(relation("MART", "Order", "T", "COLUMN", managed, flag));
		for (Object[] refused : refusals) {
			var failure = assertThrows(IllegalArgumentException.class, () -> executor
					.validateModels(catalog(2, List.<Object[]>of(refused), key, queries), List.of(declared())));
			assertTrue(failure.getMessage().contains("nothing was changed"), failure.getMessage());
		}
		var store = assertThrows(IllegalArgumentException.class,
				() -> executor.validateModels(catalog(2,
						List.<Object[]>of(relation("MART", "Order", "T", "COLUMN", managed, -1)), key, queries),
						List.of(declared(MigrationModel.Storage.ROWSTORE))));
		assertTrue(store.getMessage().contains("storage ROWSTORE"), store.getMessage());
	}

	@Test
	void fixturesPredicatesAndTypesUseSapHanaSyntax() {
		var executor = executor();
		assertEquals(
				"(SELECT CAST(NULL AS NVARCHAR(1)) AS \"a\", CAST(NULL AS NVARCHAR(1)) AS \"b\" FROM DUMMY WHERE 1=0)",
				executor.fixtureRelation(
						new MigrationModelUnitTestDefinition.Fixture(List.of("a", "b"), List.of(), null)));
		assertEquals(
				"(SELECT 1 AS \"a\", N'O''Reilly' AS \"b\" FROM DUMMY UNION ALL SELECT NULL AS \"a\", TRUE AS \"b\" FROM DUMMY)",
				executor.fixtureRelation(new MigrationModelUnitTestDefinition.Fixture(List.of("a", "b"),
						List.of(List.of(1, "O'Reilly"), java.util.Arrays.asList(null, true)), null)));
		assertEquals("CASE WHEN (x > 0) THEN 0 ELSE 1 END = 1", executor.predicateNotTrue("x > 0"));
		assertEquals("DECIMAL(12,2)",
				executor.type(new Column("c").setDataType(DataType.DECIMAL).setLength(12L).setScale(2)));
		assertEquals("NVARCHAR(10)", executor.type(new Column("c").setDataType(DataType.NVARCHAR).setLength(10L)));
		assertEquals("INTEGER", executor.type(new Column("c").setDataType(DataType.INT)));
		assertEquals("TIMESTAMP", executor.type(new Column("c").setDataType(DataType.TIMESTAMP)));
	}

	@Test
	void parameterTypesGiveTheStageDefiniteColumnsWithoutTruncation() {
		assertEquals("NVARCHAR(5000)", SapHanaMigrationModelExecutor.parameterType("x"));
		assertEquals("NVARCHAR(5000)", SapHanaMigrationModelExecutor.parameterType(null));
		assertEquals("INTEGER", SapHanaMigrationModelExecutor.parameterType(1));
		assertEquals("BIGINT", SapHanaMigrationModelExecutor.parameterType(1L));
		assertEquals("BOOLEAN", SapHanaMigrationModelExecutor.parameterType(true));
		assertEquals("DECIMAL(38,2)", SapHanaMigrationModelExecutor.parameterType(new java.math.BigDecimal("12.34")));
		assertEquals("DATE", SapHanaMigrationModelExecutor.parameterType(java.time.LocalDate.of(2026, 1, 1)));
		assertEquals("TIMESTAMP",
				SapHanaMigrationModelExecutor.parameterType(java.time.LocalDateTime.of(2026, 1, 1, 0, 0)));
		assertThrows(IllegalArgumentException.class,
				() -> SapHanaMigrationModelExecutor.parameterType("x".repeat(5001)));
		assertThrows(IllegalArgumentException.class, () -> SapHanaMigrationModelExecutor.parameterType(new byte[5001]));
		assertThrows(IllegalArgumentException.class,
				() -> SapHanaMigrationModelExecutor.parameterType(new java.math.BigDecimal("1e40")));
		assertThrows(IllegalArgumentException.class, () -> SapHanaMigrationModelExecutor.parameterType(new Object()));
	}

	@Test
	void buildsRequireBeginRun() {
		var connection = proxy(Connection.class, (p, m, a) -> m.getName().equals("getAutoCommit") ? false : null);
		assertThrows(IllegalStateException.class, () -> executor().materialize(connection, declared(), "SELECT 1"));
	}

	@Test
	void evidenceNamesTheReplacementWithoutTransactionId() {
		var evidence = executor().transactionEvidence(null);
		assertEquals("SAP HANA", evidence.product());
		assertEquals(Replacement.DELETE, evidence.replacement());
		assertEquals(3000L, evidence.lockTimeoutMillis());
		assertNull(evidence.transactionId());
		assertNull(evidence.statusQuery());
	}
}
