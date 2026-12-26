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
