/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.tidb;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import dev.sqlapp.data.db.dialect.tidb.TiDb75;
import dev.sqlapp.data.db.slowquery.*;

class TiDbSlowQueryTest {
	@Test
	void reportsCompletedClusterIntervalsWithoutExportingSampleSqlOrChangingConnectionState() throws Exception {
		String database = TiDbTestServer.createDatabase("ti_slow_");
		try (var connection = TiDbTestServer.connect(database, null); var statement = connection.createStatement()) {
			String refresh;
			try (var rows = statement.executeQuery("SELECT @@GLOBAL.tidb_stmt_summary_refresh_interval")) {
				assertTrue(rows.next()); refresh = rows.getString(1);
			}
			try {
				statement.execute("SET GLOBAL tidb_stmt_summary_refresh_interval=1");
				statement.execute("CREATE TABLE `report rows` (id BIGINT)");
				statement.execute("INSERT INTO `report rows` VALUES (1),(2)");
				var reader = new TiDb75(MySqlTinyInt1Mapping.BOOLEAN, "slow-query-test-cluster").createSlowQueryReader();
				SlowQueryReport report = null;
				try (var queryConnection = TiDbTestServer.distributed() ? TiDbTestServer.secondaryConnection(database)
						: TiDbTestServer.connect(database, null); var queryStatement = queryConnection.createStatement()) {
					queryStatement.execute("SET GLOBAL tidb_stmt_summary_refresh_interval=1");
					for (int i = 0; i < 40; i++) {
						try (var rows = queryStatement.executeQuery("SELECT SUM(id), 'report-secret-never-export' FROM `report rows`")) { assertTrue(rows.next()); }
						try { report = reader.read(connection, SlowQueryReadOptions.defaults()); }
						catch (SlowQueryException missing) {
							assertTrue(missing.getMessage().startsWith("No completed TiDB statement-summary intervals"), missing.getMessage());
							Thread.sleep(250);
							continue;
						}
						if (report.statements().stream().anyMatch(s -> s.maskedText() != null && s.maskedText().contains("report rows"))) break;
						Thread.sleep(250);
					}
				}
				assertNotNull(report);
				assertFalse(report.statements().isEmpty());
				assertEquals(SlowQuerySource.TIDB_STATEMENTS_SUMMARY, report.source());
				assertEquals(SlowQueryAggregation.INTERVAL, report.aggregation());
				assertFalse(report.complete());
				assertFalse(report.incompleteReasons().isEmpty());
				assertTrue(report.databaseIdentity().isComplete());
				assertFalse(report.toString().contains("report-secret-never-export"));
				assertTrue(connection.getAutoCommit());
				var query = report.statements().stream().filter(s -> s.maskedText() != null
						&& s.maskedText().toLowerCase(java.util.Locale.ROOT).startsWith("select sum")) .findFirst().orElseThrow();
				assertTrue(query.executions() > 0);
				assertTrue(query.totalTimeMs() > 0);
				assertEquals(query.totalTimeMs() / query.executions(), query.meanTimeMs(), 0.000001);
				assertEquals(StatementTextStatus.SHOWN, query.textStatus());
				try (var expected = connection.prepareStatement("SELECT SUM(EXEC_COUNT), SUM(SUM_LATENCY)/1000000.0 "
						+ "FROM information_schema.CLUSTER_STATEMENTS_SUMMARY_HISTORY WHERE SCHEMA_NAME=? AND DIGEST=? "
						+ "AND UNIX_TIMESTAMP(SUMMARY_BEGIN_TIME)>=? AND UNIX_TIMESTAMP(SUMMARY_END_TIME)<=?")) {
					expected.setString(1, database); expected.setString(2, query.identifier());
					expected.setLong(3, report.periodStart().getEpochSecond()); expected.setLong(4, report.periodEnd().getEpochSecond());
					try (var rows = expected.executeQuery()) {
						assertTrue(rows.next()); assertEquals(query.executions(), rows.getLong(1));
						assertEquals(query.totalTimeMs(), rows.getDouble(2), 0.000001);
					}
				}
				var noText = reader.read(connection, new SlowQueryReadOptions(Duration.ofHours(1), 1,
						StatementTextMode.NONE, Duration.ofSeconds(30)));
				assertEquals(1, noText.statements().size());
				assertTrue(noText.truncated());
				assertTrue(noText.totalStatementCount() > 1);
				assertEquals(StatementTextStatus.NOT_REQUESTED, noText.statements().getFirst().textStatus());
				assertNull(noText.statements().getFirst().maskedText());
				assertNull(noText.statements().getFirst().textFingerprint());
				String zone;
				try (var rows = statement.executeQuery("SELECT @@SESSION.time_zone")) { assertTrue(rows.next()); zone = rows.getString(1); }
				try (var setZone = connection.prepareStatement("SET SESSION time_zone=?")) {
					try {
						setZone.setString(1, "+09:00"); setZone.execute();
						var shifted = reader.read(connection, SlowQueryReadOptions.defaults());
						assertTrue(shifted.statements().stream().anyMatch(s -> query.identifier().equals(s.identifier())));
						try (var rows = statement.executeQuery("SELECT @@SESSION.time_zone")) { assertTrue(rows.next()); assertEquals("+09:00", rows.getString(1)); }
					} finally { setZone.setString(1, zone); setZone.execute(); }
				}
				var baseline = report;
				try {
					var next = reader.read(connection, new SlowQueryReadOptions(Duration.ofHours(1), 100,
							StatementTextMode.NONE, Duration.ofSeconds(30), baseline.periodEnd(), baseline.databaseIdentity()));
					assertFalse(next.periodStart().isBefore(baseline.periodEnd()));
				} catch (SlowQueryException missing) {
					assertTrue(missing.getMessage().startsWith("No completed TiDB statement-summary intervals"), missing.getMessage());
				}
			} finally {
				statement.execute("SET GLOBAL tidb_stmt_summary_refresh_interval=" + Long.parseLong(refresh));
			}
		} finally { TiDbTestServer.dropDatabase(database); }
	}

	@Test
	void refusesDisabledCollectionWithoutEnablingIt() throws Exception {
		String database = TiDbTestServer.createDatabase("ti_slow_off_");
		try (var connection = TiDbTestServer.connect(database, null); var statement = connection.createStatement()) {
			String enabled;
			try (var rows = statement.executeQuery("SELECT @@GLOBAL.tidb_enable_stmt_summary")) { assertTrue(rows.next()); enabled = rows.getString(1); }
			try {
				statement.execute("SET GLOBAL tidb_enable_stmt_summary=OFF");
				var reader = new TiDb75().createSlowQueryReader();
				assertThrows(SlowQueryException.class, () -> reader.read(connection, SlowQueryReadOptions.defaults()));
				try (var rows = statement.executeQuery("SELECT @@GLOBAL.tidb_enable_stmt_summary")) { assertTrue(rows.next()); assertFalse(rows.getBoolean(1)); }
			} finally { statement.execute("SET GLOBAL tidb_enable_stmt_summary=" + ("1".equals(enabled) || "ON".equalsIgnoreCase(enabled) ? "ON" : "OFF")); }
		} finally { TiDbTestServer.dropDatabase(database); }
	}
}
