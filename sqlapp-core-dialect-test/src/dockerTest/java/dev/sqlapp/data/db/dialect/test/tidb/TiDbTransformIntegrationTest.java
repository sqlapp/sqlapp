/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.tidb;

import java.sql.Connection;
import java.sql.SQLException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.test.MySqlFamilyTransformIntegrationSupport;
import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;

class TiDbTransformIntegrationTest extends MySqlFamilyTransformIntegrationSupport {
	private String database;
	@BeforeAll
	void startTiDb() throws Exception { database = TiDbTestServer.createDatabase("ti_transform_"); }
	@AfterAll
	void stopTiDb() throws Exception { TiDbTestServer.dropDatabase(database); }
	@Override
	protected int lowerCaseTableNames() { return 0; }
	@Override
	protected Connection connection() throws SQLException {
		return TiDbTestServer.connect(database, "connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true");
	}
	@Override
	protected javax.sql.DataSource dataSource() {
		return RowPurgeDockerScenarios.dataSource(this::connection);
	}

	@Test
	void executionControlCoordinatesRunsAndRestoresTimeoutsAfterContention() throws Exception {
		try (var first = connection(); var second = connection()) {
			checkRunCoordination(first, second, "controlled_output");
		}
	}

	@Test
	void executionControlCoordinatesDifferentSqlNodes() throws Exception {
		org.junit.jupiter.api.Assumptions.assumeTrue(TiDbTestServer.distributed());
		try (var first = connection(); var second = TiDbTestServer.secondaryConnection(database)) {
			sql(second, "SET SESSION time_zone='+00:00'");
			checkRunCoordination(first, second, "cluster_controlled_output");
		}
	}

	private void checkRunCoordination(Connection first, Connection second, String name) throws Exception {
		var settings = new dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings(
				dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings.Replacement.DELETE,
				java.time.Duration.ofSeconds(1), false);
		var model = model(name, dev.sqlapp.data.schemas.migration.MigrationModel.Materialization.TABLE);
		int firstTimeout = integer(first, "SELECT @@session.innodb_lock_wait_timeout");
		int secondTimeout = integer(second, "SELECT @@session.innodb_lock_wait_timeout");
		var firstExecutor = dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver.resolve(first);
		var secondExecutor = dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver.resolve(second);
		firstExecutor.beginRun(first, java.util.List.of(model), settings);
		try {
			org.junit.jupiter.api.Assertions.assertEquals(1, integer(first, "SELECT @@session.innodb_lock_wait_timeout"));
			org.junit.jupiter.api.Assertions.assertThrows(java.sql.SQLTimeoutException.class,
					() -> secondExecutor.beginRun(second, java.util.List.of(model), settings));
			org.junit.jupiter.api.Assertions.assertEquals(secondTimeout,
					integer(second, "SELECT @@session.innodb_lock_wait_timeout"));
			firstExecutor.materialize(first, model, model.sql());
		} finally {
			firstExecutor.endRun(first);
		}
		org.junit.jupiter.api.Assertions.assertEquals(firstTimeout,
				integer(first, "SELECT @@session.innodb_lock_wait_timeout"));
		secondExecutor.beginRun(second, java.util.List.of(model), settings);
		try {
			secondExecutor.materialize(second, model, "SELECT 2 AS id, 'second' AS label");
		} finally {
			secondExecutor.endRun(second);
		}
		org.junit.jupiter.api.Assertions.assertEquals(2, integer(first, "SELECT id FROM " + name));
		org.junit.jupiter.api.Assertions.assertEquals(secondTimeout,
				integer(second, "SELECT @@session.innodb_lock_wait_timeout"));
	}

	@Test
	void optimisticRunIsRejectedBeforeChangingSessionOrOutput() throws Exception {
		try (var connection = connection()) {
			sql(connection, "SET SESSION tidb_txn_mode='optimistic'");
			int timeout = integer(connection, "SELECT @@session.innodb_lock_wait_timeout");
			var model = model("optimistic_output", dev.sqlapp.data.schemas.migration.MigrationModel.Materialization.TABLE);
			var executor = dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver.resolve(connection);
			var failure = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
					() -> executor.beginRun(connection, java.util.List.of(model),
							dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings.DEFAULT));
			org.junit.jupiter.api.Assertions.assertTrue(failure.getMessage().contains("pessimistic"));
			org.junit.jupiter.api.Assertions.assertEquals(timeout,
					integer(connection, "SELECT @@session.innodb_lock_wait_timeout"));
			org.junit.jupiter.api.Assertions.assertEquals(0, integer(connection,
					"SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='optimistic_output'"));
		}
	}

	@Test
	void treeStepsReplaceChildrenFirstAppendAndRollbackFailedWork() throws Exception {
		try (var connection = connection()) {
			sql(connection, "CREATE TABLE step_parent(id INT PRIMARY KEY)");
			sql(connection, "CREATE TABLE step_child(id INT PRIMARY KEY, parent_id INT,"
					+ " CONSTRAINT fk_step_parent FOREIGN KEY(parent_id) REFERENCES step_parent(id))");
			var executor = dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver.resolve(connection);
			org.junit.jupiter.api.Assertions.assertTrue(executor.supportsTreeSteps());
			int timeout = integer(connection, "SELECT @@session.innodb_lock_wait_timeout");
			for (int run = 0; run < 2; run++) {
				var result = dev.sqlapp.data.db.command.migration.model.MigrationModelRunner.run(connection,
						treePlan(connection.getCatalog(), false, false),
						dev.sqlapp.data.db.command.migration.model.MigrationModelRunner.Options.DEFAULT);
				org.junit.jupiter.api.Assertions.assertTrue(result.isSuccess(), result.failures().toString());
				org.junit.jupiter.api.Assertions.assertEquals(1, integer(connection, "SELECT COUNT(*) FROM step_parent"));
				org.junit.jupiter.api.Assertions.assertEquals(1, integer(connection, "SELECT COUNT(*) FROM step_child"));
			}
			var failed = dev.sqlapp.data.db.command.migration.model.MigrationModelRunner.run(connection,
					treePlan(connection.getCatalog(), false, true),
					dev.sqlapp.data.db.command.migration.model.MigrationModelRunner.Options.DEFAULT);
			org.junit.jupiter.api.Assertions.assertFalse(failed.isSuccess());
			org.junit.jupiter.api.Assertions.assertEquals(1, integer(connection, "SELECT id FROM step_parent"));
			org.junit.jupiter.api.Assertions.assertEquals(1, integer(connection, "SELECT id FROM step_child"));
			org.junit.jupiter.api.Assertions.assertTrue(connection.getAutoCommit());
			var appended = dev.sqlapp.data.db.command.migration.model.MigrationModelRunner.run(connection,
					treePlan(connection.getCatalog(), true, false),
					dev.sqlapp.data.db.command.migration.model.MigrationModelRunner.Options.DEFAULT);
			org.junit.jupiter.api.Assertions.assertTrue(appended.isSuccess(), appended.failures().toString());
			org.junit.jupiter.api.Assertions.assertEquals(2, integer(connection, "SELECT COUNT(*) FROM step_parent"));
			org.junit.jupiter.api.Assertions.assertEquals(2, integer(connection, "SELECT COUNT(*) FROM step_child"));
			org.junit.jupiter.api.Assertions.assertEquals(timeout, integer(connection, "SELECT @@session.innodb_lock_wait_timeout"));
		}
	}

	private dev.sqlapp.data.schemas.migration.MigrationTransformPlan treePlan(String db, boolean append, boolean fail) {
		var step = new dev.sqlapp.data.schemas.migration.MigrationTreeStep("populate_tree", "1", java.util.List.of(),
				java.util.List.of(new dev.sqlapp.data.schemas.migration.MigrationTreeStep.TableName(db, "step_parent"),
						new dev.sqlapp.data.schemas.migration.MigrationTreeStep.TableName(db, "step_child")),
				append ? dev.sqlapp.data.schemas.migration.MigrationTreeStep.Replacement.APPEND
						: dev.sqlapp.data.schemas.migration.MigrationTreeStep.Replacement.REPLACE,
				java.util.List.of(), (session, context) -> {
					int id = append || fail ? 2 : 1;
					var parent = session.newRow(context.table("step_parent"));
					parent.put("id", id);
					parent.insert();
					if (fail) throw new IllegalStateException("tree business failure");
					var child = session.newRow(context.table("step_child"));
					child.put("id", id);
					child.put("parent_id", id);
					child.insert();
				});
		return dev.sqlapp.data.schemas.migration.MigrationTransformPlan.of(
				dev.sqlapp.data.schemas.migration.MigrationModelPlan.of(java.util.List.of(), java.util.List.of()),
				java.util.List.of(step));
	}

	@Test
	void treeReplacementRefusesExternalForeignKeysAndCyclesBeforeMutation() throws Exception {
		try (var connection = connection()) {
			sql(connection, "CREATE TABLE guarded_parent(id INT PRIMARY KEY, child_id INT)");
			sql(connection, "INSERT INTO guarded_parent VALUES(1,NULL)");
			sql(connection, "CREATE TABLE guarded_child(id INT PRIMARY KEY, parent_id INT,"
					+ " CONSTRAINT fk_guard_parent FOREIGN KEY(parent_id) REFERENCES guarded_parent(id))");
			var executor = dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver.resolve(connection);
			for (boolean cycle : java.util.List.of(false, true)) {
				if (cycle) sql(connection, "ALTER TABLE guarded_parent ADD CONSTRAINT fk_guard_child"
						+ " FOREIGN KEY(child_id) REFERENCES guarded_child(id)");
				var writes = new java.util.ArrayList<dev.sqlapp.data.schemas.migration.MigrationTreeStep.TableName>();
				writes.add(new dev.sqlapp.data.schemas.migration.MigrationTreeStep.TableName(database, "guarded_parent"));
				if (cycle) writes.add(new dev.sqlapp.data.schemas.migration.MigrationTreeStep.TableName(database, "guarded_child"));
				var step = new dev.sqlapp.data.schemas.migration.MigrationTreeStep("guarded_step", "1", java.util.List.of(), writes,
						dev.sqlapp.data.schemas.migration.MigrationTreeStep.Replacement.REPLACE, java.util.List.of(), (session, context) -> { });
				org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
						() -> executor.beginRun(connection, java.util.List.of(), java.util.List.of(step),
								dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings.DEFAULT));
			}
			org.junit.jupiter.api.Assertions.assertEquals(1, integer(connection, "SELECT COUNT(*) FROM guarded_parent"));
		}
	}

	@Override
	@Test
	protected void managedViewsBuildTwiceWithoutEvaluatingTheirSelectAndRefuseUnmanagedViews() throws Exception {
		try (var connection = connection()) {
			var executor = dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver.resolve(connection);
			var model = new dev.sqlapp.data.schemas.migration.MigrationModel("managed_view", "SELECT 1 AS id",
					dev.sqlapp.data.schemas.migration.MigrationModel.Materialization.VIEW);
			executor.materialize(connection, model, model.sql());
			executor.materialize(connection, model, "SELECT 2 AS id");
			org.junit.jupiter.api.Assertions.assertEquals(2, integer(connection, "SELECT id FROM managed_view"));
			sql(connection, "CREATE VIEW managed_child AS SELECT id FROM managed_view");
			org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
					() -> executor.materialize(connection, model, "SELECT 3 AS other"));
			org.junit.jupiter.api.Assertions.assertEquals(2, integer(connection, "SELECT id FROM managed_child"));
			String lock = "ti_view_" + java.util.UUID.randomUUID();
			var deferred = new dev.sqlapp.data.schemas.migration.MigrationModel("deferred_view",
					"SELECT GET_LOCK('" + lock + "',1) AS answer",
					dev.sqlapp.data.schemas.migration.MigrationModel.Materialization.VIEW);
			org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
					() -> executor.materialize(connection, deferred, deferred.sql()));
			org.junit.jupiter.api.Assertions.assertEquals(1, integer(connection, "SELECT IS_FREE_LOCK('" + lock + "')"));
			sql(connection, "CREATE VIEW unmanaged_view AS SELECT 1 AS id");
			org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> executor.materialize(connection,
					new dev.sqlapp.data.schemas.migration.MigrationModel("unmanaged_view", "SELECT 2 AS id",
							dev.sqlapp.data.schemas.migration.MigrationModel.Materialization.VIEW), "SELECT 2 AS id"));
		}
	}

	@Override
	@Test
	protected void preflightRejectsNonInnoDbAndReferencingForeignKeysAndUsesConstantCatalogQueries() throws Exception {
		try (var connection = connection()) {
			var executor = dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver.resolve(connection);
			var parent = model("fk_output", dev.sqlapp.data.schemas.migration.MigrationModel.Materialization.TABLE);
			executor.materialize(connection, parent, parent.sql());
			sql(connection, "ALTER TABLE fk_output ENGINE=MyISAM");
			try (var statement = connection.createStatement(); var rows = statement.executeQuery(
					"SELECT ENGINE FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='fk_output'")) {
				org.junit.jupiter.api.Assertions.assertTrue(rows.next());
				org.junit.jupiter.api.Assertions.assertEquals("InnoDB", rows.getString(1));
			}
			executor.validateModels(connection, java.util.List.of(parent));
			sql(connection, "CREATE TABLE fk_child(id INT)");
			sql(connection, "ALTER TABLE fk_child ADD CONSTRAINT fk_transform FOREIGN KEY(id) REFERENCES fk_output(id)");
			org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
					() -> executor.validateModels(connection, java.util.List.of(parent)));
			var count = new java.util.concurrent.atomic.AtomicInteger();
			var counted = dev.sqlapp.data.db.dialect.test.CountingJdbc.wrap(connection,
					sql -> sql.startsWith("SELECT") && sql.contains("INFORMATION_SCHEMA."), count);
			var models = java.util.stream.IntStream.range(0, 8).mapToObj(i ->
					new dev.sqlapp.data.schemas.migration.MigrationModel("batch_" + i, "SELECT 1 AS id",
							dev.sqlapp.data.schemas.migration.MigrationModel.Materialization.TABLE)).toList();
			executor.validateModels(counted, models);
			for (var model : models) executor.materialize(counted, model, model.sql());
			org.junit.jupiter.api.Assertions.assertEquals(7, count.get());
		}
	}

	@Test
	void preservesFractionalTimeInExplicitRawStages() throws Exception {
		try (var connection = connection()) {
			String query = "SELECT CAST('12:34:56.123456' AS TIME(6)) AS precise_time";
			try (var statement = connection.createStatement(); var rows = statement.executeQuery(query)) {
				var metadata = rows.getMetaData();
				org.junit.jupiter.api.Assertions.assertEquals(17, metadata.getPrecision(1));
			}
			var model = new dev.sqlapp.data.schemas.migration.MigrationModel("precise_time_output", query,
					dev.sqlapp.data.schemas.migration.MigrationModel.Materialization.TABLE);
			var executor = dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver.resolve(connection);
			executor.materialize(connection, model, query);
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT precise_time FROM precise_time_output")) {
				org.junit.jupiter.api.Assertions.assertTrue(rows.next());
				org.junit.jupiter.api.Assertions.assertEquals("12:34:56.123456", rows.getString(1));
			}
		}
	}

	@Test
	void describesViewMetadataFromTheServer() throws Exception {
		try (var connection = connection(); var statement = connection.createStatement()) {
			statement.execute("CREATE SQL SECURITY INVOKER VIEW probe_view AS SELECT 1 AS id");
			for (String query : java.util.List.of(
					"SELECT SECURITY_TYPE,CHECK_OPTION,VIEW_DEFINITION FROM information_schema.VIEWS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='probe_view'",
					"SELECT COLUMN_NAME,COLUMN_TYPE,DATA_TYPE FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='probe_view'")) {
				try (var rows = statement.executeQuery(query)) {
					org.junit.jupiter.api.Assertions.assertTrue(rows.next());
					org.junit.jupiter.api.Assertions.assertNotNull(rows.getString(1));
					org.junit.jupiter.api.Assertions.assertNotNull(rows.getString(2));
				}
			}
			try (var rows = statement.executeQuery("SELECT * FROM (SELECT CAST('2026-01-01 00:00:00.123456' AS DATETIME(6)) AS v) AS t WHERE 1=0")) {
				var metadata = rows.getMetaData();
				org.junit.jupiter.api.Assertions.assertEquals("DATETIME", metadata.getColumnTypeName(1));
				org.junit.jupiter.api.Assertions.assertEquals(26, metadata.getPrecision(1));
			}
		}
	}
}
