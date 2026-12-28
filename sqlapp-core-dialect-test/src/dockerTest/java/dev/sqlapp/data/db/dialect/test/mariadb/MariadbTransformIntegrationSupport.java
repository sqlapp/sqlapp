/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.mariadb;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.mariadb.MariaDBContainer;
import dev.sqlapp.data.db.command.migration.model.MigrationModelRunner;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.test.MySqlFamilyTransformIntegrationSupport;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModel.Materialization;
import dev.sqlapp.data.schemas.migration.MigrationModelColumn;
import dev.sqlapp.data.schemas.migration.MigrationModelPlan;
import dev.sqlapp.data.schemas.migration.MigrationModelSource;
import dev.sqlapp.data.schemas.migration.MigrationTransformPlan;
import dev.sqlapp.data.schemas.migration.MigrationTreeStep;
import dev.sqlapp.data.schemas.migration.MigrationTreeStep.TableName;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings.Replacement;
import dev.sqlapp.jdbc.transform.MigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;

/**
 * Each class owns a disposable MariaDB; no external connection settings are
 * read.
 */
abstract class MariadbTransformIntegrationSupport extends MySqlFamilyTransformIntegrationSupport {
	private MariaDBContainer mariadb;

	abstract String image();

	@BeforeAll
	void start() {
		mariadb = ReusableTestcontainers.configure(new MariaDBContainer(image()).withCommand(
				"--character-set-server=utf8mb4", "--collation-server=utf8mb4_nopad_bin", "--default-time-zone=+00:00",
				"--lower-case-table-names=" + lowerCaseTableNames(),
				"--sql-mode=STRICT_TRANS_TABLES,NO_ZERO_DATE,NO_ZERO_IN_DATE,ERROR_FOR_DIVISION_BY_ZERO,NO_ENGINE_SUBSTITUTION")
				.withUrlParam("connectionTimeZone", "UTC").withUrlParam("forceConnectionTimeZoneToSession", "true")
				.withUrlParam("useServerPrepStmts", "true"));
		ReusableTestcontainers.start(mariadb);
		try (var connection = connection()) {
			System.out.println("Transform test server: " + connection.getMetaData().getDatabaseProductVersion());
		} catch (SQLException failure) {
			throw new IllegalStateException(failure);
		}
	}

	@AfterAll
	void stop() {
		if (mariadb != null)
			ReusableTestcontainers.stop(mariadb);
	}

	@Override
	protected Connection connection() throws SQLException {
		return mariadb.createConnection("");
	}

	@Override
	protected javax.sql.DataSource dataSource() throws SQLException {
		var source = new org.mariadb.jdbc.MariaDbDataSource();
		source.setUrl(mariadb.getJdbcUrl());
		source.setUser(mariadb.getUsername());
		source.setPassword(mariadb.getPassword());
		return source;
	}

	@Test
	void distinguishesSqlNullDefaultsFromLiteralNullAndRejectsTemporalTables() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = model("default_output", Materialization.TABLE);
			executor.materialize(connection, model, model.sql());
			executor.materialize(connection, model, "SELECT 2 AS id, NULL AS label");
			assertEquals(2, integer(connection, "SELECT id FROM default_output"));
			sql(connection, "ALTER TABLE default_output ALTER COLUMN label SET DEFAULT 'NULL'");
			assertThrows(IllegalArgumentException.class, () -> executor.validateModels(connection, List.of(model)));
			var temporal = model("temporal_output", Materialization.TABLE);
			executor.materialize(connection, temporal, temporal.sql());
			sql(connection, "ALTER TABLE temporal_output ADD SYSTEM VERSIONING");
			assertThrows(IllegalArgumentException.class, () -> executor.validateModels(connection, List.of(temporal)));
		}
	}

	@Test
	void floatInferencePreservesNativeValuesAndUnsafeModesFailBeforeCreatingOutput() throws Exception {
		try (var connection = connection()) {
			sql(connection, "CREATE TABLE float_input(v FLOAT) ENGINE=InnoDB");
			sql(connection, "INSERT INTO float_input VALUES(0.1),(1.5)");
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = new MigrationModel("float_output", "SELECT v FROM float_input", Materialization.TABLE);
			executor.materialize(connection, model, model.sql());
			assertEquals(2, integer(connection, "SELECT COUNT(*) FROM float_output o JOIN float_input i ON o.v=i.v"));
			sql(connection, "SET SESSION sql_mode=CONCAT(@@sql_mode,',EMPTY_STRING_IS_NULL')");
			var unsafe = new MigrationModel("unsafe_mode_output", "SELECT '' AS value", Materialization.TABLE);
			assertThrows(IllegalArgumentException.class, () -> executor.materialize(connection, unsafe, unsafe.sql()));
			assertEquals(0, integer(connection,
					"SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='unsafe_mode_output'"));
		}
	}

	private static final MigrationModelExecutionSettings REBUILD = new MigrationModelExecutionSettings(
			Replacement.AUTO, null, true);

	@FunctionalInterface
	private interface RunWork {
		void run(MigrationModelExecutor executor) throws Exception;
	}

	private MigrationModelExecutor runWithSettings(Connection connection, List<MigrationModel> models,
			MigrationModelExecutionSettings settings, RunWork work) throws Exception {
		var executor = MigrationModelExecutorResolver.resolve(connection);
		executor.reviewModels(connection, models, settings);
		executor.beginRun(connection, models, settings);
		try {
			work.run(executor);
		} finally {
			executor.endRun(connection);
		}
		return executor;
	}

	private void buildAll(Connection connection, MigrationModelExecutor executor, List<MigrationModel> models)
			throws Exception {
		for (var model : models)
			if (model.isIncremental())
				executor.materializeIncremental(connection, model, model.sql(), false, "lineage");
			else
				executor.materialize(connection, model, model.sql());
	}

	@Test
	void executionControlBoundsTimeoutsAcquiresAdvisoryLocksAndRestoresSession() throws Exception {
		var model = model("lock_control_output", Materialization.TABLE);
		var settings = new MigrationModelExecutionSettings(Replacement.DELETE, Duration.ofSeconds(1), false);
		try (var first = connection(); var second = connection()) {
			int initialInnoDbTimeout = integer(first, "SELECT @@session.innodb_lock_wait_timeout");
			int initialLockWaitTimeout = integer(first, "SELECT @@session.lock_wait_timeout");
			var firstExecutor = MigrationModelExecutorResolver.resolve(first);
			firstExecutor.beginRun(first, List.of(model), settings);
			try {
				assertEquals(1, integer(first, "SELECT @@session.innodb_lock_wait_timeout"));
				assertEquals(1, integer(first, "SELECT @@session.lock_wait_timeout"));
				var secondExecutor = MigrationModelExecutorResolver.resolve(second);
				assertThrows(SQLTimeoutException.class,
						() -> secondExecutor.beginRun(second, List.of(model), settings));
				firstExecutor.materialize(first, model, model.sql());
			} finally {
				firstExecutor.endRun(first);
			}
			assertEquals(initialInnoDbTimeout, integer(first, "SELECT @@session.innodb_lock_wait_timeout"));
			assertEquals(initialLockWaitTimeout, integer(first, "SELECT @@session.lock_wait_timeout"));
			var plan = MigrationTransformPlan.of(MigrationModelPlan.of(List.of(model), List.of()));
			var options = new MigrationModelRunner.Options(false, List.of(), settings, null);
			var result = MigrationModelRunner.run(second, plan, options);
			assertTrue(result.isSuccess());
			var thirdExecutor = MigrationModelExecutorResolver.resolve(first);
			thirdExecutor.beginRun(first, List.of(model), settings);
			thirdExecutor.endRun(first);
		}
	}

	@Test
	void rebuildsColumnsWithSelectedNestedViewsAndReportsLosses() throws Exception {
		try (var connection = connection()) {
			var initial = new MigrationModel("rebuild_orders", null, "SELECT 1 AS id, 'one' AS label",
					Materialization.TABLE, Map.of(),
					List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
							new MigrationModelColumn("label", DataType.VARCHAR, 8L, null, false)),
					List.of("id"));
			var child = new MigrationModel("rebuild_child", "SELECT id, label FROM rebuild_orders",
					Materialization.VIEW);
			var nested = new MigrationModel("rebuild_nested", "SELECT id, label FROM rebuild_child",
					Materialization.VIEW);
			var initialModels = List.of(initial, child, nested);
			runWithSettings(connection, initialModels, MigrationModelExecutionSettings.DEFAULT,
					e -> buildAll(connection, e, initialModels));
			sql(connection, "CREATE INDEX idx_rebuild_label ON rebuild_orders(label)");
			sql(connection, "ALTER TABLE rebuild_orders ADD CONSTRAINT chk_rebuild_id CHECK (id > 0)");
			sql(connection,
					"ALTER TABLE rebuild_orders MODIFY COLUMN label VARCHAR(8) CHARACTER SET utf8mb4 COLLATE utf8mb4_nopad_bin NULL COMMENT 'kept until rebuild'");

			var widened = new MigrationModel("rebuild_orders", null, "SELECT 1 AS id, 'longer_value' AS label",
					Materialization.TABLE, Map.of(),
					List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
							new MigrationModelColumn("label", DataType.VARCHAR, 24L, null, false)),
					List.of("id"));
			var changedModels = List.of(widened, child, nested);
			assertThrows(IllegalArgumentException.class, () -> runWithSettings(connection, changedModels,
					MigrationModelExecutionSettings.DEFAULT, e -> buildAll(connection, e, changedModels)));
			String review = String.join("\n",
					MigrationModelExecutorResolver.resolve(connection).reviewModels(connection, changedModels, REBUILD));
			assertTrue(review.contains("rebuild_child"), review);
			assertTrue(review.contains("rebuild_nested"), review);
			assertTrue(review.contains("idx_rebuild_label"), review);
			assertTrue(review.contains("chk_rebuild_id"), review);
			assertTrue(review.contains("column comment on label"), review);
			assertEquals(1, integer(connection,
					"SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='rebuild_orders' AND INDEX_NAME='idx_rebuild_label'"));

			var executor = runWithSettings(connection, changedModels, REBUILD,
					e -> buildAll(connection, e, changedModels));
			assertNotNull(executor.buildNote(widened));
			assertTrue(executor.buildNote(widened).contains("idx_rebuild_label"));
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT label FROM rebuild_nested")) {
				assertTrue(rows.next());
				assertEquals("longer_value", rows.getString(1));
			}
		}
	}

	@Test
	void rebuildRefusesUnselectedExternalAndOutOfOrderViewsAndIncomingFks() throws Exception {
		try (var connection = connection()) {
			var initial = new MigrationModel("refuse_base", null, "SELECT 1 AS id, 'a' AS label",
					Materialization.TABLE, Map.of(),
					List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
							new MigrationModelColumn("label", DataType.VARCHAR, 8L, null, false)),
					List.of("id"));
			var child = new MigrationModel("refuse_child", "SELECT id, label FROM refuse_base", Materialization.VIEW);
			runWithSettings(connection, List.of(initial, child), MigrationModelExecutionSettings.DEFAULT,
					e -> buildAll(connection, e, List.of(initial, child)));

			var changed = new MigrationModel("refuse_base", null, "SELECT 1 AS id, 'ab' AS label",
					Materialization.TABLE, Map.of(),
					List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
							new MigrationModelColumn("label", DataType.VARCHAR, 16L, null, false)),
					List.of("id"));
			assertThrows(IllegalArgumentException.class, () -> MigrationModelExecutorResolver.resolve(connection)
					.reviewModels(connection, List.of(changed), REBUILD));
			assertThrows(IllegalArgumentException.class, () -> MigrationModelExecutorResolver.resolve(connection)
					.reviewModels(connection, List.of(child, changed), REBUILD));
			sql(connection, "CREATE VIEW refuse_external AS SELECT id FROM refuse_base");
			try {
				assertThrows(IllegalArgumentException.class, () -> MigrationModelExecutorResolver.resolve(connection)
						.reviewModels(connection, List.of(changed, child), REBUILD));
			} finally {
				sql(connection, "DROP VIEW refuse_external");
			}
			sql(connection,
					"CREATE TABLE refuse_fk_child(id INT, CONSTRAINT fk_refuse_base FOREIGN KEY(id) REFERENCES refuse_base(id)) ENGINE=InnoDB");
			try {
				assertThrows(IllegalArgumentException.class, () -> MigrationModelExecutorResolver.resolve(connection)
						.reviewModels(connection, List.of(changed, child), REBUILD));
			} finally {
				sql(connection, "DROP TABLE refuse_fk_child");
			}
			assertEquals(1, integer(connection, "SELECT id FROM refuse_child"));
		}
	}

	@Test
	void rebuildSupportsKindChangesViewColumnChangesInferredTablesAndIncrementalFullRefresh() throws Exception {
		try (var connection = connection()) {
			var asTable = new MigrationModel("kind_node", null, "SELECT 1 AS id, 'one' AS label",
					Materialization.INCREMENTAL, Map.of(),
					List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
							new MigrationModelColumn("label", DataType.VARCHAR, 8L, null, false)),
					List.of("id"));
			var child = new MigrationModel("kind_child", "SELECT id FROM kind_node", Materialization.VIEW);
			runWithSettings(connection, List.of(asTable, child), MigrationModelExecutionSettings.DEFAULT,
					e -> buildAll(connection, e, List.of(asTable, child)));
			var widenedInc = new MigrationModel("kind_node", null, "SELECT 1 AS id, 'longer' AS label",
					Materialization.INCREMENTAL, Map.of(),
					List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
							new MigrationModelColumn("label", DataType.VARCHAR, 16L, null, false)),
					List.of("id"));
			assertThrows(IllegalArgumentException.class,
					() -> runWithSettings(connection, List.of(widenedInc, child), REBUILD,
							e -> e.materializeIncremental(connection, widenedInc, widenedInc.sql(), true, "lineage")));
			runWithSettings(connection, List.of(widenedInc, child), REBUILD,
					e -> buildAll(connection, e, List.of(widenedInc, child)));
			assertEquals(1, integer(connection, "SELECT id FROM kind_child"));

			var asView = new MigrationModel("kind_node", "SELECT 2 AS id", Materialization.VIEW);
			runWithSettings(connection, List.of(asView, child), REBUILD,
					e -> buildAll(connection, e, List.of(asView, child)));
			assertEquals(2, integer(connection, "SELECT id FROM kind_child"));

			var viewWithExtra = new MigrationModel("kind_node", "SELECT 3 AS id, 'extra' AS note",
					Materialization.VIEW);
			runWithSettings(connection, List.of(viewWithExtra, child), REBUILD,
					e -> buildAll(connection, e, List.of(viewWithExtra, child)));
			assertEquals(3, integer(connection, "SELECT id FROM kind_child"));

			var inferredTable = new MigrationModel("kind_node", "SELECT 4 AS id, CAST(5 AS SIGNED) AS extra",
					Materialization.TABLE);
			runWithSettings(connection, List.of(inferredTable, child), REBUILD,
					e -> buildAll(connection, e, List.of(inferredTable, child)));
			assertEquals(4, integer(connection, "SELECT id FROM kind_child"));
			var badStage = new MigrationModel("kind_node", null, "SELECT NULL AS id, 'bad' AS label",
					Materialization.TABLE, Map.of(),
					List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
							new MigrationModelColumn("label", DataType.VARCHAR, 16L, null, false)),
					List.of("id"));
			assertThrows(Exception.class, () -> runWithSettings(connection, List.of(badStage, child), REBUILD,
					e -> e.materialize(connection, badStage, badStage.sql())));
			assertEquals(4, integer(connection, "SELECT id FROM kind_child"));
		}
	}

	@Test
	void treeStepRunsBetweenModelsReplacesChildrenFirstAndRollsBackStepFailure() throws Exception {
		try (var connection = connection()) {
			String db = connection.getCatalog();
			sql(connection, "CREATE TABLE tree_raw(id INT PRIMARY KEY, val INT) ENGINE=InnoDB");
			sql(connection, "INSERT INTO tree_raw VALUES (1,10),(2,20)");
			sql(connection, "CREATE TABLE tree_orders(id INT PRIMARY KEY, total INT) ENGINE=InnoDB");
			sql(connection,
					"CREATE TABLE tree_order_lines(order_id INT NOT NULL, line_no INT NOT NULL, amount INT NOT NULL,"
							+ " PRIMARY KEY(order_id, line_no),"
							+ " CONSTRAINT fk_tree_lines_order FOREIGN KEY(order_id) REFERENCES tree_orders(id)) ENGINE=InnoDB");
			var executor = MigrationModelExecutorResolver.resolve(connection);
			assertTrue(executor.supportsTreeSteps());

			java.util.function.BiFunction<MigrationTreeStep.Replacement, Integer, MigrationTransformPlan> buildPlan = (
					mode, failAt) -> {
				var step = new MigrationTreeStep("tree_explode", "1", List.of("tree_input"),
						List.of(TableName.of(db, "tree_orders"), TableName.of(db, "tree_order_lines")), mode,
						List.of(), (session, context) -> {
							var orders = context.table("tree_orders");
							var lines = context.table("tree_order_lines");
							try (var statement = context.connection().createStatement();
									var rows = statement.executeQuery(
											"SELECT id, val FROM " + context.relation("tree_input") + " ORDER BY id")) {
								while (rows.next()) {
									int id = rows.getInt(1), val = rows.getInt(2);
									if (id == failAt)
										throw new IllegalStateException("business failure at " + id);
									var order = session.newRow(orders);
									order.put("id", id);
									order.put("total", val * 2);
									order.insert();
									for (int line = 1; line <= 2; line++) {
										var child = session.newRow(lines);
										child.put("order_id", id);
										child.put("line_no", line);
										child.put("amount", val);
										child.insert();
									}
								}
							}
						});
				var models = MigrationModelPlan.of(
						List.of(new MigrationModel("tree_input", db, "SELECT id, val FROM tree_raw",
								Materialization.VIEW, Map.of()),
								new MigrationModel("tree_summary", db,
										"SELECT CAST(SUM(amount) AS SIGNED) AS total_amount FROM /*$source('tree_lines')*/x",
										Materialization.TABLE, Map.of())),
						List.of(MigrationModelSource.table("tree_lines", db, "tree_order_lines")));
				return MigrationTransformPlan.of(models, List.of(step));
			};

			var replacePlan = buildPlan.apply(MigrationTreeStep.Replacement.REPLACE, -1);
			assertEquals(List.of("tree_input", "tree_explode", "tree_summary"),
					replacePlan.nodes().stream().map(MigrationTransformPlan.Node::name).toList());
			for (int run = 0; run < 2; run++) {
				var result = MigrationModelRunner.run(connection, replacePlan, MigrationModelRunner.Options.DEFAULT);
				assertTrue(result.isSuccess(), result.failures().toString());
				assertTrue(result.models().get(1).isTreeStep());
				assertNotNull(result.models().get(1).tree());
				assertEquals(2, integer(connection, "SELECT COUNT(*) FROM tree_orders"));
				assertEquals(4, integer(connection, "SELECT COUNT(*) FROM tree_order_lines"));
				assertEquals(60, integer(connection, "SELECT total_amount FROM tree_summary"));
			}

			sql(connection, "UPDATE tree_raw SET val = val + 5");
			var failed = MigrationModelRunner.run(connection, buildPlan.apply(MigrationTreeStep.Replacement.REPLACE, 2),
					MigrationModelRunner.Options.DEFAULT);
			assertFalse(failed.isSuccess());
			assertEquals(MigrationModelRunner.Status.FAILED, failed.models().get(1).status());
			assertEquals(MigrationModelRunner.Status.SKIPPED, failed.models().get(2).status());
			assertEquals(20, integer(connection, "SELECT total FROM tree_orders WHERE id = 1"));
			assertEquals(4, integer(connection, "SELECT COUNT(*) FROM tree_order_lines"));
			assertTrue(connection.getAutoCommit());

			sql(connection, "DELETE FROM tree_raw");
			sql(connection, "INSERT INTO tree_raw VALUES (3,30)");
			var appended = MigrationModelRunner.run(connection,
					buildPlan.apply(MigrationTreeStep.Replacement.APPEND, -1), MigrationModelRunner.Options.DEFAULT);
			assertTrue(appended.isSuccess(), appended.failures().toString());
			assertEquals(3, integer(connection, "SELECT COUNT(*) FROM tree_orders"));
			assertEquals(6, integer(connection, "SELECT COUNT(*) FROM tree_order_lines"));
			assertEquals(120, integer(connection, "SELECT total_amount FROM tree_summary"));
		}
	}

	@Test
	void treeStepRefusesExternalFksTriggersNonInnoDbAndCyclesBeforeMutation() throws Exception {
		try (var connection = connection()) {
			String db = connection.getCatalog();
			sql(connection, "CREATE TABLE guard_parent(id INT PRIMARY KEY) ENGINE=InnoDB");
			sql(connection, "INSERT INTO guard_parent VALUES (1)");
			sql(connection, "CREATE TABLE guard_myisam(id INT PRIMARY KEY) ENGINE=MyISAM");
			sql(connection, "CREATE TABLE guard_ext_child(id INT PRIMARY KEY, parent_id INT,"
					+ " CONSTRAINT fk_guard_ext FOREIGN KEY(parent_id) REFERENCES guard_parent(id)) ENGINE=InnoDB");

			java.util.function.Function<List<TableName>, MigrationTransformPlan> stepOnlyPlan = writes -> {
				var step = new MigrationTreeStep("guard_step", "1", List.of(), writes,
						MigrationTreeStep.Replacement.REPLACE, List.of(), (session, context) -> {
						});
				return MigrationTransformPlan.of(MigrationModelPlan.of(List.of(), List.of()), List.of(step));
			};

			assertThrows(IllegalArgumentException.class, () -> MigrationModelRunner.run(connection,
					stepOnlyPlan.apply(List.of(TableName.of(db, "guard_parent"))),
					MigrationModelRunner.Options.DEFAULT));
			sql(connection, "DROP TABLE guard_ext_child");

			sql(connection,
					"CREATE TRIGGER trg_guard_parent AFTER DELETE ON guard_parent FOR EACH ROW SET @sqlapp_trg=1");
			assertThrows(IllegalArgumentException.class, () -> MigrationModelRunner.run(connection,
					stepOnlyPlan.apply(List.of(TableName.of(db, "guard_parent"))),
					MigrationModelRunner.Options.DEFAULT));
			sql(connection, "DROP TRIGGER trg_guard_parent");

			assertThrows(IllegalArgumentException.class, () -> MigrationModelRunner.run(connection,
					stepOnlyPlan.apply(List.of(TableName.of(db, "guard_myisam"))),
					MigrationModelRunner.Options.DEFAULT));

			sql(connection, "CREATE TABLE guard_cyc_a(id INT PRIMARY KEY, b_id INT) ENGINE=InnoDB");
			sql(connection, "CREATE TABLE guard_cyc_b(id INT PRIMARY KEY, a_id INT,"
					+ " CONSTRAINT fk_cyc_ba FOREIGN KEY(a_id) REFERENCES guard_cyc_a(id)) ENGINE=InnoDB");
			sql(connection,
					"ALTER TABLE guard_cyc_a ADD CONSTRAINT fk_cyc_ab FOREIGN KEY(b_id) REFERENCES guard_cyc_b(id)");
			assertThrows(IllegalArgumentException.class, () -> MigrationModelRunner.run(connection,
					stepOnlyPlan.apply(List.of(TableName.of(db, "guard_cyc_a"), TableName.of(db, "guard_cyc_b"))),
					MigrationModelRunner.Options.DEFAULT));

			assertEquals(1, integer(connection, "SELECT COUNT(*) FROM guard_parent"));
		}
	}
}
