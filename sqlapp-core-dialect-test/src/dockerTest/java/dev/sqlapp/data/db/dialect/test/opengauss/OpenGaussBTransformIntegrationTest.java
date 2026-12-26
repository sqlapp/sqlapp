/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.opengauss;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussB;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelColumn;
import dev.sqlapp.jdbc.transform.MigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;

/**
 * sqlapp Transform in a MySQL-compatible ({@code B}) openGauss database. Model
 * SQL is written in dolphin's MySQL syntax: {@code "x"} is a string and
 * {@code ||} a logical OR, and the run must not change that. Skipped on a
 * server without dolphin.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OpenGaussBTransformIntegrationTest {
	private static final String MARKER = "sqlapp-opengauss-transform:1";
	private final OpenGaussTestDatabase database = new OpenGaussTestDatabase();
	private Connection connection;
	private String schema;

	@BeforeAll
	void start() throws Exception {
		database.start();
	}

	@AfterAll
	void stop() {
		database.stop();
	}

	@BeforeEach
	void connect() throws Exception {
		schema = null;
		connection = database.connect(OpenGaussTestDatabase.B_DATABASE, "");
		Assumptions.assumeTrue(scalarLong("SELECT count(*) FROM pg_catalog.pg_extension WHERE extname = 'dolphin'") > 0,
				"the server has no dolphin extension");
		connection.setAutoCommit(false);
		// Lower case: dolphin lower-cases a backquoted schema for some objects.
		schema = "model_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
	}

	@AfterEach
	void close() throws Exception {
		if (connection == null) {
			return;
		}
		if (schema == null) {
			// the server has no dolphin
			connection.close();
			connection = null;
			return;
		}
		try {
			if (!connection.getAutoCommit()) {
				connection.rollback();
				connection.setAutoCommit(true);
			}
			try (var statement = connection.createStatement()) {
				statement.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
			}
		} finally {
			connection.close();
		}
	}

	private MigrationModel model(final String name, final MigrationModel.Materialization kind,
			final List<MigrationModelColumn> columns, final List<String> keys) {
		return new MigrationModel(name, schema, "SELECT 1", kind, Map.of(), columns, keys);
	}

	private MigrationModelExecutor begin(final MigrationModel... models) throws SQLException {
		var executor = MigrationModelExecutorResolver.resolve(connection);
		executor.validateModels(connection, List.of(models));
		executor.beginRun(connection, List.of(models), MigrationModelExecutionSettings.DEFAULT);
		return executor;
	}

	private void finish(final MigrationModelExecutor executor) throws SQLException {
		executor.endRun(connection);
		connection.commit();
	}

	private Object scalar(final String sql) throws SQLException {
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
			assertTrue(rows.next(), sql);
			return rows.getObject(1);
		}
	}

	private long scalarLong(final String sql) throws SQLException {
		return ((Number) scalar(sql)).longValue();
	}

	private String settings() throws SQLException {
		return scalar("SELECT pg_catalog.current_setting('dolphin.sql_mode')") + " / "
				+ scalar("SELECT pg_catalog.current_setting('application_name')");
	}

	@Test
	void buildsTablesAndViewsFromMySqlModelSqlAndKeepsTheSessionSettings() throws Exception {
		assertInstanceOf(OpenGaussB.class, DialectResolver.getInstance().getDialect(connection));
		final String before = settings();
		var table = model("Order", MigrationModel.Materialization.TABLE, List.of(), List.of());
		var executor = begin(table);
		executor.materialize(connection, table, "SELECT 1 AS id, \"x\" AS label, (0 || 1) AS flag");
		finish(executor);
		final String relation = schema + ".`Order`";
		assertEquals("x", scalar("SELECT label FROM " + relation));
		// || is a logical OR in model SQL.
		assertEquals(1L, scalarLong("SELECT count(*) FROM " + relation + " WHERE flag"));
		assertTrue(String.valueOf(scalar("SELECT pg_catalog.obj_description('" + relation + "'::regclass, 'pg_class')"))
				.startsWith(MARKER), relation);
		assertEquals(before, settings());

		// The next run replaces the rows of the managed table.
		executor = begin(table);
		executor.materialize(connection, table, "SELECT 2 AS id, \"y\" AS label, (0 || 0) AS flag");
		finish(executor);
		assertEquals(1L, scalarLong("SELECT count(*) FROM " + relation));
		assertEquals("y", scalar("SELECT label FROM " + relation));
		assertEquals(0L, scalarLong("SELECT count(*) FROM " + relation + " WHERE flag"));

		var view = model("Report", MigrationModel.Materialization.VIEW, List.of(), List.of());
		executor = begin(view);
		executor.materialize(connection, view, "SELECT concat(label, \"!\") AS shout FROM " + relation);
		finish(executor);
		assertEquals("y!", scalar("SELECT shout FROM " + schema + ".`Report`"));
		executor = begin(view);
		executor.materialize(connection, view, "SELECT concat(label, \"?\") AS shout FROM " + relation);
		finish(executor);
		assertEquals("y?", scalar("SELECT shout FROM " + schema + ".`Report`"));
		assertEquals(before, settings());
	}

	@Test
	void rebuildsAChangedTableWhenAsked() throws Exception {
		var table = model("Order", MigrationModel.Materialization.TABLE, List.of(), List.of());
		var executor = begin(table);
		executor.materialize(connection, table, "SELECT 1 AS id");
		finish(executor);
		final var refusing = begin(table);
		var refused = assertThrows(IllegalArgumentException.class,
				() -> refusing.materialize(connection, table, "SELECT 2 AS id, \"x\" AS extra"));
		assertTrue(refused.getMessage().contains("rebuildStructure"), refused.getMessage());
		connection.rollback();
		var rebuild = MigrationModelExecutorResolver.resolve(connection);
		var settings = new MigrationModelExecutionSettings(MigrationModelExecutionSettings.Replacement.AUTO, null, true);
		rebuild.validateModels(connection, List.of(table));
		rebuild.beginRun(connection, List.of(table), settings);
		rebuild.materialize(connection, table, "SELECT 2 AS id, \"x\" AS extra");
		finish(rebuild);
		assertEquals("x", scalar("SELECT extra FROM " + schema + ".`Order` WHERE id = 2"));
	}

	@Test
	void mergesIncrementalModelsWithDeclaredMySqlTypes() throws Exception {
		var model = model("Fact", MigrationModel.Materialization.INCREMENTAL,
				List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
						new MigrationModelColumn("label", DataType.VARCHAR, 10L, null, false),
						new MigrationModelColumn("flag", DataType.BOOLEAN, null, null, false),
						new MigrationModelColumn("at", DataType.TIMESTAMP, null, null, false)),
				List.of("id"));
		var executor = begin(model);
		assertFalse(executor.incrementalState(connection, model).exists());
		executor.materializeIncremental(connection, model,
				"SELECT 1 AS id, \"a\" AS label, true AS flag, CAST('2026-01-02 03:04:05' AS datetime) AS at"
						+ " UNION ALL SELECT 2, \"b\", false, NULL",
				false, "f1");
		finish(executor);
		final String relation = schema + ".`Fact`";
		assertEquals(2L, scalarLong("SELECT count(*) FROM " + relation));
		// A boolean constant of the model query keeps its value in the stage.
		assertEquals(1L, scalarLong("SELECT count(*) FROM " + relation + " WHERE id = 1 AND flag"));

		executor = begin(model);
		var state = executor.incrementalState(connection, model);
		assertTrue(state.exists());
		executor.materializeIncremental(connection, model,
				"SELECT 2 AS id, \"B\" AS label, true AS flag, NULL AS at UNION ALL SELECT 3, \"c\", false, NULL", true,
				state.fingerprint());
		finish(executor);
		assertEquals(3L, scalarLong("SELECT count(*) FROM " + relation));
		assertEquals("B", scalar("SELECT label FROM " + relation + " WHERE id = 2"));
		assertEquals(1L, scalarLong("SELECT count(*) FROM " + relation + " WHERE id = 2 AND flag"));
		assertEquals("a", scalar("SELECT label FROM " + relation + " WHERE id = 1"));

		// The same declared model builds again without asking for a rebuild.
		executor = begin(model);
		executor.materializeIncremental(connection, model, "SELECT 4 AS id, \"d\" AS label, false AS flag, NULL AS at",
				false, "f2");
		finish(executor);
		assertEquals(1L, scalarLong("SELECT count(*) FROM " + relation));
	}
}
