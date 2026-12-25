/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.db2;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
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

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.db2.model.Db2MigrationModelExecutor;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelColumn;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;

/**
 * Db2 LUW Transform against a disposable Db2 Community container. Each test
 * works in a uniquely named schema that it drops afterwards; lock tests commit
 * and use a second connection.
 */
class Db2TransformIntegrationTest {
	private static final SqlReadyDb2Container DB2 = new SqlReadyDb2Container(
			System.getProperty("sqlapp.test.db2.image", "icr.io/db2_community/db2:12.1.5.0"));
	private final List<Connection> connections = new ArrayList<>();
	private Connection connection;
	private String schema;

	@BeforeAll
	static void start() throws SQLException {
		DB2.start();
		try (var setup = DB2.createConnection(""); var statement = setup.createStatement()) {
			try {
				statement.execute("CREATE USER TEMPORARY TABLESPACE SQLAPP_USERTEMP MANAGED BY AUTOMATIC STORAGE");
			} catch (SQLException e) {
				if (!"42710".equals(e.getSQLState()))
					throw e;
			}
			System.out.println("Transform test server: " + setup.getMetaData().getDatabaseProductVersion());
		}
	}

	@AfterAll
	static void stop() {
		if (!ReusableTestcontainers.isReuseEnabled())
			DB2.stop();
	}

	private Connection open() throws SQLException {
		var opened = DB2.createConnection("");
		opened.setAutoCommit(false);
		connections.add(opened);
		return opened;
	}

	@BeforeEach
	void connect() throws SQLException {
		connection = open();
		schema = "T" + UUID.randomUUID().toString().replace("-", "").substring(0, 20).toUpperCase();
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
		try (var cleanup = DB2.createConnection(""); var statement = cleanup.createStatement()) {
			cleanup.setAutoCommit(true);
			List<String[]> objects = new ArrayList<>();
			try (var rows = statement.executeQuery(
					"SELECT TABNAME, TYPE FROM SYSCAT.TABLES WHERE TABSCHEMA = '" + schema + "' ORDER BY TYPE DESC")) {
				while (rows.next())
					objects.add(new String[] { rows.getString(1), rows.getString(2).strip() });
			}
			for (var object : objects)
				statement.execute(("V".equals(object[1]) ? "DROP VIEW " : "DROP TABLE ") + "\"" + schema + "\".\""
						+ object[0] + "\"");
			try {
				statement.execute("DROP SCHEMA \"" + schema + "\" RESTRICT");
			} catch (SQLException e) {
				if (!"42704".equals(e.getSQLState()))
					throw e;
			}
		}
	}

	private MigrationModel model(String name, MigrationModel.Materialization kind, List<MigrationModelColumn> columns,
			List<String> keys) {
		return new MigrationModel(name, schema, "SELECT 1 FROM SYSIBM.SYSDUMMY1", kind, Map.of(), columns, keys);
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

	private Db2MigrationModelExecutor begin(Connection on, MigrationModelExecutionSettings settings,
			MigrationModel... models) throws SQLException {
		var executor = (Db2MigrationModelExecutor) MigrationModelExecutorResolver.resolve(on);
		executor.validateModels(on, List.of(models));
		executor.beginRun(on, List.of(models), settings);
		return executor;
	}

	private Db2MigrationModelExecutor begin(MigrationModel... models) throws SQLException {
		return begin(connection, MigrationModelExecutionSettings.DEFAULT, models);
	}

	private Object scalar(String sql) throws SQLException {
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
			return rows.next() ? rows.getObject(1) : null;
		}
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
		return scalar("SELECT CREATE_TIME FROM SYSCAT.TABLES WHERE TABSCHEMA = '" + schema + "' AND TABNAME = '" + name
				+ "'");
	}

	private String remarks(String name) throws SQLException {
		return (String) scalar(
				"SELECT REMARKS FROM SYSCAT.TABLES WHERE TABSCHEMA = '" + schema + "' AND TABNAME = '" + name + "'");
	}

	@Test
	void buildsViewsAndTablesAndKeepsTheTableOnDataRebuilds() throws Exception {
		Object lockTimeout = scalar("VALUES CURRENT LOCK TIMEOUT");
		var table = declared();
		var view = view();
		var executor = begin(table, view);
		executor.materialize(connection, table, "SELECT 1 AS \"id\", 'first' AS \"value\" FROM SYSIBM.SYSDUMMY1");
		executor.materialize(connection, view, "SELECT \"id\", \"value\" FROM " + relation("Order"));
		executor.endRun(connection);
		connection.commit();
		Object created = createTime("Order");
		assertTrue(remarks("Order").startsWith("sqlapp-db2-transform:1 id="), remarks("Order"));
		assertTrue(remarks("Summary").startsWith("sqlapp-db2-transform:1 id="), remarks("Summary"));
		sql("CREATE INDEX \"" + schema + "\".\"IX_VALUE\" ON " + relation("Order") + " (\"value\")");
		sql("CREATE VIEW " + relation("Dependent") + " AS SELECT \"id\" FROM " + relation("Order"));
		connection.commit();

		executor = begin(table, view);
		executor.materialize(connection, table, "SELECT 2 AS \"id\", 'second' AS \"value\" FROM SYSIBM.SYSDUMMY1");
		executor.materialize(connection, view, "SELECT \"id\", \"value\" FROM " + relation("Order"));
		executor.endRun(connection);
		connection.commit();
		assertEquals(created, createTime("Order"));
		assertEquals("second", scalar("SELECT \"value\" FROM " + relation("Summary")));
		assertEquals(2, ((Number) scalar("SELECT \"id\" FROM " + relation("Dependent"))).intValue());
		assertEquals(1, ((Number) scalar(
				"SELECT COUNT(*) FROM SYSCAT.INDEXES WHERE TABSCHEMA = '" + schema + "' AND INDNAME = 'IX_VALUE'"))
				.intValue());
		assertEquals(lockTimeout, scalar("VALUES CURRENT LOCK TIMEOUT"), "endRun restores the session lock timeout");
	}

	@Test
	void mergesCompositeKeysAndRecordsLineageOnlyWhenItChanges() throws Exception {
		var fact = incremental();
		var executor = begin(fact);
		executor.materializeIncremental(connection, fact,
				"SELECT 1 AS \"id\", 1 AS \"part\", 'a' AS \"value\" FROM SYSIBM.SYSDUMMY1", false, "lineage1");
		executor.endRun(connection);
		connection.commit();
		String marker = remarks("Fact");
		assertTrue(marker.endsWith(" lineage=lineage1"), marker);

		executor = begin(fact);
		assertEquals("lineage1", executor.incrementalState(connection, fact).fingerprint());
		executor.materializeIncremental(connection, fact,
				"SELECT 1 AS \"id\", 1 AS \"part\", 'b' AS \"value\" FROM SYSIBM.SYSDUMMY1 UNION ALL"
						+ " SELECT 1, 2, 'c' FROM SYSIBM.SYSDUMMY1",
				true, "lineage1");
		executor.endRun(connection);
		connection.commit();
		assertEquals(marker, remarks("Fact"));
		assertEquals("b,c",
				scalar("SELECT LISTAGG(\"value\", ',') WITHIN GROUP (ORDER BY \"part\") FROM " + relation("Fact")));

		var changed = begin(fact);
		assertThrows(IllegalArgumentException.class, () -> changed.materializeIncremental(connection, fact,
				"SELECT 1 AS \"id\", 1 AS \"part\", 'x' AS \"value\" FROM SYSIBM.SYSDUMMY1", true, "lineage2"));
		connection.rollback();
		changed.endRun(connection);
		executor = begin(fact);
		executor.materializeIncremental(connection, fact,
				"SELECT 9 AS \"id\", 9 AS \"part\", 'z' AS \"value\" FROM SYSIBM.SYSDUMMY1", false, "lineage2");
		executor.endRun(connection);
		connection.commit();
		assertTrue(remarks("Fact").endsWith(" lineage=lineage2"));
		assertEquals(1, ((Number) scalar("SELECT COUNT(*) FROM " + relation("Fact"))).intValue());
	}

	@Test
	void refusesUnmanagedOutputsStructureAndKindChangesWithoutChanges() throws Exception {
		sql("CREATE TABLE " + relation("Order") + " (\"id\" INTEGER NOT NULL PRIMARY KEY, \"value\" VARCHAR(10))");
		sql("INSERT INTO " + relation("Order") + " VALUES (1, 'kept')");
		connection.commit();
		var executor = (Db2MigrationModelExecutor) MigrationModelExecutorResolver.resolve(connection);
		var unmanaged = assertThrows(IllegalArgumentException.class,
				() -> executor.validateModels(connection, List.of(declared())));
		assertTrue(unmanaged.getMessage().contains("no management marker"), unmanaged.getMessage());
		assertEquals("kept", scalar("SELECT \"value\" FROM " + relation("Order")));
		sql("DROP TABLE " + relation("Order"));
		connection.commit();

		var table = declared();
		var built = begin(table);
		built.materialize(connection, table, "SELECT 1 AS \"id\", 'kept' AS \"value\" FROM SYSIBM.SYSDUMMY1");
		built.endRun(connection);
		connection.commit();
		var wider = model("Order", MigrationModel.Materialization.TABLE,
				List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
						new MigrationModelColumn("value", DataType.VARCHAR, 20L, null, false)),
				List.of("id"));
		var structure = begin(wider);
		assertThrows(IllegalArgumentException.class, () -> structure.materialize(connection, wider,
				"SELECT 2 AS \"id\", 'changed' AS \"value\" FROM SYSIBM.SYSDUMMY1"));
		connection.rollback();
		structure.endRun(connection);
		var asView = model("Order", MigrationModel.Materialization.VIEW, List.of(), List.of());
		assertThrows(IllegalArgumentException.class, () -> begin(asView));
		connection.rollback();
		assertEquals("kept", scalar("SELECT \"value\" FROM " + relation("Order")));
	}

	@Test
	void rejectsLossyValuesAndDuplicateKeysAndLaterFailuresRollBack() throws Exception {
		var table = declared();
		var executor = begin(table);
		var lossy = assertThrows(IllegalArgumentException.class, () -> executor.materialize(connection, table,
				"SELECT 1 AS \"id\", 'longer than ten' AS \"value\" FROM SYSIBM.SYSDUMMY1"));
		assertTrue(lossy.getMessage().contains("value"), lossy.getMessage());
		assertThrows(IllegalArgumentException.class, () -> executor.materialize(connection, table,
				"SELECT 1 AS \"id\", 'a' AS \"value\" FROM SYSIBM.SYSDUMMY1 UNION ALL SELECT 1, 'b' FROM SYSIBM.SYSDUMMY1"));
		executor.materialize(connection, table, "SELECT 1 AS \"id\", 'a' AS \"value\" FROM SYSIBM.SYSDUMMY1");
		assertEquals("a", scalar("SELECT \"value\" FROM " + relation("Order")));
		connection.rollback();
		executor.endRun(connection);
		assertNull(createTime("Order"));
		assertNull(createTime(Db2MigrationModelExecutor.LOCK_TABLE), "the lock table is created in the run");
	}

	@Test
	void viewsThatChangeExistingColumnsAreRefused() throws Exception {
		var view = view();
		var executor = begin(view);
		executor.materialize(connection, view, "SELECT 1 AS \"id\" FROM SYSIBM.SYSDUMMY1");
		executor.endRun(connection);
		connection.commit();
		var appended = begin(view);
		appended.materialize(connection, view, "SELECT 1 AS \"id\", 2 AS \"extra\" FROM SYSIBM.SYSDUMMY1");
		appended.endRun(connection);
		connection.commit();
		var changed = begin(view);
		assertThrows(IllegalArgumentException.class,
				() -> changed.materialize(connection, view, "SELECT 'x' AS \"id\" FROM SYSIBM.SYSDUMMY1"));
		connection.rollback();
		changed.endRun(connection);
		assertEquals(2, ((Number) scalar("SELECT \"extra\" FROM " + relation("Summary"))).intValue());
	}

	@Test
	void outputLocksExcludeRunsAcrossConnections() throws Exception {
		var table = declared();
		var first = begin(table);
		first.materialize(connection, table, "SELECT 1 AS \"id\", 'a' AS \"value\" FROM SYSIBM.SYSDUMMY1");
		first.endRun(connection);
		connection.commit();
		first = begin(table);
		var other = open();
		var settings = new MigrationModelExecutionSettings(MigrationModelExecutionSettings.Replacement.AUTO,
				Duration.ofSeconds(1));
		var blocked = assertThrows(IllegalStateException.class, () -> begin(other, settings, table));
		assertTrue(blocked.getMessage().contains("Another sqlapp Transform run"), blocked.getMessage());
		other.rollback();
		first.materialize(connection, table, "SELECT 2 AS \"id\", 'b' AS \"value\" FROM SYSIBM.SYSDUMMY1");
		first.endRun(connection);
		connection.commit();
		var second = begin(other, settings, table);
		second.materialize(other, table, "SELECT 3 AS \"id\", 'c' AS \"value\" FROM SYSIBM.SYSDUMMY1");
		second.endRun(other);
		other.commit();
		assertEquals("c", scalar("SELECT \"value\" FROM " + relation("Order")));
	}

	@Test
	void commandChainBuildsTwiceAndMergesIncrementally(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory)
			throws Exception {
		sql("CREATE TABLE " + relation("RAW") + " (\"id\" INTEGER NOT NULL PRIMARY KEY, \"value\" INTEGER)");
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
		var source = new com.ibm.db2.jcc.DB2SimpleDataSource();
		source.setServerName(DB2.getHost());
		source.setPortNumber(DB2.getMappedPort(50000));
		source.setDatabaseName(DB2.getDatabaseName());
		source.setUser(DB2.getUsername());
		source.setPassword(DB2.getPassword());
		source.setDriverType(4);
		for (int iteration = 0; iteration < 2; iteration++) {
			var command = new dev.sqlapp.data.db.command.migration.model.ExecuteMigrationModelsCommand();
			command.setConfigurationFile(file.toFile());
			command.setDataSource(source);
			command.setCloseDataSource(false);
			command.run();
			assertTrue(command.getResult().isSuccess());
			assertTrue(command.getResult().transactional());
			assertEquals("DB2", command.getResult().evidence().product());
			if (iteration == 0) {
				sql("UPDATE " + relation("RAW") + " SET \"value\" = 20");
				sql("INSERT INTO " + relation("RAW") + " VALUES (2, 30)");
				connection.commit();
			}
		}
		assertEquals(50, ((Number) scalar("SELECT \"value\" FROM " + relation("total"))).intValue());
	}
}
