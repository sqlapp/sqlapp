/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.vertica;

import static org.junit.jupiter.api.Assertions.*;

import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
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
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.dialect.vertica.model.VerticaMigrationModelExecutor;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelColumn;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings.Replacement;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;

/**
 * Vertica Transform against a disposable Vertica container. Every test owns a
 * schema, set as the search path of its connections and dropped with CASCADE
 * afterwards. Connections use auto-commit, as the Runner does for Vertica.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class VerticaTransformIntegrationSupport {
	private static final AtomicInteger SCHEMAS = new AtomicInteger();
	private GenericContainer<?> container;
	private final List<Connection> connections = new ArrayList<>();
	private Connection connection;
	private String schema;

	/** The Vertica CE image, such as ratiopbc/vertica-ce:v25.1.0-0. */
	protected abstract String image();

	@BeforeAll
	void start() throws SQLException {
		container = ReusableTestcontainers
				.configure(new GenericContainer<>(DockerImageName.parse(image())).withExposedPorts(5433).waitingFor(Wait
						.forLogMessage(".*Vertica is now running.*\\n", 1).withStartupTimeout(Duration.ofMinutes(5))));
		ReusableTestcontainers.start(container);
		try (var setup = DriverManager.getConnection(url(null), "dbadmin", "")) {
			System.out.println("Transform test server: " + setup.getMetaData().getDatabaseProductVersion());
		}
	}

	@AfterAll
	void stop() {
		if (container != null)
			ReusableTestcontainers.stop(container);
	}

	private String url(String searchPath) {
		return "jdbc:vertica://" + container.getHost() + ":" + container.getMappedPort(5433) + "/VMart"
				+ (searchPath == null ? "" : "?SearchPath=" + searchPath);
	}

	private Connection raw() throws SQLException {
		return DriverManager.getConnection(url(schema), "dbadmin", "");
	}

	private Connection open() throws SQLException {
		var opened = raw();
		connections.add(opened);
		return opened;
	}

	@BeforeEach
	void connect() throws SQLException {
		schema = "tf_" + ProcessHandle.current().pid() + "_" + SCHEMAS.incrementAndGet();
		try (var setup = DriverManager.getConnection(url(null), "dbadmin", "");
				var statement = setup.createStatement()) {
			statement.execute("CREATE SCHEMA " + schema);
		}
		connection = open();
	}

	@AfterEach
	void close() throws Exception {
		for (var opened : connections)
			try {
				if (!opened.isClosed() && !opened.getAutoCommit())
					opened.rollback();
			} catch (SQLException ignored) {
				// closing below ends the session anyway
			} finally {
				opened.close();
			}
		connections.clear();
		try (var cleanup = DriverManager.getConnection(url(null), "dbadmin", "");
				var statement = cleanup.createStatement()) {
			statement.execute("DROP SCHEMA IF EXISTS " + schema + "_other CASCADE");
			statement.execute("DROP SCHEMA " + schema + " CASCADE");
			statement.execute("DROP USER IF EXISTS " + schema + "_reader");
		}
	}

	private MigrationModel model(String name, MigrationModel.Materialization kind, List<MigrationModelColumn> columns,
			List<String> keys) {
		return new MigrationModel(name, null, "SELECT 1", kind, Map.of(), columns, keys);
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

	private VerticaMigrationModelExecutor begin(Connection on, MigrationModelExecutionSettings settings,
			MigrationModel... models) throws SQLException {
		var executor = (VerticaMigrationModelExecutor) MigrationModelExecutorResolver.resolve(on);
		executor.validateModels(on, List.of(models));
		executor.beginRun(on, List.of(models), settings);
		return executor;
	}

	private VerticaMigrationModelExecutor begin(MigrationModel... models) throws SQLException {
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
		return scalar("SELECT table_id FROM v_catalog.tables WHERE table_schema = '" + schema
				+ "' AND LOWER(table_name) = LOWER('" + name + "') UNION ALL SELECT table_id FROM v_catalog.views"
				+ " WHERE table_schema = '" + schema + "' AND LOWER(table_name) = LOWER('" + name + "')");
	}

	private String comment(String name) throws SQLException {
		return (String) scalar("SELECT comment FROM v_catalog.comments WHERE object_schema = '" + schema
				+ "' AND LOWER(object_name) = LOWER('" + name + "') AND object_type IN ('TABLE', 'VIEW')");
	}

	private long stages() throws SQLException {
		return count("SELECT COUNT(*) FROM v_catalog.tables WHERE is_temp_table AND table_name ILIKE 'sqlapp_m_%'");
	}

	private String lineage(String name) throws SQLException {
		String owner = comment(name).replaceAll(".* owner=", "");
		return (String) scalar(
				"SELECT \"FINGERPRINT\" FROM \"SQLAPP_TRANSFORM_STATE\" WHERE \"OWNER_ID\" = '" + owner + "'");
	}

	private String lockTimeout(Connection on) throws SQLException {
		try (var statement = on.createStatement();
				var rows = statement.executeQuery("SELECT current_level || ':' || current_value FROM"
						+ " v_monitor.configuration_parameters WHERE parameter_name = 'LockTimeout'")) {
			rows.next();
			return rows.getString(1);
		}
	}

	@Test
	void buildsViewsAndTablesAndKeepsTheTableOnDataRebuilds() throws Exception {
		var table = declared();
		var view = view();
		var executor = begin(table, view);
		assertFalse(executor.supportsTransactions());
		assertEquals("\"" + schema + "\".\"Order\"", executor.relation(table));
		executor.materialize(connection, table, "SELECT 1 AS \"id\", 'first' AS \"value\"");
		executor.materialize(connection, view, "SELECT \"id\", \"value\" FROM \"Order\"");
		Object id = relationId("Order");
		assertTrue(comment("Order").startsWith("sqlapp-vertica-table:1 id="), comment("Order"));
		assertTrue(comment("Summary").startsWith("sqlapp-vertica-view:1 id="), comment("Summary"));
		assertEquals(1L, count("SELECT COUNT(*) FROM v_catalog.primary_keys WHERE table_schema = '" + schema
				+ "' AND table_name = 'Order' AND column_name = 'id'"));
		String reader = schema + "_reader";
		sql("CREATE USER " + reader);
		sql("GRANT USAGE ON SCHEMA " + schema + " TO " + reader);
		sql("GRANT SELECT ON \"Summary\" TO " + reader);
		sql("CREATE VIEW \"Dependent\" AS SELECT \"id\" FROM \"Order\"");
		sql("CREATE PROJECTION \"Order_by_value\" AS SELECT \"value\", \"id\" FROM \"Order\" ORDER BY \"value\""
				+ " UNSEGMENTED ALL NODES");

		executor = begin(table, view);
		executor.materialize(connection, table, "SELECT 2 AS \"id\", 'second' AS \"value\"");
		executor.materialize(connection, view, "SELECT \"id\", \"value\" FROM \"Order\"");
		assertEquals(id, relationId("Order"));
		assertEquals("second", scalar("SELECT \"value\" FROM \"Summary\""));
		assertEquals(2L, count("SELECT \"id\" FROM \"Dependent\""));
		assertEquals(1L, count("SELECT COUNT(*) FROM v_catalog.projections WHERE projection_schema = '" + schema
				+ "' AND projection_name ILIKE 'Order_by_value%'"));
		assertTrue(comment("Summary").startsWith("sqlapp-vertica-view:1 id="), "the view gets its marker back");
		assertEquals(1L, count("SELECT COUNT(*) FROM v_catalog.grants WHERE object_schema = '" + schema
				+ "' AND object_name = 'Summary' AND grantee = '" + reader + "'"), "view grants are kept");
		assertEquals(0, stages(), "stage tables are dropped");
	}

	@Test
	void mergesCompositeKeysAndKeepsLineageWithTheRows() throws Exception {
		var fact = incremental();
		var executor = begin(fact);
		executor.materializeIncremental(connection, fact, "SELECT 1 AS \"id\", 1 AS \"part\", 'a' AS \"value\"", false,
				"sha256:lineage1");
		assertEquals("sha256:lineage1", lineage("Fact"));
		assertEquals("sqlapp-vertica-state:1", comment("SQLAPP_TRANSFORM_STATE"));

		executor = begin(fact);
		assertEquals("sha256:lineage1", executor.incrementalState(connection, fact).fingerprint());
		executor.materializeIncremental(connection, fact,
				"SELECT 1 AS \"id\", 1 AS \"part\", 'b' AS \"value\" UNION ALL SELECT 1, 2, 'c'", true,
				"sha256:lineage1");
		assertEquals("b,c", scalar("SELECT LISTAGG(\"value\") WITHIN GROUP (ORDER BY \"part\") FROM \"Fact\""));

		var changed = begin(fact);
		assertThrows(IllegalArgumentException.class, () -> changed.materializeIncremental(connection, fact,
				"SELECT 1 AS \"id\", 1 AS \"part\", 'x' AS \"value\"", true, "sha256:lineage2"));
		executor = begin(fact);
		executor.materializeIncremental(connection, fact, "SELECT 9 AS \"id\", 9 AS \"part\", 'z' AS \"value\"", false,
				"sha256:lineage2");
		assertEquals("sha256:lineage2", lineage("Fact"));
		assertEquals(1L, count("SELECT COUNT(*) FROM \"Fact\""));
		assertEquals(0, stages());
	}

	@Test
	void outputsInAnotherSchemaKeepTheirLineageThere() throws Exception {
		String other = schema + "_other";
		sql("CREATE SCHEMA " + other);
		var fact = new MigrationModel("Fact", other, "SELECT 1", MigrationModel.Materialization.INCREMENTAL, Map.of(),
				incremental().columns(), List.of("id", "part"));
		var executor = begin(fact);
		assertEquals("\"" + other + "\".\"Fact\"", executor.relation(fact));
		executor.materializeIncremental(connection, fact, "SELECT 1 AS \"id\", 1 AS \"part\", 'a' AS \"value\"", false,
				"sha256:other");
		assertEquals(1L, count("SELECT COUNT(*) FROM " + other + ".\"SQLAPP_TRANSFORM_STATE\""));
		assertNull(relationId("SQLAPP_TRANSFORM_STATE"), "the current schema gets no lineage table");
		assertEquals("sha256:other", begin(fact).incrementalState(connection, fact).fingerprint());
	}

	@Test
	void refusesUnmanagedOutputsStructureKindAndUnsafeFeaturesWithoutChanges() throws Exception {
		sql("CREATE TABLE \"Order\" (\"id\" INT NOT NULL PRIMARY KEY, \"value\" VARCHAR(10))");
		sql("INSERT INTO \"Order\" VALUES (1, 'kept')");
		var executor = (VerticaMigrationModelExecutor) MigrationModelExecutorResolver.resolve(connection);
		var unmanaged = assertThrows(IllegalArgumentException.class,
				() -> executor.validateModels(connection, List.of(declared())));
		assertTrue(unmanaged.getMessage().contains("no management marker"), unmanaged.getMessage());
		var otherCase = model("ORDER", MigrationModel.Materialization.TABLE, declared().columns(), List.of("id"));
		var folded = assertThrows(IllegalArgumentException.class,
				() -> executor.validateModels(connection, List.of(otherCase)));
		assertTrue(folded.getMessage().contains("no management marker"), "names are case-insensitive");
		sql("DROP TABLE \"Order\"");

		var table = declared();
		begin(table).materialize(connection, table, "SELECT 1 AS \"id\", 'kept' AS \"value\"");
		var wider = model("Order", MigrationModel.Materialization.TABLE,
				List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
						new MigrationModelColumn("value", DataType.VARCHAR, 20L, null, false)),
				List.of("id"));
		var structure = begin(wider);
		var changed = assertThrows(IllegalArgumentException.class,
				() -> structure.materialize(connection, wider, "SELECT 2 AS \"id\", 'changed' AS \"value\""));
		assertTrue(changed.getMessage().contains("does not rebuild structure"), changed.getMessage());
		var asView = model("Order", MigrationModel.Materialization.VIEW, List.of(), List.of());
		assertThrows(IllegalArgumentException.class, () -> begin(asView));
		sql("CREATE TABLE \"Child\" (\"id\" INT NOT NULL PRIMARY KEY, \"order\" INT REFERENCES \"Order\" (\"id\"))");
		var foreign = assertThrows(IllegalArgumentException.class, () -> begin(table));
		assertTrue(foreign.getMessage().contains("incoming foreign keys"), foreign.getMessage());
		sql("DROP TABLE \"Child\"");
		sql("CREATE ACCESS POLICY ON \"Order\" FOR ROWS WHERE \"id\" > 0 ENABLE");
		var policy = assertThrows(IllegalArgumentException.class, () -> begin(table));
		assertTrue(policy.getMessage().contains("access policies"), policy.getMessage());
		sql("DROP ACCESS POLICY ON \"Order\" FOR ROWS");
		begin(table);
		assertEquals("kept", scalar("SELECT \"value\" FROM \"Order\""));
		assertEquals(0, stages());
	}

	@Test
	void rejectsLossyValuesAndDuplicateKeysBeforeCreatingTheOutput() throws Exception {
		var table = declared();
		var executor = begin(table);
		var lossy = assertThrows(IllegalArgumentException.class,
				() -> executor.materialize(connection, table, "SELECT 1 AS \"id\", 'longer than ten' AS \"value\""));
		assertTrue(lossy.getMessage().contains("Order"), lossy.getMessage());
		assertThrows(IllegalArgumentException.class,
				() -> executor.materialize(connection, table, "SELECT 1 AS \"id\", 'éééééé' AS \"value\""),
				"VARCHAR lengths are bytes");
		assertThrows(IllegalArgumentException.class, () -> executor.materialize(connection, table,
				"SELECT 1 AS \"id\", 'a' AS \"value\" UNION ALL SELECT 1, 'b'"));
		assertThrows(IllegalArgumentException.class,
				() -> executor.materialize(connection, table, "SELECT NULL::INT AS \"id\", 'a' AS \"value\""));
		var rounded = model("Amount", MigrationModel.Materialization.TABLE,
				List.of(new MigrationModelColumn("amount", DataType.DECIMAL, 10L, 2, false)), List.of());
		var decimal = begin(rounded);
		assertThrows(IllegalArgumentException.class,
				() -> decimal.materialize(connection, rounded, "SELECT CAST(1.239 AS NUMERIC(10,3)) AS \"amount\""));
		assertThrows(IllegalArgumentException.class, () -> decimal.materialize(connection, rounded,
				"SELECT CAST(123456789.5 AS NUMERIC(12,1)) AS \"amount\""));
		assertNull(relationId("Order"), "a refused model creates no output");
		assertNull(relationId("Amount"));
		assertEquals(0, stages());
		executor.materialize(connection, table, "SELECT 1 AS \"id\", 'a  ' AS \"value\"");
		assertEquals(3L, count("SELECT CHARACTER_LENGTH(\"value\") FROM \"Order\""), "trailing blanks are kept");
	}

	@Test
	void inferredColumnsAndParametersKeepTheirTypes() throws Exception {
		var inferred = new MigrationModel("Typed", null, "SELECT 1", MigrationModel.Materialization.TABLE,
				Map.of("since", java.time.LocalDate.of(2024, 1, 2), "label", "é"));
		var executor = begin(inferred);
		executor.materialize(connection, inferred,
				"SELECT 1 AS \"n\", 1.25 AS \"d\", TRUE AS \"b\", 1.5::FLOAT AS \"f\", /*since*/'2000-01-01'::DATE"
						+ " AS \"since\", /*label*/'x' AS \"label\", '2024-01-02 03:04:05.123456'::TIMESTAMP AS \"ts\","
						+ " '10:00:01'::TIME AS \"t\", 'ab'::VARBINARY(4) AS \"bin\", 'x'::LONG VARCHAR(100) AS \"long\"");
		assertEquals(java.sql.Date.valueOf("2024-01-02"), scalar("SELECT \"since\" FROM \"Typed\""));
		assertEquals("é", scalar("SELECT \"label\" FROM \"Typed\""));
		Object id = relationId("Typed");
		begin(inferred).materialize(connection, inferred,
				"SELECT 1 AS \"n\", 1.25 AS \"d\", TRUE AS \"b\", 1.5::FLOAT AS \"f\", /*since*/'2000-01-01'::DATE"
						+ " AS \"since\", /*label*/'x' AS \"label\", '2024-01-02 03:04:05.123456'::TIMESTAMP AS \"ts\","
						+ " '10:00:01'::TIME AS \"t\", 'ab'::VARBINARY(4) AS \"bin\", 'x'::LONG VARCHAR(100) AS \"long\"");
		assertEquals(id, relationId("Typed"), "an inferred table matches its result on the next run");
		assertEquals(10L, count("SELECT COUNT(*) FROM v_catalog.columns WHERE table_schema = '" + schema
				+ "' AND table_name = 'Typed'"));
		assertEquals(0, stages());
	}

	@Test
	void declaredTypesBuildAndMatchTheirTableOnTheNextRun() throws Exception {
		var typed = model("Declared", MigrationModel.Materialization.TABLE,
				List.of(new MigrationModelColumn("id", DataType.SMALLINT, null, null, true),
						new MigrationModelColumn("tiny", DataType.TINYINT, null, null, false),
						new MigrationModelColumn("real", DataType.REAL, null, null, false),
						new MigrationModelColumn("double", DataType.DOUBLE, null, null, false),
						new MigrationModelColumn("amount", DataType.NUMERIC, 10L, 2, false),
						new MigrationModelColumn("code", DataType.CHAR, 3L, null, false),
						new MigrationModelColumn("bytes", DataType.BINARY, 2L, null, false),
						new MigrationModelColumn("ttz", DataType.TIME_WITH_TIMEZONE, null, null, false),
						new MigrationModelColumn("tstz", DataType.TIMESTAMP_WITH_TIMEZONE, null, null, false),
						new MigrationModelColumn("text", DataType.LONGVARCHAR, 100000L, null, false),
						new MigrationModelColumn("blob", DataType.LONGVARBINARY, 100000L, null, false)),
				List.of("id"));
		String query = "SELECT 1 AS \"id\", 2 AS \"tiny\", 1.5::FLOAT AS \"real\", 2.5::FLOAT AS \"double\","
				+ " 12.34 AS \"amount\", 'ab' AS \"code\", HEX_TO_BINARY('0102') AS \"bytes\","
				+ " '10:00:01+02'::TIMETZ AS \"ttz\","
				+ " '2024-01-02 03:04:05+00'::TIMESTAMPTZ AS \"tstz\", REPEAT('x'::LONG VARCHAR(100000), 70000) AS"
				+ " \"text\", HEX_TO_BINARY('ff')::LONG VARBINARY(100000) AS \"blob\"";
		begin(typed).materialize(connection, typed, query);
		Object id = relationId("Declared");
		begin(typed).materialize(connection, typed, query);
		assertEquals(id, relationId("Declared"), "the second run keeps the table");
		assertEquals(70000L, count("SELECT OCTET_LENGTH(\"text\") FROM \"Declared\""));
		assertEquals("ab ", scalar("SELECT \"code\" FROM \"Declared\""));
		assertEquals(0, stages());
	}

	@Test
	void viewsThatChangeExistingColumnsAreRefusedBeforeAnyDdl() throws Exception {
		var view = view();
		begin(view).materialize(connection, view, "SELECT 1 AS \"id\"");
		begin(view).materialize(connection, view, "SELECT 1 AS \"id\", 2 AS \"extra\"");
		var changed = begin(view);
		var refused = assertThrows(IllegalArgumentException.class,
				() -> changed.materialize(connection, view, "SELECT 'x' AS \"id\""));
		assertTrue(refused.getMessage().contains("nothing was changed"), refused.getMessage());
		assertEquals(2L, count("SELECT \"extra\" FROM \"Summary\""));
		assertTrue(comment("Summary").startsWith("sqlapp-vertica-view:1 id="));
	}

	@Test
	void settingsTheEngineCannotHonourAreRefused() throws Exception {
		var table = declared();
		for (var settings : List.of(new MigrationModelExecutionSettings(Replacement.TRUNCATE, null),
				new MigrationModelExecutionSettings(Replacement.AUTO, Duration.ofMillis(1500)),
				new MigrationModelExecutionSettings(Replacement.AUTO, null, true)))
			assertThrows(IllegalArgumentException.class, () -> begin(connection, settings, table));
		connection.setAutoCommit(false);
		var executor = (VerticaMigrationModelExecutor) MigrationModelExecutorResolver.resolve(connection);
		assertThrows(IllegalArgumentException.class, () -> executor.validateModels(connection, List.of(table)));
		connection.setAutoCommit(true);
		var reserved = model("sqlapp_transform_state", MigrationModel.Materialization.TABLE, List.of(), List.of());
		assertThrows(IllegalArgumentException.class, () -> executor.validateModels(connection, List.of(reserved)));
		assertNull(relationId("Order"));
	}

	@Test
	void lockTimeoutBoundsWaitsAndTheSessionValueIsRestored() throws Exception {
		var table = declared();
		begin(table).materialize(connection, table, "SELECT 1 AS \"id\", 'kept' AS \"value\"");
		String before = lockTimeout(connection);
		var holder = open();
		holder.setAutoCommit(false);
		try (var statement = holder.createStatement()) {
			statement.execute("DELETE FROM \"Order\"");
		}
		var executor = begin(connection, new MigrationModelExecutionSettings(Replacement.AUTO, Duration.ofSeconds(1)),
				table);
		long started = System.nanoTime();
		var blocked = assertThrows(SQLException.class,
				() -> executor.materialize(connection, table, "SELECT 2 AS \"id\", 'new' AS \"value\""));
		long waited = Duration.ofNanos(System.nanoTime() - started).toSeconds();
		assertTrue(waited < 30, "waited " + waited + "s: " + blocked.getMessage());
		assertEquals("55V03", blocked.getSQLState(), blocked.getMessage());
		assertEquals(before, lockTimeout(connection), "the session LockTimeout is restored");
		holder.rollback();
		assertEquals("kept", scalar("SELECT \"value\" FROM \"Order\""), "the refused publication rolled back");
		assertEquals(0, stages());
	}

	@Test
	void commandChainBuildsTwiceAndMergesIncrementally(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory)
			throws Exception {
		sql("CREATE TABLE \"RAW\" (\"id\" INT NOT NULL PRIMARY KEY, \"value\" INT)");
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
		assertEquals(50L, count("SELECT \"value\" FROM \"total\""));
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
