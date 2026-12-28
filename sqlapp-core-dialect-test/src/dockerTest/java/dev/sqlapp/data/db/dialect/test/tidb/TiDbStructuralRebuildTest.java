/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.tidb;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModel.Materialization;
import dev.sqlapp.data.schemas.migration.MigrationModelColumn;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings.Replacement;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;
import dev.sqlapp.jdbc.transform.MigrationModelPublicationException;

/** Opt-in disposable TiDB tests; never uses external database credentials. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TiDbStructuralRebuildTest {
	private static final MigrationModelExecutionSettings REBUILD = new MigrationModelExecutionSettings(Replacement.AUTO, null, true);
	private String database;

	@BeforeAll
	void start() throws Exception { database = TiDbTestServer.createDatabase("ti_rebuild_"); }
	@AfterAll
	void stop() throws Exception { TiDbTestServer.dropDatabase(database); }
	private Connection connection() throws SQLException {
		return TiDbTestServer.connect(database, "connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true");
	}
	private static void sql(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement()) { statement.execute(sql); }
	}
	private static int integer(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
			assertTrue(rows.next());
			return rows.getInt(1);
		}
	}
	private MigrationModel table(String name, boolean changed) {
		return table(name, changed, Materialization.TABLE);
	}
	private MigrationModel table(String name, boolean changed, Materialization materialization) {
		var columns = new java.util.ArrayList<>(List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
				new MigrationModelColumn("label", DataType.VARCHAR, changed ? 64L : 24L, null, false)));
		if (changed) columns.add(new MigrationModelColumn("quantity", DataType.INT, null, null, false));
		return new MigrationModel(name, database, changed ? "SELECT 2 AS id, 'changed' AS label, 3 AS quantity"
				: "SELECT 1 AS id, 'original' AS label", materialization, Map.of(), columns, List.of("id"));
	}

	@Test
	void reviewsLossesAndRebuildsTablesAndSelectedViewsWithoutDroppingOtherViews() throws Exception {
		String role = "rebuild_" + database;
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var initial = table("rebuilt_output", false);
			executor.materialize(connection, initial, initial.sql());
			var child = new MigrationModel("rebuilt_child", database, "SELECT id,label FROM rebuilt_output", Materialization.VIEW, Map.of());
			executor.materialize(connection, child, child.sql());
			sql(connection, "CREATE VIEW retained_child AS SELECT id FROM rebuilt_child");
			sql(connection, "CREATE VIEW name_only AS SELECT 'rebuilt_output' AS label");
			sql(connection, "CREATE INDEX ix_rebuild_label ON rebuilt_output(label)");
			sql(connection, "ALTER TABLE rebuilt_output ADD CONSTRAINT ck_rebuild_id CHECK(id>0)");
			sql(connection, "CREATE ROLE '" + role + "'@'%'");
			try {
				sql(connection, "GRANT SELECT ON " + database + ".rebuilt_output TO '" + role + "'@'%'");
				var changed = table("rebuilt_output", true);
				var changedChild = new MigrationModel("rebuilt_child", database,
						"SELECT id,quantity FROM rebuilt_output", Materialization.VIEW, Map.of());
				var models = List.of(changed, changedChild);
				assertThrows(IllegalArgumentException.class, () -> executor.validateModels(connection, models));
				String review = String.join("\n", executor.reviewModels(connection, models, REBUILD));
				assertTrue(review.contains("ix_rebuild_label"), review);
				assertTrue(review.contains("ck_rebuild_id"), review);
				assertTrue(review.contains(role), review);
				assertEquals(1, integer(connection, "SELECT id FROM rebuilt_output"));
				executor.beginRun(connection, models, REBUILD);
				try {
					for (var model : models) executor.materialize(connection, model, model.sql());
				} finally { executor.endRun(connection); }
				assertEquals(2, integer(connection, "SELECT id FROM retained_child"));
				assertEquals(3, integer(connection, "SELECT quantity FROM rebuilt_child"));
				assertEquals(1, integer(connection, "SELECT COUNT(*) FROM name_only"));
				assertEquals(0, integer(connection, "SELECT COUNT(*) FROM information_schema.STATISTICS"
						+ " WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='rebuilt_output' AND INDEX_NAME='ix_rebuild_label'"));
			} finally { sql(connection, "DROP ROLE '" + role + "'@'%'"); }
		}
	}

	@Test
	void changesTableAndViewKindsAndLeavesCompatibleExternalViewsAvailable() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var initial = table("kind_output", false);
			executor.materialize(connection, initial, initial.sql());
			sql(connection, "CREATE VIEW kind_child AS SELECT id FROM kind_output");
			var view = new MigrationModel("kind_output", database, "SELECT 7 AS id", Materialization.VIEW, Map.of());
			for (var model : List.of(view, table("kind_output", true))) {
				executor.reviewModels(connection, List.of(model), REBUILD);
				executor.beginRun(connection, List.of(model), REBUILD);
				try { executor.materialize(connection, model, model.sql()); }
				finally { executor.endRun(connection); }
			}
			assertEquals(2, integer(connection, "SELECT id FROM kind_child"));
		}
	}

	@Test
	void brokenRetainedViewReportsCommittedOutcomeAndStillReleasesLocksAndTimeouts() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var initial = table("broken_output", false);
			executor.materialize(connection, initial, initial.sql());
			sql(connection, "CREATE VIEW broken_child AS SELECT label FROM broken_output");
			var changed = new MigrationModel("broken_output", database, "SELECT 2 AS id", Materialization.TABLE, Map.of(),
					List.of(new MigrationModelColumn("id", DataType.INT, null, null, true)), List.of("id"));
			int timeout = integer(connection, "SELECT @@session.innodb_lock_wait_timeout");
			executor.beginRun(connection, List.of(changed), REBUILD);
			executor.materialize(connection, changed, changed.sql());
			var failure = assertThrows(MigrationModelPublicationException.class, () -> executor.endRun(connection));
			assertTrue(failure.getMessage().contains("broken_child"), failure.getMessage());
			assertEquals(2, integer(connection, "SELECT id FROM broken_output"));
			assertEquals(timeout, integer(connection, "SELECT @@session.innodb_lock_wait_timeout"));
			try (var other = connection()) {
				var next = MigrationModelExecutorResolver.resolve(other);
				next.beginRun(other, List.of(changed), MigrationModelExecutionSettings.DEFAULT);
				next.endRun(other);
			}
		}
	}

	@Test
	void incomingForeignKeyBlocksRebuildBeforeAnyMutation() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var initial = table("referenced_output", false);
			executor.materialize(connection, initial, initial.sql());
			sql(connection, "CREATE TABLE external_child(id INT PRIMARY KEY, parent_id INT,"
					+ " FOREIGN KEY(parent_id) REFERENCES referenced_output(id))");
			assertThrows(IllegalArgumentException.class,
					() -> executor.reviewModels(connection, List.of(table("referenced_output", true)), REBUILD));
			assertEquals(1, integer(connection, "SELECT id FROM referenced_output"));
		}
	}

	@Test
	void incrementalFullRefreshRebuildsColumnsAndReplacesOrphanLineage() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var initial = table("incremental_rebuilt", false, Materialization.INCREMENTAL);
			executor.materializeIncremental(connection, initial, initial.sql(), false, "old-rebuild-lineage");
			var changed = table("incremental_rebuilt", true, Materialization.INCREMENTAL);
			executor.beginRun(connection, List.of(changed), REBUILD);
			try {
				executor.materializeIncremental(connection, changed, changed.sql(), false, "new-rebuild-lineage");
			} finally { executor.endRun(connection); }
			assertEquals(3, integer(connection, "SELECT quantity FROM incremental_rebuilt"));
			assertEquals(0, integer(connection,
					"SELECT COUNT(*) FROM _sqlapp_transform_state WHERE fingerprint='old-rebuild-lineage'"));
			assertEquals(1, integer(connection,
					"SELECT COUNT(*) FROM _sqlapp_transform_state WHERE fingerprint='new-rebuild-lineage'"));
			executor.materializeIncremental(connection, changed, "SELECT 2 AS id,'next' AS label,4 AS quantity", true, "new-rebuild-lineage");
			assertEquals(4, integer(connection, "SELECT quantity FROM incremental_rebuilt"));
		}
	}
}
