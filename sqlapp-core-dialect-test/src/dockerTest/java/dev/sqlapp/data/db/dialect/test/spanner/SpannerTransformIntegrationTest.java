/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.spanner;

import static org.junit.jupiter.api.Assertions.*;

import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.spanner.model.SpannerMigrationModelExecutor;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelColumn;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings.Replacement;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;

/**
 * sqlapp Transform on the Cloud Spanner emulator. Each test creates its own
 * database, so the tests share nothing but the emulator. The emulator does not
 * enforce the mutation limit of a commit; the executor's own estimate does.
 */
class SpannerTransformIntegrationTest {
	private static final GenericContainer<?> SPANNER = ReusableTestcontainers
			.configure(new GenericContainer<>(DockerImageName.parse("gcr.io/cloud-spanner-emulator/emulator:latest"))
					.withExposedPorts(9010)
					.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(2))));

	private final List<Connection> connections = new ArrayList<>();
	private String database;
	private Connection connection;

	@BeforeAll
	static void startContainer() {
		ReusableTestcontainers.start(SPANNER);
	}

	@AfterAll
	static void stopContainer() {
		ReusableTestcontainers.stop(SPANNER);
	}

	private Connection open() throws SQLException {
		var opened = DriverManager.getConnection("jdbc:cloudspanner://localhost:" + SPANNER.getMappedPort(9010)
				+ "/projects/test-project/instances/test-instance/databases/" + database
				+ ";usePlainText=true;autoConfigEmulator=true");
		connections.add(opened);
		return opened;
	}

	@BeforeEach
	void createDatabase() throws SQLException {
		database = "t" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
		connection = open();
		sql("CREATE TABLE raw (id INT64 NOT NULL, v STRING(MAX), n FLOAT64) PRIMARY KEY (id)");
		sql("INSERT INTO raw (id, v, n) VALUES (1, 'one', 1.5), (2, 'two', 2.25)");
	}

	@AfterEach
	void close() throws SQLException {
		for (var opened : connections)
			opened.close();
		connections.clear();
	}

	private void sql(String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	private Object scalar(String sql) throws SQLException {
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
			assertTrue(rows.next(), sql);
			return rows.getObject(1);
		}
	}

	private long count(String sql) throws SQLException {
		return ((Number) scalar(sql)).longValue();
	}

	private boolean exists(String name) throws SQLException {
		return count("SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = '' AND TABLE_NAME = '" + name
				+ "'") == 1;
	}

	private String type(String table, String column) throws SQLException {
		return scalar("SELECT SPANNER_TYPE || ':' || IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME = '"
				+ table + "' AND COLUMN_NAME = '" + column + "'").toString();
	}

	private String lineage(String name) throws SQLException {
		return (String) scalar("SELECT FINGERPRINT FROM " + SpannerMigrationModelExecutor.STATE
				+ " WHERE OBJECT_NAME = '" + name.toLowerCase() + "'");
	}

	private static MigrationModelColumn column(String name, DataType type, Long length, Integer scale,
			boolean notNull) {
		return new MigrationModelColumn(name, type, length, scale, notNull);
	}

	private static MigrationModel model(String name, MigrationModel.Materialization kind,
			List<MigrationModelColumn> columns, List<String> keys) {
		return new MigrationModel(name, null, "SELECT 1 AS x", kind, Map.of(), columns, keys);
	}

	private static MigrationModel declared() {
		return model(
				"Typed", MigrationModel.Materialization.TABLE, List.of(column("id", DataType.INT, null, null, true),
						column("v", DataType.VARCHAR, 10L, null, false), column("n", DataType.DECIMAL, 5L, 2, false)),
				List.of("id"));
	}

	private static MigrationModel inferred() {
		return model("Plain", MigrationModel.Materialization.TABLE, List.of(), List.of());
	}

	private static MigrationModel view() {
		return model("Stage", MigrationModel.Materialization.VIEW, List.of(), List.of());
	}

	private static MigrationModel incremental() {
		return model("Fact", MigrationModel.Materialization.INCREMENTAL,
				List.of(column("id", DataType.BIGINT, null, null, true),
						column("part", DataType.BIGINT, null, null, true),
						column("v", DataType.VARCHAR, 10L, null, false)),
				List.of("id", "part"));
	}

	private SpannerMigrationModelExecutor begin(MigrationModelExecutionSettings settings, MigrationModel... models)
			throws SQLException {
		var executor = (SpannerMigrationModelExecutor) MigrationModelExecutorResolver.resolve(connection);
		executor.validateModels(connection, List.of(models));
		executor.beginRun(connection, List.of(models), settings);
		return executor;
	}

	private SpannerMigrationModelExecutor begin(MigrationModel... models) throws SQLException {
		return begin(MigrationModelExecutionSettings.DEFAULT, models);
	}

	@Test
	void buildsViewsAndTablesAndReplacesTheirRowsOnRebuild() throws Exception {
		var stage = view();
		var plain = inferred();
		var typed = declared();
		for (int run = 0; run < 2; run++) {
			var executor = begin(stage, plain, typed);
			assertFalse(executor.supportsTransactions());
			executor.materialize(connection, stage, "SELECT raw.id, raw.v, raw.n FROM raw");
			executor.materialize(connection, plain, "SELECT id, v FROM Stage");
			executor.materialize(connection, typed, "SELECT id, v, CAST(n AS NUMERIC) AS n FROM Stage");
			executor.endRun(connection);
			assertEquals(2 + run, count("SELECT COUNT(*) FROM Plain"));
			assertEquals(2 + run, count("SELECT COUNT(*) FROM Typed"));
			if (run == 0)
				sql("INSERT INTO raw (id, v, n) VALUES (3, 'three', 3)");
		}
		// The second run replaced the rows of the tables from the changed view.
		assertEquals(3, count("SELECT COUNT(*) FROM Typed"));
		assertEquals("2.25", scalar("SELECT CAST(n AS STRING) FROM Typed WHERE id = 2"));
		// Declared types and keys; the inferred table has a hidden generated key.
		assertEquals("INT64:NO", type("Typed", "id"));
		assertEquals("STRING(10):YES", type("Typed", "v"));
		assertEquals("NUMERIC:YES", type("Typed", "n"));
		assertEquals("STRING(MAX):YES", type("Plain", "v"));
		try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT * FROM Plain")) {
			assertEquals(2, rows.getMetaData().getColumnCount(), "the ownership key is hidden from SELECT *");
		}
		assertEquals(1, count("SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME = 'Plain'"
				+ " AND IS_HIDDEN AND STARTS_WITH(COLUMN_NAME, 'SQLAPP_ROW_')"));
		assertEquals(1, count("SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME = 'Typed'"
				+ " AND IS_HIDDEN AND STARTS_WITH(COLUMN_NAME, 'SQLAPP_TABLE_')"));
		assertEquals(3, count("SELECT COUNT(*) FROM " + SpannerMigrationModelExecutor.STATE));
		assertNull(lineage("Typed"), "a TABLE model records no lineage");
	}

	@Test
	void mergesIncrementalDeltasAndKeepsLineageWithTheRows() throws Exception {
		var fact = incremental();
		var executor = begin(fact);
		executor.materializeIncremental(connection, fact, "SELECT 1 AS id, 1 AS part, 'a' AS v", false,
				"sha256:lineage1");
		assertEquals("sha256:lineage1", lineage("Fact"));
		executor = begin(fact);
		assertEquals("sha256:lineage1", executor.incrementalState(connection, fact).fingerprint());
		executor.materializeIncremental(connection, fact,
				"SELECT 1 AS id, 1 AS part, 'b' AS v UNION ALL SELECT 1, 2, 'c'", true, "sha256:lineage1");
		assertEquals("b", scalar("SELECT v FROM Fact WHERE part = 1"));
		assertEquals("c", scalar("SELECT v FROM Fact WHERE part = 2"));
		// Duplicate keys in a delta are refused with the rows unchanged.
		var duplicate = begin(fact);
		var failure = assertThrows(IllegalArgumentException.class, () -> duplicate.materializeIncremental(connection,
				fact, "SELECT 1 AS id, 1 AS part, 'x' AS v UNION ALL SELECT 1, 1, 'y'", true, "sha256:lineage1"));
		assertTrue(failure.getMessage().contains("duplicate primary key"), failure.getMessage());
		assertEquals("b", scalar("SELECT v FROM Fact WHERE part = 1"));
		var changed = begin(fact);
		assertThrows(IllegalArgumentException.class, () -> changed.materializeIncremental(connection, fact,
				"SELECT 1 AS id, 1 AS part, 'x' AS v", true, "sha256:lineage2"));
		executor = begin(fact);
		executor.materializeIncremental(connection, fact, "SELECT 9 AS id, 9 AS part, 'z' AS v", false,
				"sha256:lineage2");
		assertEquals("sha256:lineage2", lineage("Fact"));
		assertEquals(1, count("SELECT COUNT(*) FROM Fact"));
	}

	@Test
	void refusesValuesThatWouldChangeAndLeavesTheRowsAsTheyWere() throws Exception {
		var typed = declared();
		begin(typed).materialize(connection, typed, "SELECT id, v, CAST(n AS NUMERIC) AS n FROM raw");
		record Case(String sql, String reason) {
		}
		for (var change : List.of(new Case("SELECT 1 AS id, 'x' AS v, NUMERIC '1.234' AS n", "column n"),
				new Case("SELECT 1 AS id, 'x' AS v, NUMERIC '1000' AS n", "column n"),
				new Case("SELECT 1 AS id, 'x' AS v, 0.1 + 0.2 AS n", "column n"),
				new Case("SELECT 2.5 AS id, 'x' AS v, NUMERIC '1' AS n", "column id"),
				new Case("SELECT 4294967296 AS id, 'x' AS v, NUMERIC '1' AS n", "column id"),
				new Case("SELECT 1 AS id, 'abcdefghijk' AS v, NUMERIC '1' AS n", "longer"),
				new Case("SELECT CAST(NULL AS INT64) AS id, 'x' AS v, NUMERIC '1' AS n", "NULL"),
				new Case("SELECT 1 AS id, 'x' AS v, NUMERIC '1' AS n UNION ALL SELECT 1, 'y', NUMERIC '2'",
						"duplicate primary key"))) {
			var executor = begin(typed);
			var failure = assertThrows(IllegalArgumentException.class,
					() -> executor.materialize(connection, typed, change.sql()), change.sql());
			assertTrue(failure.getMessage().contains(change.reason()) && failure.getMessage().contains("nothing")
					|| failure.getMessage().contains("Nothing"), failure.getMessage());
			assertEquals(2, count("SELECT COUNT(*) FROM Typed"), change.sql());
		}
		// A failing first build leaves no table behind, so a retry can create it.
		var fresh = model("Fresh", MigrationModel.Materialization.TABLE,
				List.of(column("id", DataType.INT, null, null, true)), List.of("id"));
		assertThrows(IllegalArgumentException.class,
				() -> begin(fresh).materialize(connection, fresh, "SELECT 2.5 AS id"));
		assertFalse(exists("Fresh"));
		begin(fresh).materialize(connection, fresh, "SELECT 2 AS id");
		assertEquals(2L, count("SELECT id FROM Fresh"));
	}

	@Test
	void refusesBuildsOverTheMutationLimitOfOneCommit() throws Exception {
		// Wide rows reach the limit with few rows; the emulator itself enforces no
		// limit.
		String columns = java.util.stream.IntStream.rangeClosed(1, 41).mapToObj(i -> "x AS c" + i)
				.collect(java.util.stream.Collectors.joining(", "));
		String rows = "SELECT " + columns + " FROM UNNEST(GENERATE_ARRAY(1, %d)) x";
		var wide = inferred();
		// 1,800 rows of 41 columns and the hidden key: 75,604 mutations.
		begin(wide).materialize(connection, wide, rows.formatted(1_800));
		assertEquals(1_800, count("SELECT COUNT(*) FROM Plain"));
		// 1,800 deleted and 1,900 written rows: refused before the commit.
		var failure = assertThrows(IllegalArgumentException.class,
				() -> begin(wide).materialize(connection, wide, rows.formatted(1_900)));
		assertTrue(failure.getMessage().contains("mutations") && failure.getMessage().contains("nothing was changed"),
				failure.getMessage());
		assertEquals(1_800, count("SELECT COUNT(*) FROM Plain"));
		// A secondary index adds its key, stored and primary key columns to every row.
		sql("CREATE INDEX PlainByC1 ON Plain (c1) STORING (c2)");
		var indexed = assertThrows(IllegalArgumentException.class,
				() -> begin(wide).materialize(connection, wide, rows.formatted(1_700)));
		assertTrue(indexed.getMessage().contains("mutations"), indexed.getMessage());
		begin(wide).materialize(connection, wide, rows.formatted(500));
		assertEquals(500, count("SELECT COUNT(*) FROM Plain"));
		// A new table whose first build is refused is dropped again.
		var huge = model("Huge", MigrationModel.Materialization.TABLE, List.of(), List.of());
		assertThrows(IllegalArgumentException.class,
				() -> begin(huge).materialize(connection, huge, rows.formatted(2_000)));
		assertFalse(exists("Huge"));
	}

	@Test
	void refusesUnmanagedRecreatedAndUnsafeOutputsWithoutChanges() throws Exception {
		var typed = declared();
		sql("CREATE TABLE Typed (id INT64 NOT NULL, v STRING(10), n NUMERIC) PRIMARY KEY (id)");
		var unmanaged = assertThrows(IllegalArgumentException.class, () -> begin(typed));
		assertTrue(unmanaged.getMessage().contains("not managed"), unmanaged.getMessage());
		sql("DROP TABLE Typed");
		begin(typed).materialize(connection, typed, "SELECT id, v, CAST(n AS NUMERIC) AS n FROM raw");

		// Recreated outside sqlapp with the same name and visible columns.
		sql("DROP TABLE Typed");
		sql("CREATE TABLE Typed (id INT64 NOT NULL, v STRING(10), n NUMERIC) PRIMARY KEY (id)");
		var recreated = assertThrows(IllegalArgumentException.class, () -> begin(typed));
		assertTrue(recreated.getMessage().contains("recreated"), recreated.getMessage());
		sql("DROP TABLE Typed");
		begin(typed).materialize(connection, typed, "SELECT id, v, CAST(n AS NUMERIC) AS n FROM raw");

		for (String[] setup : List.of(
				new String[] { "CREATE TABLE Child (id INT64 NOT NULL, c INT64 NOT NULL) PRIMARY KEY (id, c),"
						+ " INTERLEAVE IN PARENT Typed ON DELETE CASCADE", "DROP TABLE Child", "interleaved" },
				new String[] {
						"CREATE TABLE Ref (r INT64 NOT NULL, id INT64,"
								+ " CONSTRAINT FK_REF FOREIGN KEY (id) REFERENCES Typed (id)) PRIMARY KEY (r)",
						"DROP TABLE Ref", "foreign keys" })) {
			sql(setup[0]);
			var unsafe = assertThrows(IllegalArgumentException.class, () -> begin(typed));
			assertTrue(unsafe.getMessage().contains(setup[2]), unsafe.getMessage());
			sql(setup[1]);
		}
		// A changed declaration and a changed kind are refused: no rebuildStructure.
		var wider = model(
				"Typed", MigrationModel.Materialization.TABLE, List.of(column("id", DataType.INT, null, null, true),
						column("v", DataType.VARCHAR, 20L, null, false), column("n", DataType.DECIMAL, 5L, 2, false)),
				List.of("id"));
		assertTrue(assertThrows(IllegalArgumentException.class, () -> begin(wider)).getMessage()
				.contains("rebuildStructure"));
		var asView = model("Typed", MigrationModel.Materialization.VIEW, List.of(), List.of());
		assertTrue(assertThrows(IllegalArgumentException.class, () -> begin(asView)).getMessage()
				.contains("rebuildStructure"));
		// An inferred table whose query changes its columns is refused when built.
		var plain = inferred();
		begin(plain).materialize(connection, plain, "SELECT id FROM raw");
		var widened = begin(plain);
		assertTrue(assertThrows(IllegalArgumentException.class,
				() -> widened.materialize(connection, plain, "SELECT id, v FROM raw")).getMessage()
				.contains("rebuildStructure"));
		assertEquals(2, count("SELECT COUNT(*) FROM Typed"));
		assertEquals(2, count("SELECT COUNT(*) FROM Plain"));
	}

	@Test
	void replacesViewsCompatiblyAndRefusesChangedColumns() throws Exception {
		var stage = view();
		var unqualified = assertThrows(IllegalArgumentException.class,
				() -> begin(stage).materialize(connection, stage, "SELECT id, v FROM raw"));
		assertTrue(unqualified.getMessage().contains("qualify"), unqualified.getMessage());
		assertFalse(exists("Stage"));
		begin(stage).materialize(connection, stage, "SELECT raw.id, raw.v FROM raw");
		sql("CREATE VIEW Dependent SQL SECURITY INVOKER AS SELECT Stage.id FROM Stage");
		begin(stage).materialize(connection, stage, "SELECT raw.id, raw.v, raw.n FROM raw");
		assertEquals(2, count("SELECT COUNT(*) FROM Dependent"));
		var changed = begin(stage);
		var failure = assertThrows(IllegalArgumentException.class,
				() -> changed.materialize(connection, stage, "SELECT raw.v FROM raw"));
		assertTrue(failure.getMessage().contains("nothing was changed"), failure.getMessage());
		assertEquals(3, connection.createStatement().executeQuery("SELECT * FROM Stage LIMIT 1").getMetaData()
				.getColumnCount());
		var parameters = new MigrationModel("Param", null, "SELECT /*min*/1 AS id", MigrationModel.Materialization.VIEW,
				Map.of("min", 1));
		assertThrows(IllegalArgumentException.class, () -> begin(parameters));
	}

	@Test
	void bindsParametersWithTheirTypes() throws Exception {
		var model = new MigrationModel("Param", null,
				"SELECT id, v FROM raw WHERE id >= /*min*/0 AND v <> /*skip*/'x' AND /*flag*/FALSE",
				MigrationModel.Materialization.TABLE, Map.of("min", 2L, "skip", "none", "flag", true), List.of(),
				List.of());
		begin(model).materialize(connection, model, model.sql());
		assertEquals(1, count("SELECT COUNT(*) FROM Param"));
		assertEquals("INT64:YES", type("Param", "id"));
	}

	@Test
	void refusesUnsupportedSettingsBeforeAnyChange() throws Exception {
		var typed = declared();
		for (var settings : List.of(new MigrationModelExecutionSettings(Replacement.AUTO, null, true),
				new MigrationModelExecutionSettings(Replacement.TRUNCATE, null),
				new MigrationModelExecutionSettings(Replacement.AUTO, Duration.ofSeconds(1))))
			assertThrows(IllegalArgumentException.class, () -> begin(settings, typed));
		connection.setAutoCommit(false);
		assertThrows(IllegalArgumentException.class, () -> begin(typed));
		connection.setAutoCommit(true);
		assertFalse(exists(SpannerMigrationModelExecutor.STATE));
		begin(new MigrationModelExecutionSettings(Replacement.DELETE, null), typed).materialize(connection, typed,
				"SELECT id, v, CAST(n AS NUMERIC) AS n FROM raw");
		assertEquals(2, count("SELECT COUNT(*) FROM Typed"));
	}

	@Test
	void commandChainBuildsTwiceAndMergesIncrementally(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory)
			throws Exception {
		String yaml = """
				models:
				  - name: stage
				    materialized: table
				    query: SELECT id, n FROM raw
				  - name: fact
				    materialized: incremental
				    columns:
				      - {name: id, type: BIGINT}
				      - {name: n, type: DOUBLE, notNull: true}
				    primaryKey: [id]
				    query: SELECT id, n FROM /*$ref*/stage
				    dataTests:
				      - expression: n >= 0
				  - name: total
				    query: SELECT SUM(f.n) AS n FROM /*$ref*/fact f
				unitTests:
				  - name: first-build
				    model: fact
				    given:
				      stage:
				        columns: [id, n]
				        rows: [[1, 10.5]]
				    expect:
				      rows: [[1, 10.5]]
				""";
		var file = directory.resolve("models.yaml");
		java.nio.file.Files.writeString(file, yaml, java.nio.charset.StandardCharsets.UTF_8);
		for (int iteration = 0; iteration < 2; iteration++) {
			var command = new dev.sqlapp.data.db.command.migration.model.ExecuteMigrationModelsCommand();
			command.setConfigurationFile(file.toFile());
			command.setDataSource(dataSource());
			command.run();
			assertTrue(command.getResult().isSuccess(), String.valueOf(command.getResult()));
			assertFalse(command.getResult().transactional());
			if (iteration == 0) {
				sql("UPDATE raw SET n = 20 WHERE id = 1");
				sql("INSERT INTO raw (id, v, n) VALUES (3, 'three', 30)");
			}
		}
		assertEquals(52.25, ((Number) scalar("SELECT n FROM total")).doubleValue(), 1e-9);
	}

	/** A DriverManager data source; the command closes the connections it opens. */
	private DataSource dataSource() {
		return new DataSource() {
			@Override
			public Connection getConnection() throws SQLException {
				return DriverManager.getConnection("jdbc:cloudspanner://localhost:" + SPANNER.getMappedPort(9010)
						+ "/projects/test-project/instances/test-instance/databases/" + database
						+ ";usePlainText=true;autoConfigEmulator=true");
			}

			@Override
			public Connection getConnection(String user, String password) throws SQLException {
				return getConnection();
			}

			@Override
			public PrintWriter getLogWriter() {
				return null;
			}

			@Override
			public void setLogWriter(PrintWriter out) {
			}

			@Override
			public void setLoginTimeout(int seconds) {
			}

			@Override
			public int getLoginTimeout() {
				return 0;
			}

			@Override
			public Logger getParentLogger() {
				return Logger.getGlobal();
			}

			@Override
			public <T> T unwrap(Class<T> iface) throws SQLException {
				throw new SQLException("Not a wrapper");
			}

			@Override
			public boolean isWrapperFor(Class<?> iface) {
				return false;
			}
		};
	}
}
