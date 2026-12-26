/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.tidb;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.command.migration.transfer.TransferJobExecutionService;
import dev.sqlapp.data.db.command.migration.transfer.TransferStagedReplacement;
import dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.db.dialect.tidb.TiDb75;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport.PartitionState;
import dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory.DetachMode;
import dev.sqlapp.data.db.maintenance.partition.PlannedPartition;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.SqlappConnection;

/** Every fixture has no competing writers; this test does not simulate automatic write fencing. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TiDbQuiescentOperationsTest {
	private String database, source;
	@TempDir Path directory;
	@BeforeAll void start() throws Exception {
		database = TiDbTestServer.createDatabase("ti_quiet_");
		source = TiDbTestServer.createDatabase("ti_quiet_src_");
	}
	@AfterAll void stop() throws Exception { try { TiDbTestServer.dropDatabase(database); } finally { TiDbTestServer.dropDatabase(source); } }
	private Connection connect(String db, boolean enabled) throws SQLException {
		var connection = new SqlappConnection(TiDbTestServer.connect(db, "connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true"));
		connection.setDialectOptions(Map.of("tidb.maintenanceClusterId", "fixture-" + database, "tidb.assumeWritesStopped", Boolean.toString(enabled)));
		return connection;
	}
	private static void sql(Connection connection, String text) throws SQLException {
		try (var statement = connection.createStatement()) { statement.execute(text); }
	}
	private static int integer(Connection connection, String text) throws SQLException {
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(text)) { assertTrue(rows.next()); return rows.getInt(1); }
	}
	private TiDb75 dialect() { return new TiDb75(MySqlTinyInt1Mapping.BOOLEAN, "fixture-" + database, false, true); }
	private void partitioned(Connection connection, String table, boolean empty) throws SQLException {
		sql(connection, "CREATE TABLE " + table + " (id INT NOT NULL,created DATE NOT NULL,PRIMARY KEY(id,created))"
				+ " PARTITION BY RANGE COLUMNS(created) (PARTITION p_" + table + " VALUES LESS THAN ('2020-02-01'),PARTITION future VALUES LESS THAN (MAXVALUE))");
		if (!empty) sql(connection, "INSERT INTO " + table + " VALUES(1,'2020-01-01'),(2,'2026-12-01')");
	}
	private PlannedPartition detach(String table, DetachMode mode) {
		var parent = new Table(table).setSchemaName(database);
		var partition = new Table("p_" + table).setSchemaName(database);
		return new PlannedPartition(database, partition.getName(), null, null,
				dialect().createPartitionDdlFactory().detachPartition(parent, partition, mode), false, List.of());
	}

	@Test void detachesAndArchivesUsingTheOriginalPhysicalId() throws Exception {
		String archive = TiDbTestServer.createDatabase("ti_archive_");
		try (var connection = connect(database, true)) {
			partitioned(connection, "detach_rows", false);
			var support = dialect().createPartitionApplySupport();
			var parent = support.resolveTable(connection, database, "detach_rows");
			var before = support.partitionState(connection, parent, database, "p_detach_rows");
			assertTrue(before.id() > 0);
			var executed = new ArrayList<String>();
			support.executeDetach(connection, parent, detach("detach_rows", DetachMode.NORMAL), executed);
			var after = support.partitionState(connection, parent, database, "p_detach_rows");
			assertEquals(PartitionState.Kind.DETACHED, after.kind());
			assertEquals(before.id(), after.id());
			assertEquals(1, integer(connection, "SELECT id FROM p_detach_rows"));
			assertEquals(2, integer(connection, "SELECT id FROM detach_rows"));
			assertTrue(executed.getFirst().contains("caller guarantees"));
			assertTrue(support.checkArchive(connection, after.id(), archive).isClear());
			assertEquals(dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport.PermissionCheck.Result.GRANTED,
					support.checkRetirePermissions(connection, after.id(), archive).result());
			for (var operation : dialect().createPartitionDdlFactory().archiveTable(new Table("p_detach_rows").setSchemaName(database), archive))
				sql(connection, operation.getSqlText());
			assertEquals(archive, support.tablesById(connection, List.of(after.id())).get(after.id()).schemaName());
			for (var operation : dialect().createPartitionDdlFactory().dropTable(new Table("p_detach_rows").setSchemaName(archive)))
				sql(connection, operation.getSqlText());
			assertTrue(support.tablesById(connection, List.of(after.id())).isEmpty());
		} finally { TiDbTestServer.dropDatabase(archive); }
	}

	private Connection failDrop(Connection connection, String table) {
		return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Connection.class }, (proxy, method, args) -> {
			try {
				Object result = method.invoke(connection, args);
				if (method.getName().equals("createStatement")) {
					Statement statement = (Statement) result;
					return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Statement.class }, (p, m, a) -> {
						if (m.getName().equals("execute") && a[0].toString().contains("DROP PARTITION") && a[0].toString().contains("`" + table + "`"))
							throw new SQLException("simulated failure before DROP PARTITION", "HY000");
						try { return m.invoke(statement, a); }
						catch (InvocationTargetException failure) { throw failure.getCause(); }
					});
				}
				return result;
			} catch (InvocationTargetException failure) { throw failure.getCause(); }
		});
	}

	@Test void resumesAfterExchangeWithoutSwappingBackEvenWhenBothSidesAreEmpty() throws Exception {
		for (boolean empty : List.of(false, true)) try (var connection = connect(database, true)) {
			String table = "recover_" + empty;
			partitioned(connection, table, empty);
			var support = dialect().createPartitionApplySupport();
			var parent = support.resolveTable(connection, database, table);
			var before = support.partitionState(connection, parent, database, "p_" + table);
			assertThrows(SQLException.class, () -> support.executeDetach(failDrop(connection, table), parent,
					detach(table, DetachMode.NORMAL), new ArrayList<>()));
			assertEquals(PartitionState.Kind.DETACH_PENDING, support.partitionState(connection, parent, database, "p_" + table).kind());
			assertTrue(support.pendingDetaches(connection, parent).contains(database + ".p_" + table));
			assertThrows(SQLException.class, () -> support.executeDetach(connection, parent, detach(table, DetachMode.NORMAL), new ArrayList<>()));
			var resumed = new ArrayList<String>();
			support.executeDetach(connection, parent, detach(table, DetachMode.FINALIZE), resumed);
			assertTrue(resumed.stream().noneMatch(text -> text.contains("EXCHANGE PARTITION")), resumed.toString());
			assertEquals(before.id(), support.partitionState(connection, parent, database, "p_" + table).id());
			assertEquals(empty ? 0 : 1, integer(connection, "SELECT COUNT(*) FROM p_" + table));
		}
	}

	private Path job(String parent, String child) throws Exception {
		return Files.writeString(directory.resolve("transfer-" + parent + ".yaml"), "formatVersion: 1\nsource: from\ntarget: to\ntables: [" + child + ", " + parent
				+ "]\nschemaMode: CREATE_MISSING\nchunkSize: 1\ntargetPreparation: STAGED_REPLACE\ninsertMethod: JDBC_BATCH\n");
	}
	private void transferTables(String parent, String child, boolean reject) throws Exception {
		try (var from = connect(source, false); var to = connect(database, true)) {
			for (var connection : List.of(from, to)) {
				sql(connection, "CREATE TABLE " + parent + "(id INT NOT NULL PRIMARY KEY,txt VARCHAR(20))");
				sql(connection, "CREATE TABLE " + child + "(parent_id INT,txt VARCHAR(20)" + (connection == to && reject ? ",CHECK(txt<>'bad')" : "")
						+ ",FOREIGN KEY(parent_id) REFERENCES " + parent + "(id))");
			}
			sql(from, "INSERT INTO " + parent + " VALUES(1,'new')"); sql(from, "INSERT INTO " + child + " VALUES(1,'bad')");
			sql(to, "INSERT INTO " + parent + " VALUES(99,'old')"); sql(to, "INSERT INTO " + child + " VALUES(99,'old')");
		}
	}
	@Test void stagedReplacementCommitsRelatedTablesAndRetainsTargetsOnFailure() throws Exception {
		for (boolean reject : List.of(false, true)) {
			String parent = "replace_p_" + reject, child = "replace_c_" + reject;
			transferTables(parent, child, reject);
			var bindings = Map.of("from", RowPurgeDockerScenarios.dataSource(() -> connect(source, false)),
					"to", RowPurgeDockerScenarios.dataSource(() -> connect(database, true)));
			var service = new TransferJobExecutionService();
			var review = service.review(job(parent, child), bindings, directory);
			assertTrue(review.staging().replacementSql().stream().anyMatch(text -> text.contains("caller guarantees")));
			if (reject) {
				var failure = assertThrows(TransferJobExecutionService.ExecutionException.class, () -> service.execute(review, bindings));
				assertEquals(TransferStagedReplacement.State.ROLLED_BACK, failure.outcome().staging().state());
			} else {
				var result = service.execute(review, bindings);
				assertEquals(TransferStagedReplacement.State.COMMITTED, result.staging().state());
				assertTrue(result.verificationResult().isMatch());
			}
			try (var connection = connect(database, true)) {
				assertEquals(reject ? 99 : 1, integer(connection, "SELECT id FROM " + parent));
				assertEquals(reject ? 99 : 1, integer(connection, "SELECT parent_id FROM " + child));
			}
		}
	}

	@Test void stagedReplacementWithoutTheAssumptionIsRejectedBeforeChangingTargets() throws Exception {
		transferTables("default_parent", "default_child", false);
		var bindings = Map.of("from", RowPurgeDockerScenarios.dataSource(() -> connect(source, false)),
				"to", RowPurgeDockerScenarios.dataSource(() -> connect(database, false)));
		var failure = assertThrows(dev.sqlapp.data.db.command.migration.transfer.TransferSchemaPreparation.ValidationException.class,
				() -> new TransferJobExecutionService().review(job("default_parent", "default_child"), bindings, directory));
		assertTrue(failure.getMessage().contains("tidb.assumeWritesStopped=true"), failure.getMessage());
		try (var connection = connect(database, false)) {
			assertEquals(99, integer(connection, "SELECT id FROM default_parent"));
			assertEquals(99, integer(connection, "SELECT parent_id FROM default_child"));
		}
	}

	@Test void replacementRejectsNonAtomicBatchTransactionSettings() throws Exception {
		try (var connection = connect(database, true)) {
			var provider = dev.sqlapp.jdbc.bulk.migration.AtomicTableReplacementProvider.resolve(dialect());
			for (String setting : List.of("tidb_batch_commit", "tidb_dml_batch_size")) {
				sql(connection, "SET SESSION " + setting + "=1");
				try {
					var failure = assertThrows(IllegalArgumentException.class, () -> provider.validate(connection));
					assertTrue(failure.getMessage().contains("transaction atomicity"), failure.getMessage());
				} finally { sql(connection, "SET SESSION " + setting + "=0"); }
			}
			provider.validate(connection);
		}
	}

	@Test void replacementTransactionRemainsAtomicToReadersOnAnotherSqlNode() throws Exception {
		org.junit.jupiter.api.Assumptions.assumeTrue(TiDbTestServer.distributed());
		try (var writer = connect(database, true); var reader = TiDbTestServer.secondaryConnection(database)) {
			sql(writer, "CREATE TABLE quiet_visibility(id INT PRIMARY KEY)");
			sql(writer, "INSERT INTO quiet_visibility VALUES(1)");
			dev.sqlapp.jdbc.bulk.migration.AtomicTableReplacementProvider.resolve(dialect()).validate(writer);
			writer.setAutoCommit(false);
			try {
				sql(writer, "DELETE FROM quiet_visibility"); sql(writer, "INSERT INTO quiet_visibility VALUES(2)");
				assertEquals(1, integer(reader, "SELECT id FROM quiet_visibility"));
				writer.commit();
			} catch (Exception failure) { writer.rollback(); throw failure; }
			finally { writer.setAutoCommit(true); }
			assertEquals(2, integer(reader, "SELECT id FROM quiet_visibility"));
		}
	}

	@Test void maintenanceCommandsRecordTheAssumptionAndArchiveOnlyEarlierDetachedTables() throws Exception {
		String archive = TiDbTestServer.createDatabase("ti_quiet_history_");
		try {
			var now = java.time.LocalDate.now(java.time.ZoneOffset.UTC).withDayOfMonth(1);
			var parts = new ArrayList<String>();
			for (var month = now.minusMonths(4); !month.isAfter(now.plusMonths(1)); month = month.plusMonths(1))
				parts.add("PARTITION history_p" + month.format(java.time.format.DateTimeFormatter.ofPattern("yyyyMM"))
						+ " VALUES LESS THAN ('" + month.plusMonths(1) + "')");
			String first = "history_p" + now.minusMonths(4).format(java.time.format.DateTimeFormatter.ofPattern("yyyyMM"));
			try (var connection = connect(database, true)) {
				sql(connection, "CREATE TABLE history(id INT NOT NULL,created DATE NOT NULL,PRIMARY KEY(id,created))"
						+ " PARTITION BY RANGE COLUMNS(created)(" + String.join(",", parts) + ")");
				sql(connection, "INSERT INTO history VALUES(1,'" + now.minusMonths(4) + "')");
			}
			var policy = Files.writeString(directory.resolve("maintenance.yaml"), """
					partitions:
					  - id: quiet-history
					    table: %s.history
					    interval: MONTH
					    timeZone: UTC
					    ahead: 0
					    retention:
					      months: 2
					    expiry:
					      action: DETACH
					      mode: NORMAL
					      maxPerRun: 1
					      finalizePending: true
					      archive:
					        schema: %s
					""".formatted(database, archive));
			var dataSource = RowPurgeDockerScenarios.dataSource(() -> connect(database, true));
			for (int run = 0; run < 2; run++) {
				var command = new dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand();
				command.setDataSource(dataSource); command.setPolicyFile(policy.toFile());
				command.setRunDirectory(directory.resolve("quiet-runs").toFile());
				command.setAllowedOperations(java.util.Set.of(dev.sqlapp.data.db.maintenance.MaintenanceOperation.PARTITION_DETACH,
						dev.sqlapp.data.db.maintenance.MaintenanceOperation.PARTITION_FINALIZE,
						dev.sqlapp.data.db.maintenance.MaintenanceOperation.DETACHED_TABLE_ARCHIVE));
				command.run();
				assertEquals(dev.sqlapp.data.db.maintenance.partition.PartitionExpiryResult.Status.APPLIED,
						command.getPartitionResult().results().getFirst().expiry().status());
				try (var connection = connect(database, true)) {
					assertEquals(1, integer(connection, "SELECT COUNT(*) FROM " + (run == 0 ? database : archive) + "." + first));
				}
			}
			try (var files = Files.walk(directory.resolve("quiet-runs"))) {
				boolean recorded = files.filter(path -> path.toString().endsWith(".json")).anyMatch(path -> {
					try { return Files.readString(path).contains("caller guarantees"); }
					catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
				});
				assertTrue(recorded, "The external-quiescence assumption must be retained in run evidence");
			}
		} finally { TiDbTestServer.dropDatabase(archive); }
	}
}
