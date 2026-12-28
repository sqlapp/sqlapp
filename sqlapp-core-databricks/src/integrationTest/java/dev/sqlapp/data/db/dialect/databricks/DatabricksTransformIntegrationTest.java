/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.databricks.model.DatabricksMigrationModelExecutor;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelColumn;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;

/**
 * sqlapp Transform on a live Databricks SQL warehouse. Each test works in a new
 * disposable schema that {@link DatabricksLiveSupport} drops afterwards.
 */
class DatabricksTransformIntegrationTest {
	private Connection connection;
	private String schema;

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

	private String q(String name) {
		return "`" + schema + "`.`" + name + "`";
	}

	private String comment(String name) throws SQLException {
		return (String) scalar("SELECT comment FROM information_schema.tables WHERE table_schema = '" + schema
				+ "' AND table_name = '" + name.toLowerCase() + "'");
	}

	private boolean exists(String name) throws SQLException {
		return count("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = '" + schema
				+ "' AND table_name = '" + name.toLowerCase() + "'") == 1;
	}

	private String type(String table, String column) throws SQLException {
		return (String) scalar("SELECT full_data_type || ':' || is_nullable FROM information_schema.columns WHERE"
				+ " table_schema = '" + schema + "' AND table_name = '" + table.toLowerCase() + "' AND column_name = '"
				+ column + "'");
	}

	private static MigrationModelColumn column(String name, DataType type, Long length, Integer scale,
			boolean notNull) {
		return new MigrationModelColumn(name, type, length, scale, notNull);
	}

	private MigrationModel model(String name, MigrationModel.Materialization kind, List<MigrationModelColumn> columns,
			List<String> keys) {
		return new MigrationModel(name, schema, "SELECT 1 AS x", kind, Map.of(), columns, keys);
	}

	private MigrationModel declared() {
		return model(
				"Typed", MigrationModel.Materialization.TABLE, List.of(column("id", DataType.INT, null, null, true),
						column("v", DataType.VARCHAR, 5L, null, false), column("n", DataType.DECIMAL, 5L, 2, false)),
				List.of("id"));
	}

	private MigrationModel incremental() {
		return model("Fact", MigrationModel.Materialization.INCREMENTAL,
				List.of(column("id", DataType.BIGINT, null, null, true),
						column("part", DataType.BIGINT, null, null, true),
						column("v", DataType.VARCHAR, 10L, null, false)),
				List.of("id", "part"));
	}

	private DatabricksMigrationModelExecutor begin(MigrationModel... models) throws SQLException {
		var executor = (DatabricksMigrationModelExecutor) MigrationModelExecutorResolver.resolve(connection);
		executor.validateModels(connection, List.of(models));
		executor.beginRun(connection, List.of(models), MigrationModelExecutionSettings.DEFAULT);
		return executor;
	}

	private void live(LiveScenario scenario) throws Exception {
		DatabricksLiveSupport.withSchema((opened, dialect, created) -> {
			connection = opened;
			schema = created.getName();
			sql("USE CATALOG `" + created.getCatalogName() + "`");
			sql("CREATE TABLE " + q("raw") + " (id INT NOT NULL, v STRING, n DOUBLE)");
			sql("INSERT INTO " + q("raw") + " VALUES (1, 'one', 1.5), (2, 'two', 2.25)");
			scenario.run();
		});
	}

	@FunctionalInterface
	interface LiveScenario {
		void run() throws Exception;
	}

	@Test
	void buildsViewsAndTablesAndReplacesTheirRows() throws Exception {
		live(() -> {
			var stage = model("Stage", MigrationModel.Materialization.VIEW, List.of(), List.of());
			var plain = model("Plain", MigrationModel.Materialization.TABLE, List.of(), List.of());
			var typed = declared();
			for (int run = 0; run < 2; run++) {
				var executor = begin(stage, plain, typed);
				assertFalse(executor.supportsTransactions());
				executor.materialize(connection, stage, "SELECT id, v, n FROM " + q("raw"));
				executor.materialize(connection, plain, "SELECT id, v FROM " + q("Stage"));
				executor.materialize(connection, typed,
						"SELECT id, v, CAST(n AS DECIMAL(5,2)) AS n FROM " + q("Stage"));
				assertEquals(2 + run, count("SELECT COUNT(*) FROM " + q("Plain")));
				assertEquals(2 + run, count("SELECT COUNT(*) FROM " + q("Typed")));
				if (run == 0) {
					sql("INSERT INTO " + q("raw") + " VALUES (3, 'three', 3)");
					sql("CREATE VIEW " + q("Dependent") + " AS SELECT id FROM " + q("Stage"));
				}
			}
			assertEquals(3, count("SELECT COUNT(*) FROM " + q("Dependent")));
			assertEquals("int:NO", type("Typed", "id"));
			assertEquals("string:YES", type("Typed", "v"));
			assertEquals("decimal(5,2):YES", type("Typed", "n"));
			assertEquals("string:YES", type("Plain", "v"));
			assertEquals("sqlapp-transform:1:T", comment("Typed"));
			assertEquals("sqlapp-transform:1:T", comment("Plain"));
			assertEquals("sqlapp-transform:1:V", comment("Stage"));
			// A view replacement that changes existing columns would break Dependent.
			var changed = begin(stage);
			var failure = assertThrows(IllegalArgumentException.class,
					() -> changed.materialize(connection, stage, "SELECT v FROM " + q("raw")));
			assertTrue(failure.getMessage().contains("nothing was changed"), failure.getMessage());
			assertEquals(3, count("SELECT COUNT(*) FROM " + q("Dependent")));
			begin(stage).materialize(connection, stage, "SELECT id, v, n, 1 AS extra FROM " + q("raw"));
			assertEquals(3, count("SELECT COUNT(*) FROM " + q("Dependent")));
		});
	}

	@Test
	void refusesValuesThatWouldChangeAndKeepsTheRows() throws Exception {
		live(() -> {
			var typed = declared();
			begin(typed).materialize(connection, typed, "SELECT id, v, CAST(n AS DECIMAL(5,2)) AS n FROM " + q("raw"));
			record Case(String sql, String reason) {
			}
			for (var change : List.of(new Case("SELECT 1 AS id, 'x' AS v, 1.234 AS n", "column n"),
					new Case("SELECT 1 AS id, 'x' AS v, 12345.6 AS n", "cannot hold"),
					new Case("SELECT 1 AS id, 'x' AS v, 0.1D + 0.2D AS n", "column n"),
					new Case("SELECT 2.5 AS id, 'x' AS v, 1 AS n", "column id"),
					new Case("SELECT 1.5D AS id, 'x' AS v, 1 AS n", "column id"),
					new Case("SELECT 3000000000 AS id, 'x' AS v, 1 AS n", "cannot hold"),
					new Case("SELECT 1 AS id, 'abcdef' AS v, 1 AS n", "column v"),
					new Case("SELECT CAST(NULL AS INT) AS id, 'x' AS v, 1 AS n", "NULL"),
					new Case("SELECT 1 AS id, 'x' AS v, 1 AS n UNION ALL SELECT 1, 'y', 2", "duplicate primary key"))) {
				var executor = begin(typed);
				var failure = assertThrows(IllegalArgumentException.class,
						() -> executor.materialize(connection, typed, change.sql()), change.sql());
				assertTrue(failure.getMessage().contains(change.reason()), change.sql() + ": " + failure.getMessage());
				assertEquals(2, count("SELECT COUNT(*) FROM " + q("Typed")), change.sql());
			}
			// A failing first build leaves no table behind.
			var fresh = model("Fresh", MigrationModel.Materialization.TABLE,
					List.of(column("id", DataType.INT, null, null, true)), List.of("id"));
			assertThrows(IllegalArgumentException.class,
					() -> begin(fresh).materialize(connection, fresh, "SELECT 2.5 AS id"));
			assertFalse(exists("Fresh"));
			begin(fresh).materialize(connection, fresh, "SELECT 2 AS id");
			assertEquals(2, count("SELECT id FROM " + q("Fresh")));
			// Bound parameters.
			var param = new MigrationModel("Param", schema,
					"SELECT id, v FROM " + q("raw") + " WHERE id >= /*min*/0 AND v <> /*skip*/'x'",
					MigrationModel.Materialization.TABLE, Map.of("min", 2L, "skip", "none"), List.of(), List.of());
			begin(param).materialize(connection, param, param.sql());
			assertEquals(1, count("SELECT COUNT(*) FROM " + q("Param")));
		});
	}

	@Test
	void mergesIncrementalDeltasAndKeepsLineageInTheComment() throws Exception {
		live(() -> {
			var fact = incremental();
			var executor = begin(fact);
			assertFalse(executor.incrementalState(connection, fact).exists());
			executor.materializeIncremental(connection, fact, "SELECT 1 AS id, 1 AS part, 'a' AS v", false,
					"sha256:lineage1");
			assertEquals("sqlapp-transform:1:T:sha256:lineage1", comment("Fact"));
			executor = begin(fact);
			assertEquals("sha256:lineage1", executor.incrementalState(connection, fact).fingerprint());
			executor.materializeIncremental(connection, fact,
					"SELECT 1 AS id, 1 AS part, 'b' AS v UNION ALL SELECT 1, 2, 'c'", true, "sha256:lineage1");
			assertEquals("b", scalar("SELECT v FROM " + q("Fact") + " WHERE part = 1"));
			assertEquals("c", scalar("SELECT v FROM " + q("Fact") + " WHERE part = 2"));
			var duplicate = begin(fact);
			var failure = assertThrows(IllegalArgumentException.class,
					() -> duplicate.materializeIncremental(connection, fact,
							"SELECT 9 AS id, 9 AS part, 'x' AS v UNION ALL SELECT 9, 9, 'y'", true, "sha256:lineage1"));
			assertTrue(failure.getMessage().contains("duplicate primary key"), failure.getMessage());
			assertEquals(2, count("SELECT COUNT(*) FROM " + q("Fact")));
			var changed = begin(fact);
			assertThrows(IllegalArgumentException.class, () -> changed.materializeIncremental(connection, fact,
					"SELECT 1 AS id, 1 AS part, 'x' AS v", true, "sha256:lineage2"));
			// A failed full refresh clears the lineage and keeps the rows.
			var failing = begin(fact);
			assertThrows(IllegalArgumentException.class, () -> failing.materializeIncremental(connection, fact,
					"SELECT 2.5 AS id, 1 AS part, 'x' AS v", false, "sha256:lineage2"));
			assertEquals("sqlapp-transform:1:T", comment("Fact"));
			assertEquals(2, count("SELECT COUNT(*) FROM " + q("Fact")));
			executor = begin(fact);
			executor.materializeIncremental(connection, fact, "SELECT 9 AS id, 9 AS part, 'z' AS v", false,
					"sha256:lineage2");
			assertEquals("sqlapp-transform:1:T:sha256:lineage2", comment("Fact"));
			assertEquals(1, count("SELECT COUNT(*) FROM " + q("Fact")));
		});
	}

	@Test
	void refusesUnmanagedChangedAndUnsupportedOutputs() throws Exception {
		live(() -> {
			var typed = declared();
			sql("CREATE TABLE " + q("Typed") + " (id INT NOT NULL, v STRING, n DECIMAL(5,2))");
			var unmanaged = assertThrows(IllegalArgumentException.class, () -> begin(typed));
			assertTrue(unmanaged.getMessage().contains("not managed"), unmanaged.getMessage());
			sql("DROP TABLE " + q("Typed"));
			begin(typed).materialize(connection, typed, "SELECT id, v, CAST(n AS DECIMAL(5,2)) AS n FROM " + q("raw"));
			var wider = model("Typed", MigrationModel.Materialization.TABLE,
					List.of(column("id", DataType.INT, null, null, true),
							column("v", DataType.VARCHAR, 5L, null, false),
							column("n", DataType.DECIMAL, 6L, 2, false)),
					List.of("id"));
			assertTrue(assertThrows(IllegalArgumentException.class, () -> begin(wider)).getMessage()
					.contains("rebuildStructure"));
			var asView = model("Typed", MigrationModel.Materialization.VIEW, List.of(), List.of());
			assertTrue(assertThrows(IllegalArgumentException.class, () -> begin(asView)).getMessage()
					.contains("rebuildStructure"));
			var plain = model("Plain", MigrationModel.Materialization.TABLE, List.of(), List.of());
			begin(plain).materialize(connection, plain, "SELECT id FROM " + q("raw"));
			var widened = begin(plain);
			assertTrue(assertThrows(IllegalArgumentException.class,
					() -> widened.materialize(connection, plain, "SELECT id, v FROM " + q("raw"))).getMessage()
					.contains("rebuildStructure"));
			sql("ALTER TABLE " + q("Plain") + " ADD COLUMN extra INT");
			assertTrue(assertThrows(IllegalArgumentException.class,
					() -> begin(plain).materialize(connection, plain, "SELECT id FROM " + q("raw"))).getMessage()
					.contains("rebuildStructure"));
			var parameters = new MigrationModel("PView", schema, "SELECT /*min*/1 AS id",
					MigrationModel.Materialization.VIEW, Map.of("min", 1));
			assertThrows(IllegalArgumentException.class, () -> begin(parameters));
			assertEquals(2, count("SELECT COUNT(*) FROM " + q("Typed")));
			assertEquals(2, count("SELECT COUNT(*) FROM " + q("Plain")));
		});
	}
}
