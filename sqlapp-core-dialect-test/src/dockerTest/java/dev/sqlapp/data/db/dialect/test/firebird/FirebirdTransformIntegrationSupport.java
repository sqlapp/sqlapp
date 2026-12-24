/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.firebird;

import static org.junit.jupiter.api.Assertions.*;

import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.firebird.model.FirebirdMigrationModelExecutor;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelColumn;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings.Replacement;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;

/**
 * Firebird Transform against a disposable Firebird container per version. The
 * database belongs to the test class; every user relation is dropped after each
 * test. Connections use auto-commit, as the Runner does for Firebird.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class FirebirdTransformIntegrationSupport {
	private static final String PASSWORD = "masterkey9";
	private GenericContainer<?> container;
	private final List<Connection> connections = new ArrayList<>();
	private Connection connection;

	/** The jacobalberty/firebird tag, such as v5.0. */
	protected abstract String tag();

	@BeforeAll
	void start() throws SQLException {
		container = new GenericContainer<>(DockerImageName.parse("jacobalberty/firebird:" + tag()))
				.withEnv("ISC_PASSWORD", PASSWORD).withEnv("FIREBIRD_DATABASE", "test.fdb")
				.withEnv("FIREBIRD_DATABASE_DEFAULT_CHARSET", "UTF8").withExposedPorts(3050)
				.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(3)));
		container.start();
		try (var setup = raw()) {
			System.out.println("Transform test server: " + setup.getMetaData().getDatabaseProductVersion());
		}
	}

	@AfterAll
	void stop() {
		if (container != null)
			container.stop();
	}

	private String url() {
		return "jdbc:firebirdsql://" + container.getHost() + ":" + container.getMappedPort(3050)
				+ "//firebird/data/test.fdb?encoding=UTF8";
	}

	private Connection raw() throws SQLException {
		SQLException last = null;
		for (int attempt = 0; attempt < 30; attempt++)
			try {
				return DriverManager.getConnection(url(), "SYSDBA", PASSWORD);
			} catch (SQLException e) {
				// The image creates the database after the port opens.
				last = e;
				try {
					Thread.sleep(1000);
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw e;
				}
			}
		throw last;
	}

	private Connection open() throws SQLException {
		var opened = raw();
		connections.add(opened);
		return opened;
	}

	@BeforeEach
	void connect() throws SQLException {
		connection = open();
	}

	@AfterEach
	void close() throws Exception {
		for (var opened : connections)
			opened.close();
		connections.clear();
		try (var cleanup = raw(); var statement = cleanup.createStatement()) {
			// Drop views before tables, and dependants before the relations they use.
			for (int round = 0; round < 10; round++) {
				List<String[]> objects = new ArrayList<>();
				try (var rows = statement.executeQuery("SELECT TRIM(RDB$RELATION_NAME), RDB$RELATION_TYPE FROM"
						+ " RDB$RELATIONS WHERE COALESCE(RDB$SYSTEM_FLAG, 0) = 0 ORDER BY RDB$RELATION_TYPE DESC")) {
					while (rows.next())
						objects.add(new String[] { rows.getString(1), rows.getString(2) });
				}
				if (objects.isEmpty())
					return;
				for (var object : objects)
					try {
						statement
								.execute(("1".equals(object[1]) ? "DROP VIEW \"" : "DROP TABLE \"") + object[0] + "\"");
					} catch (SQLException dependent) {
						// dropped in a later round
					}
			}
			fail("Could not drop the relations of the test");
		}
	}

	private MigrationModel model(String name, MigrationModel.Materialization kind, List<MigrationModelColumn> columns,
			List<String> keys) {
		return new MigrationModel(name, null, "SELECT 1 FROM RDB$DATABASE", kind, Map.of(), columns, keys);
	}

	private MigrationModel declared() {
		return model("Order", MigrationModel.Materialization.TABLE,
				List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
						new MigrationModelColumn("value", DataType.VARCHAR, 10L, null, false)),
				List.of("id"));
	}

	private MigrationModel incremental() {
		return model("Fact", MigrationModel.Materialization.INCREMENTAL,
				List.of(new MigrationModelColumn("id", DataType.INT, null, null, false),
						new MigrationModelColumn("part", DataType.INT, null, null, false),
						new MigrationModelColumn("value", DataType.VARCHAR, 10L, null, true)),
				List.of("id", "part"));
	}

	private MigrationModel view() {
		return model("Summary", MigrationModel.Materialization.VIEW, List.of(), List.of());
	}

	private FirebirdMigrationModelExecutor begin(Connection on, MigrationModelExecutionSettings settings,
			MigrationModel... models) throws SQLException {
		var executor = (FirebirdMigrationModelExecutor) MigrationModelExecutorResolver.resolve(on);
		executor.validateModels(on, List.of(models));
		executor.beginRun(on, List.of(models), settings);
		return executor;
	}

	private FirebirdMigrationModelExecutor begin(MigrationModel... models) throws SQLException {
		return begin(connection, MigrationModelExecutionSettings.DEFAULT, models);
	}

	private Object scalar(String sql) throws SQLException {
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
			return rows.next() ? rows.getObject(1) : null;
		}
	}

	private long count(String sql) throws SQLException {
		return ((Number) scalar(sql)).longValue();
	}

	private void sql(String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	private Object relationId(String name) throws SQLException {
		return scalar("SELECT RDB$RELATION_ID FROM RDB$RELATIONS WHERE RDB$RELATION_NAME = '" + name + "'");
	}

	private String comment(String name) throws SQLException {
		return (String) scalar("SELECT RDB$DESCRIPTION FROM RDB$RELATIONS WHERE RDB$RELATION_NAME = '" + name + "'");
	}

	private long stages() throws SQLException {
		return count("SELECT COUNT(*) FROM RDB$RELATIONS WHERE RDB$RELATION_NAME STARTING WITH 'SQLAPP_M_'");
	}

	private String lineage(String name) throws SQLException {
		String owner = comment(name).replaceAll(".* owner=", "");
		return (String) scalar(
				"SELECT \"FINGERPRINT\" FROM \"SQLAPP_TRANSFORM_STATE\" WHERE \"OWNER_ID\" = '" + owner + "'");
	}

	@Test
	void buildsViewsAndTablesAndKeepsTheTableOnDataRebuilds() throws Exception {
		var table = declared();
		var view = view();
		var executor = begin(table, view);
		assertFalse(executor.supportsTransactions());
		executor.materialize(connection, table, "SELECT 1 AS \"id\", 'first' AS \"value\" FROM RDB$DATABASE");
		executor.materialize(connection, view, "SELECT \"id\", \"value\" FROM \"Order\"");
		executor.endRun(connection);
		Object id = relationId("Order");
		assertTrue(comment("Order").startsWith("sqlapp-firebird-table:1 id="), comment("Order"));
		assertTrue(comment("Summary").startsWith("sqlapp-firebird-view:1 id="), comment("Summary"));
		sql("CREATE INDEX \"IX_VALUE\" ON \"Order\" (\"value\")");
		sql("CREATE VIEW \"Dependent\" AS SELECT \"id\" FROM \"Order\"");

		executor = begin(table, view);
		executor.materialize(connection, table, "SELECT 2 AS \"id\", 'second' AS \"value\" FROM RDB$DATABASE");
		executor.materialize(connection, view, "SELECT \"id\", \"value\" FROM \"Order\"");
		executor.endRun(connection);
		assertEquals(id, relationId("Order"));
		assertEquals("second", scalar("SELECT \"value\" FROM \"Summary\""));
		assertEquals(2, count("SELECT \"id\" FROM \"Dependent\""));
		assertEquals(1, count("SELECT COUNT(*) FROM RDB$INDICES WHERE RDB$INDEX_NAME = 'IX_VALUE'"));
		assertTrue(comment("Summary").startsWith("sqlapp-firebird-view:1 id="), "the view keeps its marker");
		assertEquals(0, stages(), "stage tables are dropped");
	}

	@Test
	void mergesCompositeKeysAndKeepsLineageWithTheRows() throws Exception {
		var fact = incremental();
		var executor = begin(fact);
		executor.materializeIncremental(connection, fact,
				"SELECT 1 AS \"id\", 1 AS \"part\", 'a' AS \"value\" FROM RDB$DATABASE", false, "sha256:lineage1");
		assertEquals("sha256:lineage1", lineage("Fact"));

		executor = begin(fact);
		assertEquals("sha256:lineage1", executor.incrementalState(connection, fact).fingerprint());
		executor.materializeIncremental(connection, fact,
				"SELECT 1 AS \"id\", 1 AS \"part\", 'b' AS \"value\" FROM RDB$DATABASE UNION ALL"
						+ " SELECT 1, 2, 'c' FROM RDB$DATABASE",
				true, "sha256:lineage1");
		assertEquals("b,c",
				scalar("SELECT LIST(\"value\", ',') FROM (SELECT \"value\" FROM \"Fact\" ORDER BY \"part\")"));

		var changed = begin(fact);
		assertThrows(IllegalArgumentException.class, () -> changed.materializeIncremental(connection, fact,
				"SELECT 1 AS \"id\", 1 AS \"part\", 'x' AS \"value\" FROM RDB$DATABASE", true, "sha256:lineage2"));
		executor = begin(fact);
		executor.materializeIncremental(connection, fact,
				"SELECT 9 AS \"id\", 9 AS \"part\", 'z' AS \"value\" FROM RDB$DATABASE", false, "sha256:lineage2");
		assertEquals("sha256:lineage2", lineage("Fact"));
		assertEquals(1, count("SELECT COUNT(*) FROM \"Fact\""));
	}

	@Test
	void refusesUnmanagedOutputsStructureKindAndUnsafeFeaturesWithoutChanges() throws Exception {
		sql("CREATE TABLE \"Order\" (\"id\" INTEGER NOT NULL PRIMARY KEY, \"value\" VARCHAR(10))");
		sql("INSERT INTO \"Order\" VALUES (1, 'kept')");
		var executor = (FirebirdMigrationModelExecutor) MigrationModelExecutorResolver.resolve(connection);
		var unmanaged = assertThrows(IllegalArgumentException.class,
				() -> executor.validateModels(connection, List.of(declared())));
		assertTrue(unmanaged.getMessage().contains("no management marker"), unmanaged.getMessage());
		sql("DROP TABLE \"Order\"");

		var table = declared();
		begin(table).materialize(connection, table, "SELECT 1 AS \"id\", 'kept' AS \"value\" FROM RDB$DATABASE");
		var wider = model("Order", MigrationModel.Materialization.TABLE,
				List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
						new MigrationModelColumn("value", DataType.VARCHAR, 20L, null, false)),
				List.of("id"));
		var structure = begin(wider);
		var changed = assertThrows(IllegalArgumentException.class, () -> structure.materialize(connection, wider,
				"SELECT 2 AS \"id\", 'changed' AS \"value\" FROM RDB$DATABASE"));
		assertTrue(changed.getMessage().contains("does not rebuild structure"), changed.getMessage());
		var asView = model("Order", MigrationModel.Materialization.VIEW, List.of(), List.of());
		assertThrows(IllegalArgumentException.class, () -> begin(asView));
		sql("CREATE TRIGGER \"TR\" FOR \"Order\" AFTER INSERT AS BEGIN END");
		var trigger = assertThrows(IllegalArgumentException.class, () -> begin(table));
		assertTrue(trigger.getMessage().contains("triggers"), trigger.getMessage());
		sql("DROP TRIGGER \"TR\"");
		sql("CREATE TABLE \"Child\" (\"id\" INTEGER NOT NULL PRIMARY KEY, \"order\" INTEGER REFERENCES \"Order\","
				+ " CHECK (\"id\" > 0))");
		var foreign = assertThrows(IllegalArgumentException.class, () -> begin(table));
		assertTrue(foreign.getMessage().contains("incoming foreign keys"), foreign.getMessage());
		assertFalse(foreign.getMessage().contains("triggers"), "CHECK and FK system triggers are not user triggers");
		assertEquals("kept", scalar("SELECT \"value\" FROM \"Order\""));
		assertEquals(0, stages());
	}

	@Test
	void rejectsLossyValuesAndDuplicateKeysBeforeCreatingTheOutput() throws Exception {
		var table = declared();
		var executor = begin(table);
		var lossy = assertThrows(IllegalArgumentException.class, () -> executor.materialize(connection, table,
				"SELECT 1 AS \"id\", 'longer than ten' AS \"value\" FROM RDB$DATABASE"));
		assertTrue(lossy.getMessage().contains("Order"), lossy.getMessage());
		assertThrows(IllegalArgumentException.class, () -> executor.materialize(connection, table,
				"SELECT 1 AS \"id\", 'a' AS \"value\" FROM RDB$DATABASE UNION ALL SELECT 1, 'b' FROM RDB$DATABASE"));
		var rounded = model("Amount", MigrationModel.Materialization.TABLE,
				List.of(new MigrationModelColumn("amount", DataType.DECIMAL, 10L, 2, false)), List.of());
		var decimal = begin(rounded);
		assertThrows(IllegalArgumentException.class, () -> decimal.materialize(connection, rounded,
				"SELECT CAST(1.239 AS DECIMAL(10,3)) AS \"amount\" FROM RDB$DATABASE"));
		assertNull(relationId("Order"), "a refused model creates no output");
		assertNull(relationId("Amount"));
		assertEquals(0, stages());
		executor.materialize(connection, table, "SELECT 1 AS \"id\", 'a  ' AS \"value\" FROM RDB$DATABASE");
		assertEquals(3, count("SELECT CHAR_LENGTH(\"value\") FROM \"Order\""), "trailing blanks are kept");
	}

	@Test
	void viewsThatChangeExistingColumnsAreRefusedBeforeAnyDdl() throws Exception {
		var view = view();
		begin(view).materialize(connection, view, "SELECT 1 AS \"id\" FROM RDB$DATABASE");
		begin(view).materialize(connection, view, "SELECT 1 AS \"id\", 2 AS \"extra\" FROM RDB$DATABASE");
		var changed = begin(view);
		var refused = assertThrows(IllegalArgumentException.class,
				() -> changed.materialize(connection, view, "SELECT 'x' AS \"id\" FROM RDB$DATABASE"));
		assertTrue(refused.getMessage().contains("nothing was changed"), refused.getMessage());
		assertEquals(2, count("SELECT \"extra\" FROM \"Summary\""));
	}

	@Test
	void settingsTheEngineCannotHonourAreRefused() throws Exception {
		var table = declared();
		for (var settings : List.of(new MigrationModelExecutionSettings(Replacement.TRUNCATE, null),
				new MigrationModelExecutionSettings(Replacement.AUTO, Duration.ofSeconds(1)),
				new MigrationModelExecutionSettings(Replacement.AUTO, null, true)))
			assertThrows(IllegalArgumentException.class, () -> begin(connection, settings, table));
		connection.setAutoCommit(false);
		var executor = (FirebirdMigrationModelExecutor) MigrationModelExecutorResolver.resolve(connection);
		assertThrows(IllegalArgumentException.class, () -> executor.validateModels(connection, List.of(table)));
		connection.setAutoCommit(true);
		var schema = new MigrationModel("Order", "MART", "SELECT 1 FROM RDB$DATABASE",
				MigrationModel.Materialization.TABLE, Map.of());
		assertThrows(IllegalArgumentException.class, () -> executor.validateModels(connection, List.of(schema)));
	}

	@Test
	void commandChainBuildsTwiceAndMergesIncrementally(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory)
			throws Exception {
		sql("CREATE TABLE \"RAW\" (\"id\" INTEGER NOT NULL PRIMARY KEY, \"value\" INTEGER)");
		sql("INSERT INTO \"RAW\" VALUES (1, 10)");
		String yaml = """
				models:
				  - name: stage
				    materialized: table
				    query: SELECT "id", "value" FROM "RAW"
				  - name: fact
				    materialized: incremental
				    columns:
				      - {name: id, type: INT}
				      - {name: value, type: INT, notNull: true}
				    primaryKey: [id]
				    query: SELECT "id", "value" FROM /*$ref*/stage
				    dataTests:
				      - expression: "\\"value\\" >= 0"
				  - name: total
				    query: SELECT SUM("value") AS "value" FROM /*$ref*/fact
				""";
		var file = directory.resolve("models.yaml");
		java.nio.file.Files.writeString(file, yaml, java.nio.charset.StandardCharsets.UTF_8);
		for (int iteration = 0; iteration < 2; iteration++) {
			var command = new dev.sqlapp.data.db.command.migration.model.ExecuteMigrationModelsCommand();
			command.setConfigurationFile(file.toFile());
			command.setDataSource(dataSource());
			command.run();
			assertTrue(command.getResult().isSuccess());
			assertFalse(command.getResult().transactional());
			if (iteration == 0) {
				sql("UPDATE \"RAW\" SET \"value\" = 20");
				sql("INSERT INTO \"RAW\" VALUES (2, 30)");
			}
		}
		assertEquals(50, count("SELECT \"value\" FROM \"total\""));
		assertEquals(0, stages());
	}

	/** A DriverManager data source; the command closes the connections it opens. */
	private DataSource dataSource() {
		return new DataSource() {
			@Override
			public Connection getConnection() throws SQLException {
				return raw();
			}

			@Override
			public Connection getConnection(String user, String password) throws SQLException {
				return raw();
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
			public <T> T unwrap(Class<T> type) throws SQLException {
				throw new SQLException("not a wrapper");
			}

			@Override
			public boolean isWrapperFor(Class<?> type) {
				return false;
			}
		};
	}
}
