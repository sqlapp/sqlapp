/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sybase;

import static org.junit.jupiter.api.Assertions.*;

import java.io.PrintWriter;
import java.math.BigDecimal;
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
import dev.sqlapp.data.db.dialect.sybase.model.SybaseMigrationModelExecutor;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelColumn;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings.Replacement;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;

/**
 * SAP ASE 16.0 SP03 Transform in a disposable container. The tests use their
 * own database, and every user table and view in it is dropped after each test.
 * Connections use auto-commit, as the Runner does for ASE.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SybaseTransformIntegrationTest {
	private static final String DATABASE = "sqlapp_transform";
	private GenericContainer<?> container;
	private final List<Connection> connections = new ArrayList<>();
	private Connection connection;

	@BeforeAll
	void start() throws SQLException {
		container = ReusableTestcontainers
				.configure(new GenericContainer<>(DockerImageName.parse("blieusong/ase-server:latest"))
						.withCreateContainerCmdModifier(command -> command.withHostName("ase-server")
								.withEntrypoint("/home/sybase/bin/entrypoint.sh").withWorkingDir("/home/sybase"))
						.withExposedPorts(5000)
						.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(4))));
		ReusableTestcontainers.start(container);
		try (var setup = raw("master"); var statement = setup.createStatement()) {
			statement.execute("IF DB_ID('" + DATABASE + "') IS NULL CREATE DATABASE " + DATABASE);
			// The default database is small: a full log suspends the session instead
			// of failing it, so the log is truncated at every checkpoint.
			statement.execute("sp_dboption " + DATABASE + ", 'trunc log on chkpt', true");
			statement.execute("DUMP TRANSACTION " + DATABASE + " WITH NO_LOG");
			System.out.println("Transform test server: " + scalar(setup, "SELECT @@version"));
		}
		dropAll();
	}

	@AfterAll
	void stop() {
		if (container != null)
			ReusableTestcontainers.stop(container);
	}

	private Connection raw(String database) throws SQLException {
		SQLException last = null;
		for (int attempt = 0; attempt < 60; attempt++)
			try {
				return DriverManager.getConnection("jdbc:jtds:sybase://" + container.getHost() + ":"
						+ container.getMappedPort(5000) + "/" + database, "sa", "sybase");
			} catch (SQLException e) {
				// The server accepts logins a little after the port opens.
				last = e;
				try {
					Thread.sleep(2000);
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw e;
				}
			}
		throw last;
	}

	private Connection raw() throws SQLException {
		return raw(DATABASE);
	}

	@BeforeEach
	void connect() throws SQLException {
		connection = raw();
		connections.add(connection);
	}

	@AfterEach
	void close() throws Exception {
		for (var opened : connections)
			opened.close();
		connections.clear();
		dropAll();
	}

	private void dropAll() throws SQLException {
		try (var cleanup = raw(); var statement = cleanup.createStatement()) {
			// Drop views and referencing tables before the relations they use.
			for (int round = 0; round < 10; round++) {
				List<String[]> objects = new ArrayList<>();
				try (var rows = statement.executeQuery("SELECT name, type FROM sysobjects WHERE type IN ('U', 'V')"
						+ " AND uid = user_id() ORDER BY type DESC")) {
					while (rows.next())
						objects.add(new String[] { rows.getString(1), rows.getString(2).strip() });
				}
				if (objects.isEmpty())
					return;
				for (var object : objects)
					try {
						statement.execute(("V".equals(object[1]) ? "DROP VIEW [" : "DROP TABLE [") + object[0] + "]");
					} catch (SQLException dependent) {
						// dropped in a later round
					}
			}
			fail("Could not drop the relations of the test");
		}
	}

	private static Object scalar(Connection on, String sql) throws SQLException {
		try (var statement = on.createStatement(); var rows = statement.executeQuery(sql)) {
			return rows.next() ? rows.getObject(1) : null;
		}
	}

	private Object scalar(String sql) throws SQLException {
		return scalar(connection, sql);
	}

	private long count(String sql) throws SQLException {
		return ((Number) scalar(sql)).longValue();
	}

	private void sql(String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	private Object objectId(String name) throws SQLException {
		return scalar("SELECT id FROM sysobjects WHERE uid = user_id() AND name = '" + name + "'");
	}

	private String lineage(String name) throws SQLException {
		return (String) scalar("SELECT [FINGERPRINT] FROM [" + SybaseMigrationModelExecutor.STATE
				+ "] WHERE [OBJECT_NAME] = '" + name + "'");
	}

	/**
	 * Stage tables of this session; other sessions' temporary tables do not count.
	 */
	private long stages() throws SQLException {
		return count("SELECT COUNT(*) FROM tempdb..sysobjects WHERE name LIKE '#sqlapp[_]m[_]%'");
	}

	private MigrationModel model(String name, MigrationModel.Materialization kind, List<MigrationModelColumn> columns,
			List<String> keys) {
		return new MigrationModel(name, null, "SELECT 1 AS x", kind, Map.of(), columns, keys);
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

	private SybaseMigrationModelExecutor begin(Connection on, MigrationModelExecutionSettings settings,
			MigrationModel... models) throws SQLException {
		var executor = (SybaseMigrationModelExecutor) MigrationModelExecutorResolver.resolve(on);
		executor.validateModels(on, List.of(models));
		executor.beginRun(on, List.of(models), settings);
		return executor;
	}

	private SybaseMigrationModelExecutor begin(MigrationModel... models) throws SQLException {
		return begin(connection, MigrationModelExecutionSettings.DEFAULT, models);
	}

	@Test
	void buildsViewsAndTablesAndKeepsTheTableOnDataRebuilds() throws Exception {
		var table = declared();
		var view = view();
		var executor = begin(table, view);
		assertFalse(executor.supportsTransactions());
		executor.materialize(connection, table, "SELECT 1 AS [id], 'first' AS [value]");
		executor.materialize(connection, view, "SELECT [id], [value] FROM [Order]");
		executor.endRun(connection);
		Object id = objectId("Order"), viewId = objectId("Summary");
		assertEquals(2, count("SELECT COUNT(*) FROM [" + SybaseMigrationModelExecutor.STATE + "]"));
		assertNull(lineage("Order"), "a TABLE model records no lineage");
		sql("CREATE INDEX [IX_VALUE] ON [Order] ([value])");
		sql("CREATE VIEW [Dependent] AS SELECT [id] FROM [Order]");

		executor = begin(table, view);
		executor.materialize(connection, table, "SELECT 2 AS [id], 'second' AS [value]");
		executor.materialize(connection, view, "SELECT [id], [value] FROM [Order]");
		executor.endRun(connection);
		assertEquals(id, objectId("Order"));
		assertEquals(viewId, objectId("Summary"), "a replaced view keeps its object id and ownership");
		assertEquals("second", scalar("SELECT [value] FROM [Summary]"));
		assertEquals(2, count("SELECT [id] FROM [Dependent]"));
		assertEquals(1, count("SELECT COUNT(*) FROM sysindexes WHERE name = 'IX_VALUE'"));
		assertEquals(0, stages(), "stage tables are dropped");
		// The view can be built again in a later run.
		begin(view).materialize(connection, view, "SELECT [id], [value] FROM [Order]");
	}

	@Test
	void mergesCompositeKeysAndKeepsLineageWithTheRows() throws Exception {
		var fact = incremental();
		var executor = begin(fact);
		executor.materializeIncremental(connection, fact, "SELECT 1 AS [id], 1 AS [part], 'a' AS [value]", false,
				"sha256:lineage1");
		assertEquals("sha256:lineage1", lineage("Fact"));

		executor = begin(fact);
		assertEquals("sha256:lineage1", executor.incrementalState(connection, fact).fingerprint());
		executor.materializeIncremental(connection, fact,
				"SELECT 1 AS [id], 1 AS [part], 'b' AS [value] UNION ALL SELECT 1, 2, 'c'", true, "sha256:lineage1");
		assertEquals("b", scalar("SELECT [value] FROM [Fact] WHERE [part] = 1"));
		assertEquals("c", scalar("SELECT [value] FROM [Fact] WHERE [part] = 2"));

		var changed = begin(fact);
		assertThrows(IllegalArgumentException.class, () -> changed.materializeIncremental(connection, fact,
				"SELECT 1 AS [id], 1 AS [part], 'x' AS [value]", true, "sha256:lineage2"));
		executor = begin(fact);
		executor.materializeIncremental(connection, fact, "SELECT 9 AS [id], 9 AS [part], 'z' AS [value]", false,
				"sha256:lineage2");
		assertEquals("sha256:lineage2", lineage("Fact"));
		assertEquals(1, count("SELECT COUNT(*) FROM [Fact]"));
	}

	@Test
	void refusesUnmanagedOutputsStructureKindAndUnsafeFeaturesWithoutChanges() throws Exception {
		sql("CREATE TABLE [Order] ([id] INT NOT NULL PRIMARY KEY, [value] VARCHAR(10) NULL)");
		sql("INSERT INTO [Order] VALUES (1, 'kept')");
		var executor = (SybaseMigrationModelExecutor) MigrationModelExecutorResolver.resolve(connection);
		var unmanaged = assertThrows(IllegalArgumentException.class,
				() -> executor.validateModels(connection, List.of(declared())));
		assertTrue(unmanaged.getMessage().contains("no ownership record"), unmanaged.getMessage());
		sql("DROP TABLE [Order]");

		var table = declared();
		begin(table).materialize(connection, table, "SELECT 1 AS [id], 'kept' AS [value]");
		var wider = model("Order", MigrationModel.Materialization.TABLE,
				List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
						new MigrationModelColumn("value", DataType.VARCHAR, 20L, null, false)),
				List.of("id"));
		var structure = begin(wider);
		var changed = assertThrows(IllegalArgumentException.class,
				() -> structure.materialize(connection, wider, "SELECT 2 AS [id], 'changed' AS [value]"));
		assertTrue(changed.getMessage().contains("does not rebuild structure"), changed.getMessage());
		var asView = model("Order", MigrationModel.Materialization.VIEW, List.of(), List.of());
		assertThrows(IllegalArgumentException.class, () -> begin(asView));
		sql("CREATE TRIGGER [TR] ON [Order] FOR INSERT AS BEGIN SELECT 1 WHERE 1=0 END");
		var trigger = assertThrows(IllegalArgumentException.class, () -> begin(table));
		assertTrue(trigger.getMessage().contains("triggers"), trigger.getMessage());
		sql("DROP TRIGGER [TR]");
		sql("CREATE TABLE [Child] ([id] INT NOT NULL PRIMARY KEY, [order] INT NULL REFERENCES [Order] ([id]))");
		var foreign = assertThrows(IllegalArgumentException.class, () -> begin(table));
		assertTrue(foreign.getMessage().contains("incoming foreign keys"), foreign.getMessage());
		assertEquals("kept", scalar("SELECT [value] FROM [Order]"));
		sql("DROP TABLE [Child]");

		// A table dropped and created again outside sqlapp is a new object.
		sql("DROP TABLE [Order]");
		sql("CREATE TABLE [Order] ([id] INT NOT NULL PRIMARY KEY, [value] VARCHAR(10) NULL)");
		var recreated = assertThrows(IllegalArgumentException.class, () -> begin(table));
		assertTrue(recreated.getMessage().contains("no ownership record"), recreated.getMessage());
		assertEquals(0, stages());
	}

	@Test
	void rejectsLossyValuesAndDuplicateKeysBeforeCreatingTheOutput() throws Exception {
		var table = declared();
		var executor = begin(table);
		for (String query : List.of("SELECT 1 AS [id], 'longer than ten' AS [value]",
				"SELECT 1 AS [id], 'a' AS [value] UNION ALL SELECT 1, 'b'", "SELECT 1 AS [id], 'a  ' AS [value]",
				"SELECT NULL AS [id], 'a' AS [value]")) {
			var failure = assertThrows(IllegalArgumentException.class,
					() -> executor.materialize(connection, table, query), query);
			assertTrue(failure.getMessage().contains("Order"), failure.getMessage());
		}
		var ordered = assertThrows(IllegalArgumentException.class,
				() -> executor.materialize(connection, table, "SELECT 1 AS [id], 'a' AS [value] ORDER BY 1"));
		assertTrue(ordered.getMessage().contains("ORDER BY"), ordered.getMessage());
		var rounded = model("Amount", MigrationModel.Materialization.TABLE,
				List.of(new MigrationModelColumn("amount", DataType.DECIMAL, 10L, 2, false)), List.of());
		var decimal = begin(rounded);
		assertThrows(IllegalArgumentException.class,
				() -> decimal.materialize(connection, rounded, "SELECT CAST(1.239 AS DECIMAL(10,3)) AS [amount]"));
		var inferred = model("Flags", MigrationModel.Materialization.TABLE, List.of(), List.of());
		var bits = begin(inferred);
		bits.materialize(connection, inferred, "SELECT CAST(1 AS BIT) AS [flag], 'x' AS [name]");
		assertEquals(Boolean.TRUE, scalar("SELECT [flag] FROM [Flags]"));
		assertNull(objectId("Order"), "a refused model creates no output");
		assertNull(objectId("Amount"));
		assertEquals(0, stages());
		executor.materialize(connection, table, "SELECT 1 AS [id], 'a' AS [value]");
		assertEquals("a", scalar("SELECT [value] FROM [Order]"));
	}

	@Test
	void keepsExactTypesForDeclaredAndInferredColumnsOnASecondRun() throws Exception {
		String query = """
				SELECT CAST(1 AS INT) AS [id],
				  CAST('2024-02-29' AS DATE) AS [d],
				  CAST('12:34:56.123' AS TIME) AS [t],
				  CAST('12:34:56.123456' AS BIGTIME) AS [bt],
				  CAST('2024-02-29 12:34:56.123456' AS BIGDATETIME) AS [bdt],
				  CAST('2024-02-29 12:34:56.123' AS DATETIME) AS [dt],
				  CAST(12.345 AS NUMERIC(12,3)) AS [n],
				  CAST(12.34 AS MONEY) AS [m],
				  CAST(4000000000 AS UNSIGNED INT) AS [u],
				  CAST(255 AS TINYINT) AS [ti],
				  CAST(1.5 AS DOUBLE PRECISION) AS [f],
				  CAST('text' AS UNIVARCHAR(10)) AS [uv],
				  CAST('x' AS CHAR(3)) AS [c],
				  CAST(0x0102 AS VARBINARY(4)) AS [vb]""";
		var inferred = model("Types", MigrationModel.Materialization.TABLE, List.of(), List.of());
		var declared = model("Declared", MigrationModel.Materialization.TABLE,
				List.of(new MigrationModelColumn("id", DataType.BIGINT, null, null, true),
						new MigrationModelColumn("bdt", DataType.TIMESTAMP, null, null, false),
						new MigrationModelColumn("bt", DataType.TIME, 6L, null, false),
						new MigrationModelColumn("d", DataType.DATE, null, null, false),
						new MigrationModelColumn("uv", DataType.NVARCHAR, 20L, null, false)),
				List.of("id"));
		for (int run = 0; run < 2; run++) {
			var executor = begin(inferred, declared);
			executor.materialize(connection, inferred, query);
			executor.materialize(connection, declared, "SELECT [id], [bdt], [bt], [d], [uv] FROM [Types]");
		}
		assertEquals("2024-02-29 12:34:56.123456", scalar("SELECT CONVERT(VARCHAR(30), [bdt], 140) FROM [Types]"));
		assertEquals("2024-02-29 12:34:56.123456", scalar("SELECT CONVERT(VARCHAR(30), [bdt], 140) FROM [Declared]"));
		assertTrue(((String) scalar("SELECT CONVERT(VARCHAR(30), CAST([bt] AS BIGDATETIME), 140) FROM [Declared]"))
				.endsWith(" 12:34:56.123456"));
		assertEquals(new BigDecimal("12.345"), scalar("SELECT [n] FROM [Types]"));
		assertEquals(4000000000L, ((Number) scalar("SELECT [u] FROM [Types]")).longValue());
		assertEquals(255, ((Number) scalar("SELECT [ti] FROM [Types]")).intValue());
		assertEquals("text", scalar("SELECT [uv] FROM [Declared]"));
		for (var expected : Map.of("d", "date", "t", "time", "bt", "bigtime", "bdt", "bigdatetime", "uv", "univarchar",
				"ti", "tinyint", "u", "uint").entrySet())
			assertEquals(expected.getValue(),
					scalar("SELECT t.name FROM syscolumns c JOIN systypes t ON"
							+ " t.usertype = c.usertype WHERE c.id = object_id('Types') AND c.name = '"
							+ expected.getKey() + "'"),
					expected.getKey());
		assertEquals(0, stages());
	}

	@Test
	void viewsThatChangeExistingColumnsAreRefusedBeforeAnyDdl() throws Exception {
		var view = view();
		begin(view).materialize(connection, view, "SELECT 1 AS [id]");
		begin(view).materialize(connection, view, "SELECT 1 AS [id], 2 AS [extra]");
		var changed = begin(view);
		var refused = assertThrows(IllegalArgumentException.class,
				() -> changed.materialize(connection, view, "SELECT 'x' AS [id]"));
		assertTrue(refused.getMessage().contains("nothing was changed"), refused.getMessage());
		assertEquals(2, count("SELECT [extra] FROM [Summary]"));
	}

	@Test
	void parametersBindIntoTheStage() throws Exception {
		var model = new MigrationModel("Param", null, "SELECT /*value*/1 AS [id], /*name*/'a' AS [name]",
				MigrationModel.Materialization.TABLE, Map.of("value", 7, "name", "seven"), List.of(), List.of());
		begin(model).materialize(connection, model, model.sql());
		assertEquals(7, count("SELECT [id] FROM [Param]"));
		assertEquals("seven", scalar("SELECT [name] FROM [Param]"));
	}

	@Test
	void settingsTheEngineCannotHonourAreRefusedAndLockWaitIsRestored() throws Exception {
		var table = declared();
		for (var settings : List.of(new MigrationModelExecutionSettings(Replacement.TRUNCATE, null),
				new MigrationModelExecutionSettings(Replacement.AUTO, Duration.ofMillis(1500)),
				new MigrationModelExecutionSettings(Replacement.AUTO, null, true)))
			assertThrows(IllegalArgumentException.class, () -> begin(connection, settings, table));
		var executor = begin(connection, new MigrationModelExecutionSettings(Replacement.DELETE, Duration.ofSeconds(2)),
				table);
		assertEquals(2, count("SELECT @@lock_timeout"));
		executor.materialize(connection, table, "SELECT 1 AS [id], 'a' AS [value]");
		executor.endRun(connection);
		assertEquals(-1, count("SELECT @@lock_timeout"));
		connection.setAutoCommit(false);
		var manual = (SybaseMigrationModelExecutor) MigrationModelExecutorResolver.resolve(connection);
		assertThrows(IllegalArgumentException.class, () -> manual.validateModels(connection, List.of(table)));
		connection.setAutoCommit(true);
		var schema = new MigrationModel("Order", "dbo", "SELECT 1 AS x", MigrationModel.Materialization.TABLE,
				Map.of());
		assertThrows(IllegalArgumentException.class, () -> manual.validateModels(connection, List.of(schema)));
		var reserved = model(SybaseMigrationModelExecutor.STATE, MigrationModel.Materialization.TABLE, List.of(),
				List.of());
		assertThrows(IllegalArgumentException.class, () -> manual.validateModels(connection, List.of(reserved)));
	}

	@Test
	void commandChainBuildsTwiceAndMergesIncrementally(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory)
			throws Exception {
		sql("CREATE TABLE [RAW] ([id] INT NOT NULL PRIMARY KEY, [value] INT NULL)");
		sql("INSERT INTO [RAW] VALUES (1, 10)");
		String yaml = """
				models:
				  - name: stage
				    materialized: table
				    query: SELECT [id], [value] FROM [RAW]
				  - name: fact
				    materialized: incremental
				    columns:
				      - {name: id, type: INT}
				      - {name: value, type: INT, notNull: true}
				    primaryKey: [id]
				    query: SELECT [id], [value] FROM /*$ref*/stage
				    dataTests:
				      - expression: "[value] >= 0"
				  - name: total
				    query: SELECT SUM([value]) AS [value] FROM /*$ref*/fact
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
				sql("UPDATE [RAW] SET [value] = 20");
				sql("INSERT INTO [RAW] VALUES (2, 30)");
			}
		}
		assertEquals(50, count("SELECT [value] FROM [total]"));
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
