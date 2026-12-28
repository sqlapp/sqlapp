/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.informix;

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
import dev.sqlapp.data.db.dialect.informix.model.InformixMigrationModelExecutor;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelColumn;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings.Replacement;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;

/**
 * Informix Transform against a disposable container per version. Each test uses
 * its own logged database, dropped afterwards. Runs use a connection without
 * auto-commit and commit, as the Runner does.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class InformixTransformIntegrationSupport {
	private static final String INFORMIX_ENVIRONMENT = "for candidate in /opt/ibm/informix /opt/ibm/informix/v*; do "
			+ "if [ -x \"$candidate/bin/dbaccess\" ]; then export INFORMIXDIR=\"$candidate\"; break; fi; done; "
			+ "test -n \"$INFORMIXDIR\" || exit 1; "
			+ "export INFORMIXSERVER=informix LD_LIBRARY_PATH=\"$INFORMIXDIR/lib:$INFORMIXDIR/lib/esql\"; ";
	private static final String OPTIONS = ":INFORMIXSERVER=informix;DELIMIDENT=Y";
	private GenericContainer<?> container;
	private final List<Connection> connections = new ArrayList<>();
	private String database;
	private Connection connection;

	/** The developer database image. */
	protected abstract String image();

	@BeforeAll
	void start() throws SQLException {
		container = new GenericContainer<>(DockerImageName.parse(image())).withEnv("LICENSE", "accept")
				.withEnv("STORAGE", "local").withEnv("SIZE", "small").withExposedPorts(9088)
				.waitingFor(Wait
						.forSuccessfulCommand("sh -c '" + INFORMIX_ENVIRONMENT
								+ "\"$INFORMIXDIR/bin/dbaccess\" sysmaster - </dev/null'")
						.withStartupTimeout(Duration.ofMinutes(5)));
		container.start();
		try (var setup = raw("sysmaster")) {
			System.out.println("Transform test server: " + setup.getMetaData().getDatabaseProductVersion());
		}
	}

	@AfterAll
	void stop() {
		if (container != null)
			container.stop();
	}

	private String url(String name, String options) {
		return "jdbc:informix-sqli://" + container.getHost() + ":" + container.getMappedPort(9088) + "/" + name
				+ options;
	}

	private Connection raw(String name) throws SQLException {
		return raw(name, OPTIONS);
	}

	private Connection raw(String name, String options) throws SQLException {
		SQLException last = null;
		for (int attempt = 0; attempt < 30; attempt++)
			try {
				return DriverManager.getConnection(url(name, options), "informix", "in4mix");
			} catch (SQLException e) {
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

	/** A connection as the Runner uses it: no auto-commit. */
	private Connection open() throws SQLException {
		var opened = raw(database);
		opened.setAutoCommit(false);
		connections.add(opened);
		return opened;
	}

	@BeforeEach
	void createDatabase() throws SQLException {
		database = "sqlapp_tf_" + Long.toUnsignedString(System.nanoTime(), 36);
		try (var setup = raw("sysmaster"); var statement = setup.createStatement()) {
			statement.execute("CREATE DATABASE " + database + " WITH LOG");
		}
		connection = open();
	}

	@AfterEach
	void dropDatabase() throws SQLException {
		for (var opened : connections)
			try {
				if (!opened.isClosed() && !opened.getAutoCommit())
					opened.rollback();
			} catch (SQLException ignored) {
				// the test may leave the connection unusable
			} finally {
				opened.close();
			}
		connections.clear();
		try (var cleanup = raw("sysmaster"); var statement = cleanup.createStatement()) {
			statement.execute("DROP DATABASE " + database);
		}
	}

	private MigrationModel model(String name, MigrationModel.Materialization kind, List<MigrationModelColumn> columns,
			List<String> keys) {
		return new MigrationModel(name, null, "SELECT 1 FROM systables", kind, Map.of(), columns, keys);
	}

	private MigrationModel declared() {
		return model("Order", MigrationModel.Materialization.TABLE,
				List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
						new MigrationModelColumn("value", DataType.VARCHAR, 10L, null, false)),
				List.of("id"));
	}

	private MigrationModel incremental() {
		return model("Fact", MigrationModel.Materialization.INCREMENTAL,
				List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
						new MigrationModelColumn("part", DataType.INT, null, null, true),
						new MigrationModelColumn("value", DataType.VARCHAR, 10L, null, false)),
				List.of("id", "part"));
	}

	private MigrationModel view() {
		return model("Summary", MigrationModel.Materialization.VIEW, List.of(), List.of());
	}

	private InformixMigrationModelExecutor begin(Connection on, MigrationModelExecutionSettings settings,
			MigrationModel... models) throws SQLException {
		var executor = (InformixMigrationModelExecutor) MigrationModelExecutorResolver.resolve(on);
		executor.validateModels(on, List.of(models));
		executor.beginRun(on, List.of(models), settings);
		return executor;
	}

	private InformixMigrationModelExecutor begin(MigrationModel... models) throws SQLException {
		return begin(connection, MigrationModelExecutionSettings.DEFAULT, models);
	}

	private void commit(InformixMigrationModelExecutor executor) throws SQLException {
		connection.commit();
		executor.endRun(connection);
	}

	private void rollback(InformixMigrationModelExecutor executor) throws SQLException {
		connection.rollback();
		executor.endRun(connection);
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
		connection.commit();
	}

	private Object tabId(String name) throws SQLException {
		return scalar("SELECT tabid FROM systables WHERE tabname = '" + name + "'");
	}

	private String lineage(String name) throws SQLException {
		return (String) scalar(
				"SELECT \"FINGERPRINT\" FROM \"SQLAPP_TRANSFORM_STATE\" WHERE \"RELATION\" = '" + name + "'");
	}

	private long lockMode() throws SQLException {
		return count("SELECT sqs_lockmode FROM sysmaster:syssqlstat WHERE sqs_sessionid = DBINFO('sessionid')");
	}

	@Test
	void buildsViewsAndTablesAndKeepsTheTableOnDataRebuilds() throws Exception {
		var table = declared();
		var view = view();
		var executor = begin(table, view);
		assertTrue(executor.supportsTransactions());
		assertEquals(3, lockMode());
		executor.materialize(connection, table,
				"SELECT 1 AS \"id\", 'first' AS \"value\" FROM systables WHERE tabid = 1");
		executor.materialize(connection, view, "SELECT \"id\", \"value\" FROM \"Order\"");
		commit(executor);
		assertEquals(0, lockMode(), "the previous lock mode is restored");
		Object id = tabId("Order");
		sql("CREATE INDEX \"ix_value\" ON \"Order\" (\"value\")");
		sql("CREATE VIEW \"Dependent\" AS SELECT \"id\" FROM \"Order\"");
		sql("GRANT SELECT ON \"Summary\" TO someone WITH GRANT OPTION");
		sql("GRANT SELECT ON \"Summary\" TO PUBLIC");

		executor = begin(table, view);
		executor.materialize(connection, table,
				"SELECT 2 AS \"id\", 'second' AS \"value\" FROM systables WHERE tabid = 1");
		executor.materialize(connection, view, "SELECT \"id\", \"value\", 1 AS \"extra\" FROM \"Order\"");
		commit(executor);
		assertEquals(id, tabId("Order"));
		assertEquals("second", scalar("SELECT \"value\" FROM \"Summary\""));
		assertEquals(2, count("SELECT \"id\" FROM \"Dependent\""));
		assertEquals(1, count("SELECT COUNT(*) FROM sysindexes WHERE idxname = 'ix_value'"));
		assertEquals(2,
				count("SELECT COUNT(*) FROM systabauth a JOIN systables t ON t.tabid = a.tabid"
						+ " WHERE t.tabname = 'Summary' AND TRIM(a.grantor) <> ''"),
				"view privileges are granted again");
		assertEquals("S--------", ((String) scalar("SELECT tabauth FROM systabauth a JOIN systables t ON"
				+ " t.tabid = a.tabid WHERE t.tabname = 'Summary' AND TRIM(a.grantee) = 'someone'")).strip());
	}

	@Test
	void aFailedRunRollsBackEveryOutputAndOwnershipRow() throws Exception {
		var table = declared();
		var other = model("Other", MigrationModel.Materialization.TABLE, List.of(), List.of());
		var executor = begin(table, other);
		executor.materialize(connection, table, "SELECT 1 AS \"id\", 'a' AS \"value\" FROM systables WHERE tabid = 1");
		assertThrows(SQLException.class, () -> executor.materialize(connection, other, "SELECT * FROM \"Missing\""));
		rollback(executor);
		assertNull(tabId("Order"));
		assertNull(tabId("SQLAPP_TRANSFORM_STATE"), "the state table is created in the rolled-back run");
		assertEquals(0, count("SELECT COUNT(*) FROM systables WHERE tabname LIKE 'sqlapp_m_%'"));
	}

	@Test
	void mergesCompositeKeysAndKeepsLineageWithTheRows() throws Exception {
		var fact = incremental();
		var executor = begin(fact);
		executor.materializeIncremental(connection, fact,
				"SELECT 1 AS \"id\", 1 AS \"part\", 'a' AS \"value\" FROM systables WHERE tabid = 1", false,
				"sha256:lineage1");
		commit(executor);
		assertEquals("sha256:lineage1", lineage("Fact"));

		executor = begin(fact);
		assertEquals("sha256:lineage1", executor.incrementalState(connection, fact).fingerprint());
		executor.materializeIncremental(connection, fact,
				"SELECT 1 AS \"id\", 1 AS \"part\", 'b' AS \"value\" FROM systables WHERE tabid = 1 UNION ALL"
						+ " SELECT 1, 2, 'c' FROM systables WHERE tabid = 1",
				true, "sha256:lineage1");
		commit(executor);
		assertEquals(2, count("SELECT COUNT(*) FROM \"Fact\""));
		assertEquals("b", scalar("SELECT \"value\" FROM \"Fact\" WHERE \"part\" = 1"));

		var changed = begin(fact);
		assertThrows(IllegalArgumentException.class,
				() -> changed.materializeIncremental(connection, fact,
						"SELECT 1 AS \"id\", 1 AS \"part\", 'x' AS \"value\" FROM systables WHERE tabid = 1", true,
						"sha256:lineage2"));
		rollback(changed);
		executor = begin(fact);
		executor.materializeIncremental(connection, fact,
				"SELECT 9 AS \"id\", 9 AS \"part\", 'z' AS \"value\" FROM systables WHERE tabid = 1", false,
				"sha256:lineage2");
		commit(executor);
		assertEquals("sha256:lineage2", lineage("Fact"));
		assertEquals(1, count("SELECT COUNT(*) FROM \"Fact\""));
	}

	@Test
	void refusesUnmanagedOutputsStructureKindAndUnsafeFeaturesWithoutChanges() throws Exception {
		sql("CREATE TABLE \"Order\" (\"id\" INTEGER NOT NULL PRIMARY KEY, \"value\" VARCHAR(10))");
		var executor = (InformixMigrationModelExecutor) MigrationModelExecutorResolver.resolve(connection);
		var unmanaged = assertThrows(IllegalArgumentException.class,
				() -> executor.validateModels(connection, List.of(declared())));
		assertTrue(unmanaged.getMessage().contains("no ownership row"), unmanaged.getMessage());
		sql("DROP TABLE \"Order\"");

		var table = declared();
		var first = begin(table);
		first.materialize(connection, table, "SELECT 1 AS \"id\", 'kept' AS \"value\" FROM systables WHERE tabid = 1");
		commit(first);
		var wider = model("Order", MigrationModel.Materialization.TABLE,
				List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
						new MigrationModelColumn("value", DataType.VARCHAR, 20L, null, false)),
				List.of("id"));
		var structure = begin(wider);
		var changed = assertThrows(IllegalArgumentException.class, () -> structure.materialize(connection, wider,
				"SELECT 2 AS \"id\", 'changed' AS \"value\" FROM systables WHERE tabid = 1"));
		assertTrue(changed.getMessage().contains("does not rebuild structure"), changed.getMessage());
		rollback(structure);
		var asView = model("Order", MigrationModel.Materialization.VIEW, List.of(), List.of());
		assertThrows(IllegalArgumentException.class, () -> begin(asView));
		connection.rollback();
		sql("CREATE TABLE \"Log\" (\"id\" INTEGER)");
		sql("CREATE TRIGGER \"tr\" INSERT ON \"Order\" FOR EACH ROW (INSERT INTO \"Log\" VALUES (1))");
		var trigger = assertThrows(IllegalArgumentException.class, () -> begin(table));
		assertTrue(trigger.getMessage().contains("triggers"), trigger.getMessage());
		connection.rollback();
		sql("DROP TRIGGER \"tr\"");
		sql("CREATE TABLE \"Child\" (\"id\" INTEGER NOT NULL PRIMARY KEY, \"order\" INTEGER REFERENCES \"Order\","
				+ " CHECK (\"id\" > 0))");
		var foreign = assertThrows(IllegalArgumentException.class, () -> begin(table));
		assertTrue(foreign.getMessage().contains("incoming foreign keys"), foreign.getMessage());
		assertFalse(foreign.getMessage().contains("triggers"), foreign.getMessage());
		connection.rollback();
		assertEquals("kept", scalar("SELECT \"value\" FROM \"Order\""));

		var view = view();
		var built = begin(view);
		built.materialize(connection, view, "SELECT 1 AS \"id\" FROM systables WHERE tabid = 1");
		commit(built);
		sql("CREATE VIEW \"OnTop\" AS SELECT \"id\" FROM \"Summary\"");
		var dependent = assertThrows(IllegalArgumentException.class, () -> begin(view));
		assertTrue(dependent.getMessage().contains("dependent views"), dependent.getMessage());
		connection.rollback();
	}

	@Test
	void rejectsLossyValuesAndDuplicateKeysBeforeCreatingTheOutput() throws Exception {
		var table = declared();
		var executor = begin(table);
		assertThrows(IllegalArgumentException.class, () -> executor.materialize(connection, table,
				"SELECT 1 AS \"id\", 'longer than ten' AS \"value\" FROM systables WHERE tabid = 1"));
		assertThrows(IllegalArgumentException.class,
				() -> executor.materialize(connection, table,
						"SELECT 1 AS \"id\", 'a' AS \"value\" FROM systables WHERE tabid = 1 UNION ALL"
								+ " SELECT 1, 'b' FROM systables WHERE tabid = 1"));
		var rounded = model("Amount", MigrationModel.Materialization.TABLE,
				List.of(new MigrationModelColumn("amount", DataType.DECIMAL, 10L, 2, false)), List.of());
		rollback(executor);
		var decimal = begin(rounded);
		assertThrows(IllegalArgumentException.class, () -> decimal.materialize(connection, rounded,
				"SELECT CAST(1.239 AS DECIMAL(10,3)) AS \"amount\" FROM systables WHERE tabid = 1"));
		rollback(decimal);
		assertNull(tabId("Order"), "a refused model creates no output");
		var blanks = begin(table);
		blanks.materialize(connection, table, "SELECT 1 AS \"id\", 'a  ' AS \"value\" FROM systables WHERE tabid = 1");
		commit(blanks);
		assertEquals(3, count("SELECT CHAR_LENGTH(\"value\") FROM \"Order\""), "trailing blanks are kept");
	}

	@Test
	void viewsThatChangeExistingColumnsAreRolledBack() throws Exception {
		var view = view();
		var first = begin(view);
		first.materialize(connection, view, "SELECT 1 AS \"id\" FROM systables WHERE tabid = 1");
		commit(first);
		var changed = begin(view);
		var refused = assertThrows(IllegalArgumentException.class,
				() -> changed.materialize(connection, view, "SELECT 'x' AS \"id\" FROM systables WHERE tabid = 1"));
		assertTrue(refused.getMessage().contains("rolled back"), refused.getMessage());
		rollback(changed);
		assertEquals(1, count("SELECT \"id\" FROM \"Summary\""));
	}

	@Test
	void settingsAndConnectionsTheExecutorCannotHonourAreRefused() throws Exception {
		var table = declared();
		for (var settings : List.of(new MigrationModelExecutionSettings(Replacement.TRUNCATE, null),
				new MigrationModelExecutionSettings(Replacement.AUTO, Duration.ofMillis(1500)),
				new MigrationModelExecutionSettings(Replacement.AUTO, null, true)))
			assertThrows(IllegalArgumentException.class, () -> begin(connection, settings, table));
		connection.setAutoCommit(true);
		assertThrows(IllegalArgumentException.class,
				() -> begin(connection, MigrationModelExecutionSettings.DEFAULT, table));
		try (var plain = raw(database, ":INFORMIXSERVER=informix")) {
			var executor = (InformixMigrationModelExecutor) MigrationModelExecutorResolver.resolve(plain);
			var quoting = assertThrows(IllegalArgumentException.class,
					() -> executor.validateModels(plain, List.of(table)));
			assertTrue(quoting.getMessage().contains("DELIMIDENT"), quoting.getMessage());
		}
		String unlogged = database + "_nolog";
		try (var setup = raw("sysmaster"); var statement = setup.createStatement()) {
			statement.execute("CREATE DATABASE " + unlogged);
		}
		try (var nolog = raw(unlogged)) {
			var executor = (InformixMigrationModelExecutor) MigrationModelExecutorResolver.resolve(nolog);
			var logging = assertThrows(IllegalArgumentException.class,
					() -> executor.validateModels(nolog, List.of(table)));
			assertTrue(logging.getMessage().contains("logged database"), logging.getMessage());
		} finally {
			try (var cleanup = raw("sysmaster"); var statement = cleanup.createStatement()) {
				statement.execute("DROP DATABASE " + unlogged);
			}
		}
	}

	@Test
	void concurrentRunsOnTheSameOutputExcludeEachOther() throws Exception {
		var table = declared();
		var first = begin(table);
		first.materialize(connection, table, "SELECT 1 AS \"id\", 'a' AS \"value\" FROM systables WHERE tabid = 1");
		commit(first);
		var holder = begin(table);
		var other = open();
		var blocked = assertThrows(IllegalStateException.class, () -> begin(other,
				new MigrationModelExecutionSettings(Replacement.AUTO, Duration.ofSeconds(1)), table));
		assertTrue(blocked.getMessage().contains("Another sqlapp Transform run"), blocked.getMessage());
		other.rollback();
		rollback(holder);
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
				      - {name: id, type: INT, notNull: true}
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
			assertTrue(command.getResult().transactional());
			if (iteration == 0) {
				sql("UPDATE \"RAW\" SET \"value\" = 20");
				sql("INSERT INTO \"RAW\" VALUES (2, 30)");
			}
		}
		assertEquals(50, count("SELECT \"value\" FROM \"total\""));
	}

	/** A DriverManager data source; the command closes the connections it opens. */
	private DataSource dataSource() {
		return new DataSource() {
			@Override
			public Connection getConnection() throws SQLException {
				return raw(database);
			}

			@Override
			public Connection getConnection(String user, String password) throws SQLException {
				return raw(database);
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
