/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.saphana;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.DockerImageName;

import com.sap.db.jdbcext.DataSourceSAP;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.saphana.model.SapHanaMigrationModelExecutor;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelColumn;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings.Replacement;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;

/**
 * SAP HANA 2.0 Transform against a disposable HANA Express container. Each test
 * works in a uniquely named schema that it drops afterwards; lock tests commit
 * and use a second connection.
 */
class SapHanaTransformIntegrationTest {
	private static final String PASSWORD = "HxeTest9xA";
	private static final String PASSWORD_JSON = "{\"master_password\":\"" + PASSWORD + "\"}";
	// The same definition as the other HANA container tests, so a reused container
	// is shared.
	private static final GenericContainer<?> HANA = ReusableTestcontainers
			.configure(new GenericContainer<>(DockerImageName.parse("saplabs/hanaexpress:2.00.088.00.20251110.1"))
					.withCopyToContainer(Transferable.of(PASSWORD_JSON), "/hana/password.json")
					.withCommand("--passwords-url", "file:///hana/password.json", "--agree-to-sap-license",
							"--dont-check-system")
					.withExposedPorts(39041)
					.withCreateContainerCmdModifier(
							command -> command.withHostName("hxehost").getHostConfig().withShmSize(1L << 30))
					.waitingFor(
							Wait.forLogMessage(".*Startup finished.*", 1).withStartupTimeout(Duration.ofMinutes(30))));
	private final List<Connection> connections = new ArrayList<>();
	private Connection connection;
	private String schema;

	@BeforeAll
	static void start() throws SQLException {
		ReusableTestcontainers.start(HANA);
		try (var setup = raw()) {
			System.out.println("Transform test server: " + setup.getMetaData().getDatabaseProductVersion());
		}
	}

	@AfterAll
	static void stop() {
		ReusableTestcontainers.stop(HANA);
	}

	private static String url() {
		return "jdbc:sap://" + HANA.getHost() + ":" + HANA.getMappedPort(39041) + "/?databaseName=HXE";
	}

	private static Connection raw() throws SQLException {
		return DriverManager.getConnection(url(), "SYSTEM", PASSWORD);
	}

	private Connection open() throws SQLException {
		var opened = raw();
		opened.setAutoCommit(false);
		connections.add(opened);
		return opened;
	}

	@BeforeEach
	void connect() throws SQLException {
		schema = "T" + UUID.randomUUID().toString().replace("-", "").substring(0, 20).toUpperCase();
		try (var setup = raw(); var statement = setup.createStatement()) {
			statement.execute("CREATE SCHEMA \"" + schema + "\"");
		}
		connection = open();
	}

	@AfterEach
	void close() throws Exception {
		for (var opened : connections) {
			try {
				if (!opened.getAutoCommit())
					opened.rollback();
			} finally {
				opened.close();
			}
		}
		connections.clear();
		try (var cleanup = raw(); var statement = cleanup.createStatement()) {
			statement.execute("DROP SCHEMA \"" + schema + "\" CASCADE");
		}
	}

	private MigrationModel model(String name, MigrationModel.Materialization kind, List<MigrationModelColumn> columns,
			List<String> keys, MigrationModel.Storage storage) {
		return new MigrationModel(name, schema, "SELECT 1 FROM DUMMY", kind, Map.of(), columns, keys, storage);
	}

	private MigrationModel declared(MigrationModel.Storage storage) {
		return model("Order", MigrationModel.Materialization.TABLE,
				List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
						new MigrationModelColumn("value", DataType.NVARCHAR, 10L, null, false)),
				List.of("id"), storage);
	}

	private MigrationModel declared() {
		return declared(MigrationModel.Storage.DEFAULT);
	}

	private MigrationModel incremental() {
		return model("Fact", MigrationModel.Materialization.INCREMENTAL,
				List.of(new MigrationModelColumn("id", DataType.INT, null, null, false),
						new MigrationModelColumn("part", DataType.INT, null, null, false),
						new MigrationModelColumn("value", DataType.NVARCHAR, 10L, null, true)),
				List.of("id", "part"), MigrationModel.Storage.DEFAULT);
	}

	private MigrationModel view() {
		return model("Summary", MigrationModel.Materialization.VIEW, List.of(), List.of(),
				MigrationModel.Storage.DEFAULT);
	}

	private SapHanaMigrationModelExecutor begin(Connection on, MigrationModelExecutionSettings settings,
			MigrationModel... models) throws SQLException {
		var executor = (SapHanaMigrationModelExecutor) MigrationModelExecutorResolver.resolve(on);
		executor.validateModels(on, List.of(models));
		executor.beginRun(on, List.of(models), settings);
		return executor;
	}

	private SapHanaMigrationModelExecutor begin(MigrationModel... models) throws SQLException {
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

	private String relation(String name) {
		return "\"" + schema + "\".\"" + name + "\"";
	}

	private Object createTime(String name) throws SQLException {
		return scalar(
				"SELECT CREATE_TIME FROM TABLES WHERE SCHEMA_NAME = '" + schema + "' AND TABLE_NAME = '" + name + "'");
	}

	private String tableComment(String name) throws SQLException {
		return (String) scalar(
				"SELECT COMMENTS FROM TABLES WHERE SCHEMA_NAME = '" + schema + "' AND TABLE_NAME = '" + name + "'");
	}

	private String viewComment(String name) throws SQLException {
		return (String) scalar(
				"SELECT COMMENTS FROM VIEWS WHERE SCHEMA_NAME = '" + schema + "' AND VIEW_NAME = '" + name + "'");
	}

	private long lockWaitTimeout() throws SQLException {
		return count("SELECT LOCK_WAIT_TIMEOUT FROM M_TRANSACTIONS WHERE CONNECTION_ID = CURRENT_CONNECTION");
	}

	private Object ddlAutoCommit() throws SQLException {
		return scalar("SELECT VALUE FROM M_SESSION_CONTEXT WHERE CONNECTION_ID = CURRENT_CONNECTION"
				+ " AND KEY = 'DDL_AUTO_COMMIT'");
	}

	@Test
	void buildsViewsAndTablesAndKeepsTheTableOnDataRebuilds() throws Exception {
		long lockWait = lockWaitTimeout();
		Object ddl = ddlAutoCommit();
		var table = declared();
		var view = view();
		var executor = begin(table, view);
		assertEquals(3000, lockWaitTimeout());
		assertEquals("FALSE", ddlAutoCommit());
		executor.materialize(connection, table, "SELECT 1 AS \"id\", N'first' AS \"value\" FROM DUMMY");
		executor.materialize(connection, view, "SELECT \"id\", \"value\" FROM " + relation("Order"));
		connection.commit();
		executor.endRun(connection);
		Object created = createTime("Order");
		assertTrue(tableComment("Order").startsWith("sqlapp-hana-transform:1 id="), tableComment("Order"));
		assertTrue(viewComment("Summary").startsWith("sqlapp-hana-transform:1 id="), viewComment("Summary"));
		assertEquals("COLUMN",
				scalar("SELECT TABLE_TYPE FROM TABLES WHERE SCHEMA_NAME = '" + schema + "' AND TABLE_NAME = 'Order'"));
		sql("CREATE INDEX \"" + schema + "\".\"IX_VALUE\" ON " + relation("Order") + " (\"value\")");
		sql("CREATE VIEW " + relation("Dependent") + " AS SELECT \"id\" FROM " + relation("Order"));
		connection.commit();

		executor = begin(table, view);
		executor.materialize(connection, table, "SELECT 2 AS \"id\", N'second' AS \"value\" FROM DUMMY");
		executor.materialize(connection, view, "SELECT \"id\", \"value\" FROM " + relation("Order"));
		connection.commit();
		executor.endRun(connection);
		assertEquals(created, createTime("Order"));
		assertEquals("second", scalar("SELECT \"value\" FROM " + relation("Summary")));
		assertTrue(viewComment("Summary").startsWith("sqlapp-hana-transform:1 id="), "marker survives the replace");
		assertEquals(2, count("SELECT \"id\" FROM " + relation("Dependent")));
		assertEquals(1,
				count("SELECT COUNT(*) FROM INDEXES WHERE SCHEMA_NAME = '" + schema + "' AND INDEX_NAME = 'IX_VALUE'"));
		assertEquals(lockWait, lockWaitTimeout(), "endRun restores the session lock wait timeout");
		assertEquals(ddl, ddlAutoCommit(), "endRun restores DDL auto-commit");
	}

	@Test
	void mergesCompositeKeysAndRecordsLineageOnlyWhenItChanges() throws Exception {
		var fact = incremental();
		var executor = begin(fact);
		executor.materializeIncremental(connection, fact,
				"SELECT 1 AS \"id\", 1 AS \"part\", N'a' AS \"value\" FROM DUMMY", false, "sha256:lineage1");
		connection.commit();
		executor.endRun(connection);
		String marker = tableComment("Fact");
		assertTrue(marker.endsWith(" lineage=sha256:lineage1"), marker);

		executor = begin(fact);
		assertEquals("sha256:lineage1", executor.incrementalState(connection, fact).fingerprint());
		executor.materializeIncremental(connection, fact,
				"SELECT 1 AS \"id\", 1 AS \"part\", N'b' AS \"value\" FROM DUMMY UNION ALL SELECT 1, 2, N'c' FROM DUMMY",
				true, "sha256:lineage1");
		connection.commit();
		executor.endRun(connection);
		assertEquals(marker, tableComment("Fact"));
		assertEquals("b,c", scalar("SELECT STRING_AGG(\"value\", ',' ORDER BY \"part\") FROM " + relation("Fact")));

		var changed = begin(fact);
		assertThrows(IllegalArgumentException.class, () -> changed.materializeIncremental(connection, fact,
				"SELECT 1 AS \"id\", 1 AS \"part\", N'x' AS \"value\" FROM DUMMY", true, "sha256:lineage2"));
		connection.rollback();
		changed.endRun(connection);
		executor = begin(fact);
		executor.materializeIncremental(connection, fact,
				"SELECT 9 AS \"id\", 9 AS \"part\", N'z' AS \"value\" FROM DUMMY", false, "sha256:lineage2");
		connection.commit();
		executor.endRun(connection);
		assertTrue(tableComment("Fact").endsWith(" lineage=sha256:lineage2"));
		assertEquals(1, count("SELECT COUNT(*) FROM " + relation("Fact")));
	}

	@Test
	void refusesUnmanagedOutputsStructureStoreAndKindChangesWithoutChanges() throws Exception {
		sql("CREATE COLUMN TABLE " + relation("Order")
				+ " (\"id\" INTEGER NOT NULL PRIMARY KEY, \"value\" NVARCHAR(10))");
		sql("INSERT INTO " + relation("Order") + " VALUES (1, 'kept')");
		connection.commit();
		var executor = (SapHanaMigrationModelExecutor) MigrationModelExecutorResolver.resolve(connection);
		var unmanaged = assertThrows(IllegalArgumentException.class,
				() -> executor.validateModels(connection, List.of(declared())));
		assertTrue(unmanaged.getMessage().contains("no management marker"), unmanaged.getMessage());
		assertEquals("kept", scalar("SELECT \"value\" FROM " + relation("Order")));
		sql("DROP TABLE " + relation("Order"));
		connection.commit();

		var table = declared();
		var built = begin(table);
		built.materialize(connection, table, "SELECT 1 AS \"id\", N'kept' AS \"value\" FROM DUMMY");
		connection.commit();
		built.endRun(connection);
		var wider = model("Order", MigrationModel.Materialization.TABLE,
				List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
						new MigrationModelColumn("value", DataType.NVARCHAR, 20L, null, false)),
				List.of("id"), MigrationModel.Storage.DEFAULT);
		var structure = begin(wider);
		var changed = assertThrows(IllegalArgumentException.class, () -> structure.materialize(connection, wider,
				"SELECT 2 AS \"id\", N'changed' AS \"value\" FROM DUMMY"));
		assertTrue(changed.getMessage().contains("does not rebuild structure"), changed.getMessage());
		connection.rollback();
		structure.endRun(connection);
		var rowStore = assertThrows(IllegalArgumentException.class,
				() -> begin(declared(MigrationModel.Storage.ROWSTORE)));
		assertTrue(rowStore.getMessage().contains("storage ROWSTORE"), rowStore.getMessage());
		connection.rollback();
		var asView = model("Order", MigrationModel.Materialization.VIEW, List.of(), List.of(),
				MigrationModel.Storage.DEFAULT);
		assertThrows(IllegalArgumentException.class, () -> begin(asView));
		connection.rollback();
		sql("CREATE TRIGGER \"" + schema + "\".\"TR\" AFTER INSERT ON " + relation("Order")
				+ " FOR EACH ROW BEGIN DECLARE X INTEGER; X = 1; END");
		connection.commit();
		var trigger = assertThrows(IllegalArgumentException.class, () -> begin(table));
		assertTrue(trigger.getMessage().contains("triggers"), trigger.getMessage());
		connection.rollback();
		assertEquals("kept", scalar("SELECT \"value\" FROM " + relation("Order")));
	}

	@Test
	void incomingForeignKeysAreRefused() throws Exception {
		var table = declared();
		var built = begin(table);
		built.materialize(connection, table, "SELECT 1 AS \"id\", N'a' AS \"value\" FROM DUMMY");
		connection.commit();
		built.endRun(connection);
		sql("CREATE COLUMN TABLE " + relation("Child") + " (\"id\" INTEGER PRIMARY KEY, \"order\" INTEGER,"
				+ " FOREIGN KEY (\"order\") REFERENCES " + relation("Order") + " (\"id\"))");
		connection.commit();
		var refused = assertThrows(IllegalArgumentException.class, () -> begin(table));
		assertTrue(refused.getMessage().contains("incoming foreign keys"), refused.getMessage());
		assertFalse(refused.getMessage().contains("triggers"), "system RI triggers are not user triggers");
	}

	@Test
	void rejectsLossyValuesAndDuplicateKeysAndLaterFailuresRollBack() throws Exception {
		var table = declared();
		var executor = begin(table);
		var lossy = assertThrows(IllegalArgumentException.class, () -> executor.materialize(connection, table,
				"SELECT 1 AS \"id\", N'longer than ten' AS \"value\" FROM DUMMY"));
		assertTrue(lossy.getMessage().contains("value"), lossy.getMessage());
		assertThrows(IllegalArgumentException.class, () -> executor.materialize(connection, table,
				"SELECT 1 AS \"id\", N'a ' AS \"value\" FROM DUMMY UNION ALL SELECT 1, N'b' FROM DUMMY"));
		executor.materialize(connection, table, "SELECT 1 AS \"id\", N'a' AS \"value\" FROM DUMMY");
		assertEquals("a", scalar("SELECT \"value\" FROM " + relation("Order")));
		connection.rollback();
		executor.endRun(connection);
		assertNull(createTime("Order"));
		assertNull(createTime(SapHanaMigrationModelExecutor.LOCK_TABLE), "the lock table is created in the run");
	}

	@Test
	void undeclaredFloatingDecimalsAndTrailingBlanksAreNotChangedSilently() throws Exception {
		sql("CREATE COLUMN TABLE " + relation("RAW") + " (\"id\" INTEGER PRIMARY KEY, \"amount\" DECIMAL)");
		sql("INSERT INTO " + relation("RAW") + " VALUES (1, 1.5)");
		connection.commit();
		var undeclared = model("Amount", MigrationModel.Materialization.TABLE, List.of(), List.of(),
				MigrationModel.Storage.DEFAULT);
		var executor = begin(undeclared);
		var floating = assertThrows(IllegalArgumentException.class, () -> executor.materialize(connection, undeclared,
				"SELECT \"id\", \"amount\" FROM " + relation("RAW")));
		assertTrue(floating.getMessage().contains("amount"), floating.getMessage());
		connection.rollback();
		executor.endRun(connection);

		var table = declared();
		var padded = begin(table);
		padded.materialize(connection, table, "SELECT 1 AS \"id\", N'ab  ' AS \"value\" FROM DUMMY");
		connection.commit();
		padded.endRun(connection);
		assertEquals(4, count("SELECT LENGTH(\"value\") FROM " + relation("Order")));
	}

	@Test
	void viewsThatChangeExistingColumnsAreRefused() throws Exception {
		var view = view();
		var executor = begin(view);
		executor.materialize(connection, view, "SELECT 1 AS \"id\" FROM DUMMY");
		connection.commit();
		executor.endRun(connection);
		var appended = begin(view);
		appended.materialize(connection, view, "SELECT 1 AS \"id\", 2 AS \"extra\" FROM DUMMY");
		connection.commit();
		appended.endRun(connection);
		var changed = begin(view);
		assertThrows(IllegalArgumentException.class,
				() -> changed.materialize(connection, view, "SELECT N'x' AS \"id\" FROM DUMMY"));
		connection.rollback();
		changed.endRun(connection);
		assertEquals(2, count("SELECT \"extra\" FROM " + relation("Summary")));
		assertTrue(viewComment("Summary").startsWith("sqlapp-hana-transform:1 id="));
	}

	@Test
	void rowStoreAndTruncateReplacementRollBackWithTheRun() throws Exception {
		var table = declared(MigrationModel.Storage.ROWSTORE);
		var executor = begin(table);
		executor.materialize(connection, table, "SELECT 1 AS \"id\", N'a' AS \"value\" FROM DUMMY");
		connection.commit();
		executor.endRun(connection);
		assertEquals("ROW",
				scalar("SELECT TABLE_TYPE FROM TABLES WHERE SCHEMA_NAME = '" + schema + "' AND TABLE_NAME = 'Order'"));

		var truncate = new MigrationModelExecutionSettings(Replacement.TRUNCATE, null);
		var replaced = begin(connection, truncate, table);
		assertEquals(Replacement.TRUNCATE, replaced.transactionEvidence(connection).replacement());
		replaced.materialize(connection, table, "SELECT 2 AS \"id\", N'b' AS \"value\" FROM DUMMY");
		assertEquals("b", scalar("SELECT \"value\" FROM " + relation("Order")));
		connection.rollback();
		replaced.endRun(connection);
		assertEquals("a", scalar("SELECT \"value\" FROM " + relation("Order")), "TRUNCATE rolls back with the run");

		var columnStore = begin(declared(MigrationModel.Storage.DEFAULT));
		columnStore.materialize(connection, declared(), "SELECT 3 AS \"id\", N'c' AS \"value\" FROM DUMMY");
		connection.commit();
		columnStore.endRun(connection);
		assertEquals("c", scalar("SELECT \"value\" FROM " + relation("Order")), "default storage accepts a row table");
	}

	@Test
	void outputLocksExcludeRunsAcrossConnections() throws Exception {
		var table = declared();
		var first = begin(table);
		first.materialize(connection, table, "SELECT 1 AS \"id\", N'a' AS \"value\" FROM DUMMY");
		connection.commit();
		first.endRun(connection);
		first = begin(table);
		var other = open();
		var settings = new MigrationModelExecutionSettings(Replacement.AUTO, Duration.ofSeconds(1));
		long started = System.nanoTime();
		var blocked = assertThrows(IllegalStateException.class, () -> begin(other, settings, table));
		assertTrue(blocked.getMessage().contains("Another sqlapp Transform run"), blocked.getMessage());
		assertTrue(Duration.ofNanos(System.nanoTime() - started).toSeconds() < 30, "lockTimeout bounds the wait");
		other.rollback();
		first.materialize(connection, table, "SELECT 2 AS \"id\", N'b' AS \"value\" FROM DUMMY");
		connection.commit();
		first.endRun(connection);
		var second = begin(other, settings, table);
		second.materialize(other, table, "SELECT 3 AS \"id\", N'c' AS \"value\" FROM DUMMY");
		other.commit();
		second.endRun(other);
		assertEquals("c", scalar("SELECT \"value\" FROM " + relation("Order")));
	}

	@Test
	void commandChainBuildsTwiceAndMergesIncrementally(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory)
			throws Exception {
		sql("CREATE COLUMN TABLE " + relation("RAW") + " (\"id\" INTEGER NOT NULL PRIMARY KEY, \"value\" INTEGER)");
		sql("INSERT INTO " + relation("RAW") + " VALUES (1, 10)");
		connection.commit();
		String yaml = """
				models:
				  - name: stage
				    schema: %1$s
				    materialized: table
				    query: SELECT "id", "value" FROM "%1$s"."RAW"
				  - name: fact
				    schema: %1$s
				    materialized: incremental
				    storage: rowstore
				    columns:
				      - {name: id, type: INT}
				      - {name: value, type: INT, notNull: true}
				    primaryKey: [id]
				    query: SELECT "id", "value" FROM /*$ref*/stage
				    dataTests:
				      - expression: "\\"value\\" >= 0"
				  - name: total
				    schema: %1$s
				    query: SELECT SUM("value") AS "value" FROM /*$ref*/fact
				""".formatted(schema);
		var file = directory.resolve("models.yaml");
		java.nio.file.Files.writeString(file, yaml, java.nio.charset.StandardCharsets.UTF_8);
		var source = new DataSourceSAP();
		source.setUrl(url());
		source.setUser("SYSTEM");
		source.setPassword(PASSWORD);
		for (int iteration = 0; iteration < 2; iteration++) {
			var command = new dev.sqlapp.data.db.command.migration.model.ExecuteMigrationModelsCommand();
			command.setConfigurationFile(file.toFile());
			command.setDataSource(source);
			command.setCloseDataSource(false);
			command.run();
			assertTrue(command.getResult().isSuccess());
			assertTrue(command.getResult().transactional());
			assertEquals("SAP HANA", command.getResult().evidence().product());
			if (iteration == 0) {
				sql("UPDATE " + relation("RAW") + " SET \"value\" = 20");
				sql("INSERT INTO " + relation("RAW") + " VALUES (2, 30)");
				connection.commit();
			}
		}
		assertEquals(50, count("SELECT \"value\" FROM " + relation("total")));
		assertEquals("ROW",
				scalar("SELECT TABLE_TYPE FROM TABLES WHERE SCHEMA_NAME = '" + schema + "' AND TABLE_NAME = 'fact'"));
	}
}
