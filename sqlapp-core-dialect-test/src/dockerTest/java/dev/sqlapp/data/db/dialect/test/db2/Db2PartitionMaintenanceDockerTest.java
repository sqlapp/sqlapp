/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.db2;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.logging.Logger;

import javax.sql.DataSource;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.maintenance.MaintenanceOperation;
import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.db2.Db2_1150;
import dev.sqlapp.data.db.dialect.db2.partition.Db2PartitionDdlFactory;
import dev.sqlapp.data.db.dialect.test.LostConnection;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport;
import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionBoundValue;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiryResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionParentApplyResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.db.command.exceptions.CommandException;

/**
 * Real-engine verification of IBM Db2 LUW partition maintenance on 11.5 and
 * 12.1: {@code ADD PARTITION}, {@code DETACH PARTITION ... INTO ...},
 * {@code DROP TABLE} retirement, native {@code ATTACH PARTITION}, and
 * {@code TIMESTAMP} key support.
 */
class Db2PartitionMaintenanceDockerTest {

	private static final DateTimeFormatter YM = DateTimeFormatter.ofPattern("yyyyMM");

	@TempDir
	Path directory;

	@ParameterizedTest
	@ValueSource(strings = { "icr.io/db2_community/db2:11.5.8.0", "icr.io/db2_community/db2:12.1.5.0" })
	void plansAppliesDetachesAttachesAndDropsAcrossDb2Versions(String image) throws Exception {
		SqlReadyDb2Container container = new SqlReadyDb2Container(image);
		container.start();
		try {
			DataSource ds = dataSource(container);
			String schema = container.getUsername().toUpperCase(Locale.ROOT);
			try (Connection conn = ds.getConnection()) {
				Dialect dialect = DialectResolver.getInstance().getDialect(conn);
				assertInstanceOf(Db2_1150.class, dialect, "Expected Db2_1150+ dialect, got " + dialect);
			}
			verifyDateLifecycle(ds, schema, Files.createTempDirectory(directory, "db2-date-"));
			verifySeveralDetachesInOneRun(ds, schema, Files.createTempDirectory(directory, "db2-multi-"));
			verifyTimestampLifecycle(ds, schema, Files.createTempDirectory(directory, "db2-ts-"));
			verifyDetachStatementTimeout(ds, schema, Files.createTempDirectory(directory, "db2-timeout-"));
			for (String statement : List.of("ADD PARTITION", "DETACH PARTITION")) {
				for (boolean applied : new boolean[] { true, false }) {
					verifyLostCommit(ds, schema, statement, applied, Files.createTempDirectory(directory, "db2-lost-"));
				}
			}
		} finally {
			if (!dev.sqlapp.data.db.dialect.test.ReusableTestcontainers.isReuseEnabled()) {
				container.stop();
			}
		}
	}

	private void verifyDateLifecycle(DataSource ds, String schema, Path workDir) throws Exception {
		LocalDate currentMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		LocalDate mMinus3 = currentMonth.minusMonths(3);
		LocalDate mMinus2 = currentMonth.minusMonths(2);
		LocalDate mMinus1 = currentMonth.minusMonths(1);
		LocalDate mPlus1 = currentMonth.plusMonths(1);
		LocalDate mPlus2 = currentMonth.plusMonths(2);

		String table = "PM_EVENTS";
		String pOld = table + "_P" + YM.format(mMinus3);
		String pPrev = table + "_P" + YM.format(mMinus1);
		String pCur = table + "_P" + YM.format(currentMonth);
		String pNext = table + "_P" + YM.format(mPlus1);

		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			dropQuietly(st, schema + "." + table);
			dropQuietly(st, schema + "." + pOld);
			dropQuietly(st, schema + "." + pPrev);
			dropQuietly(st, schema + "." + pCur);
			dropQuietly(st, schema + "." + pNext);

			st.execute("CREATE TABLE " + schema + "." + table + " (" + "ID INTEGER NOT NULL, CREATED_AT DATE NOT NULL)"
					+ " PARTITION BY RANGE (CREATED_AT) (" + " PARTITION \"" + pOld + "\" STARTING FROM ('" + mMinus3
					+ "') INCLUSIVE ENDING AT ('" + mMinus2 + "') EXCLUSIVE," + " PARTITION \"" + pPrev
					+ "\" STARTING FROM ('" + mMinus1 + "') INCLUSIVE ENDING AT ('" + currentMonth + "') EXCLUSIVE)");
			st.execute("INSERT INTO " + schema + "." + table + " VALUES (1, '" + mMinus3.plusDays(5) + "')");
			st.execute("INSERT INTO " + schema + "." + table + " VALUES (2, '" + mMinus1.plusDays(5) + "')");
		}

		Path policyFile = workDir.resolve("policies.yaml");
		String yaml = "partitions:\n" + "  - id: db2-events\n" + "    table: " + schema + "." + table + "\n"
				+ "    interval: MONTH\n" + "    timeZone: UTC\n" + "    ahead: 1\n" + "    nameTemplate: \"" + table
				+ "_P{start:yyyyMM}\"\n" + "    retention:\n" + "      months: 2\n" + "    expiry:\n"
				+ "      action: DETACH\n" + "      mode: NORMAL\n" + "      maxPerRun: 1\n" + "      drop:\n"
				+ "        after:\n" + "          months: 1\n";
		Files.writeString(policyFile, yaml, StandardCharsets.UTF_8);

		PlanMaintenanceCommand planCmd = new PlanMaintenanceCommand();
		planCmd.setDataSource(ds);
		planCmd.setPolicyFile(policyFile.toFile());
		planCmd.run();
		PartitionPolicyResult planned = planCmd.getPartitionResult().results().get(0);
		assertEquals(PartitionPolicyResult.Status.CHANGES, planned.status(), () -> planned.issues().toString());
		assertEquals(2, planned.plan().creates().size());
		assertEquals(1, planned.plan().expiries().size());
		assertEquals(pOld, planned.plan().expiries().get(0).name());

		Path runDir = workDir.resolve("runs");
		ApplyMaintenanceCommand applyCmd = new ApplyMaintenanceCommand();
		applyCmd.setDataSource(ds);
		applyCmd.setPolicyFile(policyFile.toFile());
		applyCmd.setRunDirectory(runDir.toFile());
		applyCmd.setAllowedOperations(
				Set.of(MaintenanceOperation.PARTITION_DETACH, MaintenanceOperation.DETACHED_TABLE_DROP));
		applyCmd.setLockTimeout(Duration.ofSeconds(5));
		applyCmd.setStatementTimeout(Duration.ofSeconds(30));
		applyCmd.run();

		PartitionParentApplyResult applied = applyCmd.getPartitionResult().results().get(0);
		assertEquals(PartitionParentApplyResult.Status.APPLIED, applied.status(), applied::message);
		assertEquals(PartitionExpiryResult.Status.APPLIED, applied.expiry().status(), () -> applied.expiry().message());

		// Verify detached table kept its row and new partition accepts inserts
		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			assertEquals(1, count(st, "SELECT COUNT(*) FROM " + schema + "." + pOld));
			st.execute("INSERT INTO " + schema + "." + table + " VALUES (3, '" + currentMonth.plusDays(1) + "')");
			assertEquals(2, count(st, "SELECT COUNT(*) FROM " + schema + "." + table));

			// Verify native ATTACH PARTITION + SET INTEGRITY round-trip
			Dialect dialect = DialectResolver.getInstance().getDialect(conn);
			Db2PartitionDdlFactory factory = (Db2PartitionDdlFactory) dialect.createPartitionDdlFactory();
			Table parent = new Table(table);
			parent.setSchemaName(schema);
			parent.setDialect(dialect);
			parent.getColumns().add("ID", c -> c.setDataType(dev.sqlapp.data.db.datatype.DataType.INT));
			parent.getColumns().add("CREATED_AT", c -> c.setDataType(dev.sqlapp.data.db.datatype.DataType.DATE));
			parent.toPartitioning();
			parent.getPartitioning().setPartitioningType(dev.sqlapp.data.schemas.PartitioningType.Range);
			parent.getPartitioning().getPartitioningColumns().add("CREATED_AT");

			Table detachedSource = new Table(pOld);
			detachedSource.setSchemaName(schema);
			PartitionBound reattachBound = PartitionBound.range(
					List.of(PartitionBoundValue.of(mMinus3.toString(), mMinus3)),
					List.of(PartitionBoundValue.of(mMinus2.toString(), mMinus2)), null);
			// Re-attach into a separate stage copy so pOld remains for DROP retirement test
			String stage = table + "_STAGE";
			dropQuietly(st, schema + "." + stage);
			st.execute("CREATE TABLE " + schema + "." + stage + " LIKE " + schema + "." + table);
			st.execute("INSERT INTO " + schema + "." + stage + " VALUES (4, '" + mPlus2.plusDays(1) + "')");
			Table stageTable = new Table(stage);
			stageTable.setSchemaName(schema);
			PartitionBound stageBound = PartitionBound.range(List.of(PartitionBoundValue.of(mPlus2.toString(), mPlus2)),
					List.of(PartitionBoundValue.of(mPlus2.plusMonths(1).toString(), mPlus2.plusMonths(1))), null);
			List<SqlOperation> attachOps = factory.attachPartition(parent, stageTable, table + "_P" + YM.format(mPlus2),
					stageBound);
			for (SqlOperation op : attachOps) {
				st.execute(op.getSqlText());
			}
			assertEquals(3, count(st, "SELECT COUNT(*) FROM " + schema + "." + table));
		}

		// Age detach record past drop.after (1 month) and run DROP retirement
		ageRecords(runDir);
		ApplyMaintenanceCommand dropCmd = new ApplyMaintenanceCommand();
		dropCmd.setDataSource(ds);
		dropCmd.setPolicyFile(policyFile.toFile());
		dropCmd.setRunDirectory(runDir.toFile());
		dropCmd.setAllowedOperations(
				Set.of(MaintenanceOperation.PARTITION_DETACH, MaintenanceOperation.DETACHED_TABLE_DROP));
		dropCmd.run();

		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			assertFalse(tableExists(st, schema, pOld), "Detached table should be dropped by DROP retirement");
			dropQuietly(st, schema + "." + table);
		}
	}

	private void verifySeveralDetachesInOneRun(DataSource ds, String schema, Path workDir) throws Exception {
		LocalDate currentMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		LocalDate mMinus4 = currentMonth.minusMonths(4);
		LocalDate mMinus3 = currentMonth.minusMonths(3);
		LocalDate mMinus2 = currentMonth.minusMonths(2);
		LocalDate mMinus1 = currentMonth.minusMonths(1);
		LocalDate mPlus1 = currentMonth.plusMonths(1);

		String table = "PM_MULTI";
		String p4 = table + "_P" + YM.format(mMinus4);
		String p3 = table + "_P" + YM.format(mMinus3);
		String p1 = table + "_P" + YM.format(mMinus1);
		String p0 = table + "_P" + YM.format(currentMonth);

		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			dropQuietly(st, schema + "." + table);
			dropQuietly(st, schema + "." + p4);
			dropQuietly(st, schema + "." + p3);

			st.execute("CREATE TABLE " + schema + "." + table + " (ID INTEGER NOT NULL, CREATED_AT DATE NOT NULL)"
					+ " PARTITION BY RANGE (CREATED_AT) (" + " PARTITION \"" + p4 + "\" STARTING FROM ('" + mMinus4
					+ "') INCLUSIVE ENDING AT ('" + mMinus3 + "') EXCLUSIVE," + " PARTITION \"" + p3
					+ "\" STARTING FROM ('" + mMinus3 + "') INCLUSIVE ENDING AT ('" + mMinus2 + "') EXCLUSIVE,"
					+ " PARTITION \"" + p1 + "\" STARTING FROM ('" + mMinus1 + "') INCLUSIVE ENDING AT ('"
					+ currentMonth + "') EXCLUSIVE," + " PARTITION \"" + p0 + "\" STARTING FROM ('" + currentMonth
					+ "') INCLUSIVE ENDING AT ('" + mPlus1 + "') EXCLUSIVE)");
			st.execute("INSERT INTO " + schema + "." + table + " VALUES (4, '" + mMinus4.plusDays(5) + "'), (3, '"
					+ mMinus3.plusDays(5) + "'), (1, '" + mMinus1.plusDays(5) + "'), (0, '" + currentMonth.plusDays(5)
					+ "')");

			Path policyFile = workDir.resolve("multi-policies.yaml");
			Files.writeString(policyFile, """
					partitions:
					  - id: db2-multi
					    table: %s.%s
					    interval: MONTH
					    timeZone: UTC
					    ahead: 0
					    nameTemplate: "%s_P{start:yyyyMM}"
					    retention:
					      months: 1
					    expiry:
					      action: DETACH
					      mode: NORMAL
					      maxPerRun: 2
					""".formatted(schema, table, table), StandardCharsets.UTF_8);

			Path runDir = workDir.resolve("runs");
			ApplyMaintenanceCommand apply = new ApplyMaintenanceCommand();
			apply.setDataSource(ds);
			apply.setPolicyFile(policyFile.toFile());
			apply.setRunDirectory(runDir.toFile());
			apply.setAllowedOperations(Set.of(MaintenanceOperation.PARTITION_DETACH));
			apply.setLockTimeout(Duration.ofSeconds(5));
			apply.setStatementTimeout(Duration.ofSeconds(30));
			apply.run();

			PartitionParentApplyResult result = apply.getPartitionResult().results().getFirst();
			assertEquals(PartitionExpiryResult.Status.APPLIED, result.expiry().status(), () -> result.toString());
			assertEquals(2, result.expiry().partitions().size(), () -> result.toString());
			assertEquals(2, result.expiry().outcomes().size(), () -> result.toString());

			assertEquals("4", idsDetached(st, "SELECT ID FROM " + schema + "." + p4 + " ORDER BY ID"));
			assertEquals("3", idsDetached(st, "SELECT ID FROM " + schema + "." + p3 + " ORDER BY ID"));
			assertEquals("0,1", ids(st, "SELECT ID FROM " + schema + "." + table + " ORDER BY ID"));

			ApplyMaintenanceCommand second = new ApplyMaintenanceCommand();
			second.setDataSource(ds);
			second.setPolicyFile(policyFile.toFile());
			second.setRunDirectory(runDir.toFile());
			second.setAllowedOperations(Set.of(MaintenanceOperation.PARTITION_DETACH));
			second.run();
			assertEquals(PartitionExpiryResult.Status.NO_CHANGE,
					second.getPartitionResult().results().getFirst().expiry().status(),
					() -> second.getPartitionResult().results().getFirst().toString());
		} finally {
			try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
				dropQuietly(st, schema + "." + p4);
				dropQuietly(st, schema + "." + p3);
				dropQuietly(st, schema + "." + table);
			}
		}
	}

	private static String idsDetached(Statement st, String sql) throws Exception {
		Instant deadline = Instant.now().plusSeconds(60);
		while (true) {
			try {
				return ids(st, sql);
			} catch (SQLException e) {
				if (e.getErrorCode() != -20285 || Instant.now().isAfter(deadline)) {
					throw e;
				}
				Thread.sleep(500);
			}
		}
	}

	private static String ids(Statement st, String sql) throws SQLException {
		StringBuilder sb = new StringBuilder();
		try (ResultSet rs = st.executeQuery(sql)) {
			while (rs.next()) {
				sb.append(sb.isEmpty() ? "" : ",").append(rs.getInt(1));
			}
		}
		return sb.toString();
	}

	private void verifyTimestampLifecycle(DataSource ds, String schema, Path workDir) throws Exception {
		LocalDate currentMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		LocalDate mMinus1 = currentMonth.minusMonths(1);
		String table = "PM_LOGS";
		String pPrev = table + "_P" + YM.format(mMinus1);

		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			dropQuietly(st, schema + "." + table);
			st.execute("CREATE TABLE " + schema + "." + table + " ("
					+ "ID INTEGER NOT NULL, CREATED_AT TIMESTAMP NOT NULL)" + " PARTITION BY RANGE (CREATED_AT) ("
					+ " PARTITION \"" + pPrev + "\" STARTING FROM ('" + mMinus1 + "-00.00.00.000000') INCLUSIVE"
					+ " ENDING AT ('" + currentMonth + "-00.00.00.000000') EXCLUSIVE)");
		}

		Path policyFile = workDir.resolve("ts-policies.yaml");
		String yaml = "partitions:\n" + "  - id: db2-logs\n" + "    table: " + schema + "." + table + "\n"
				+ "    interval: MONTH\n" + "    timeZone: UTC\n" + "    ahead: 1\n" + "    nameTemplate: \"" + table
				+ "_P{start:yyyyMM}\"\n";
		Files.writeString(policyFile, yaml, StandardCharsets.UTF_8);

		ApplyMaintenanceCommand applyCmd = new ApplyMaintenanceCommand();
		applyCmd.setDataSource(ds);
		applyCmd.setPolicyFile(policyFile.toFile());
		applyCmd.setRunDirectory(workDir.resolve("runs").toFile());
		applyCmd.run();
		assertEquals(PartitionParentApplyResult.Status.APPLIED,
				applyCmd.getPartitionResult().results().get(0).status());

		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			st.execute("INSERT INTO " + schema + "." + table + " VALUES (1, '" + currentMonth + "-12.30.00.000000')");
			assertEquals(1, count(st, "SELECT COUNT(*) FROM " + schema + "." + table));
			dropQuietly(st, schema + "." + table);
		}
	}

	/**
	 * The connection is lost at the commit. The result is read back through another
	 * connection, and the run lock of the lost one does not keep the next run out.
	 */
	private void verifyLostCommit(DataSource ds, String schema, String statement, boolean applied, Path workDir)
			throws Exception {
		boolean create = statement.equals("ADD PARTITION");
		LocalDate currentMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		String pOld = "PM_LOST_P" + YM.format(currentMonth.minusMonths(3));
		String label = statement + " applied=" + applied + ": ";
		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			createLostTable(st, schema, currentMonth, !create);
			try {
				Path policyFile = lostPolicy(schema, workDir);
				PartitionParentApplyResult first = applyLost(LostConnection.atCommitAfter(ds, statement, applied),
						policyFile, workDir, Duration.ofSeconds(30));
				String expected = applied ? "VERIFIED_APPLIED" : "VERIFIED_NOT_APPLIED";

				PartitionParentApplyResult second = applyLost(ds, policyFile, workDir, Duration.ofSeconds(30));
				assertAll(
						() -> assertEquals(expected, create ? first.status().name() : first.expiry().status().name(),
								() -> label + first),
						() -> assertEquals(
								create && !applied ? PartitionParentApplyResult.Status.APPLIED
										: PartitionParentApplyResult.Status.NO_CHANGE,
								second.status(), () -> label + second),
						() -> assertEquals(
								!create && applied ? PartitionExpiryResult.Status.NO_CHANGE
										: PartitionExpiryResult.Status.APPLIED,
								second.expiry().status(), () -> label + second),
						() -> assertEquals(1, countDetached(st, "SELECT ID FROM " + schema + "." + pOld), label),
						() -> assertEquals(2, count(st, "SELECT ID FROM " + schema + ".PM_LOST"), label));
			} finally {
				dropQuietly(st, schema + "." + pOld);
				dropQuietly(st, schema + ".PM_LOST");
			}
		}
	}

	/**
	 * A detach that waits for a writer ends by the statement timeout, before the
	 * longer lock timeout.
	 */
	private void verifyDetachStatementTimeout(DataSource ds, String schema, Path workDir) throws Exception {
		LocalDate currentMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		String pOld = "PM_LOST_P" + YM.format(currentMonth.minusMonths(3));
		try (Connection conn = ds.getConnection();
				Statement st = conn.createStatement();
				Connection blocker = ds.getConnection();
				Statement blocking = blocker.createStatement()) {
			createLostTable(st, schema, currentMonth, true);
			try {
				blocker.setAutoCommit(false);
				blocking.execute(
						"INSERT INTO " + schema + ".PM_LOST VALUES (9, '" + currentMonth.minusMonths(3) + "')");
				Path policyFile = lostPolicy(schema, workDir);
				Instant start = Instant.now();
				PartitionParentApplyResult blocked = applyLost(ds, policyFile, workDir, Duration.ofSeconds(3));
				Duration elapsed = Duration.between(start, Instant.now());
				assertEquals(PartitionApplySupport.FailureKind.STATEMENT_TIMEOUT, blocked.expiry().failureKind(),
						() -> elapsed + " " + blocked);
				assertTrue(elapsed.toSeconds() < 40, () -> elapsed.toString());
				blocker.rollback();
				PartitionParentApplyResult second = applyLost(ds, policyFile, workDir, Duration.ofSeconds(30));
				assertEquals(PartitionExpiryResult.Status.APPLIED, second.expiry().status(), () -> second.toString());
			} finally {
				blocker.rollback();
				dropQuietly(st, schema + "." + pOld);
				dropQuietly(st, schema + ".PM_LOST");
			}
		}
	}

	private static void createLostTable(Statement st, String schema, LocalDate currentMonth, boolean withCurrent)
			throws SQLException {
		LocalDate old = currentMonth.minusMonths(3);
		dropQuietly(st, schema + ".PM_LOST_P" + YM.format(old));
		dropQuietly(st, schema + ".PM_LOST");
		st.execute("CREATE TABLE " + schema + ".PM_LOST (ID INTEGER NOT NULL, CREATED_AT DATE NOT NULL)"
				+ " PARTITION BY RANGE (CREATED_AT) (" + lostPartition(old) + ", "
				+ lostPartition(currentMonth.minusMonths(1)) + (withCurrent ? ", " + lostPartition(currentMonth) : "")
				+ ")");
		st.execute("INSERT INTO " + schema + ".PM_LOST VALUES (1, '" + old + "'), (2, '" + currentMonth.minusMonths(1)
				+ "')");
	}

	private static String lostPartition(LocalDate month) {
		return "PARTITION \"PM_LOST_P" + YM.format(month) + "\" STARTING FROM ('" + month + "') INCLUSIVE ENDING AT ('"
				+ month.plusMonths(1) + "') EXCLUSIVE";
	}

	private static Path lostPolicy(String schema, Path workDir) throws Exception {
		return Files.writeString(workDir.resolve("policies.yaml"), """
				partitions:
				  - id: db2-lost
				    table: %s.PM_LOST
				    interval: MONTH
				    timeZone: UTC
				    ahead: 0
				    nameTemplate: "PM_LOST_P{start:yyyyMM}"
				    retention:
				      months: 1
				    expiry:
				      action: DETACH
				      mode: NORMAL
				      maxPerRun: 1
				""".formatted(schema), StandardCharsets.UTF_8);
	}

	private static PartitionParentApplyResult applyLost(DataSource ds, Path policyFile, Path workDir,
			Duration statementTimeout) {
		ApplyMaintenanceCommand apply = new ApplyMaintenanceCommand();
		apply.setDataSource(ds);
		apply.setPolicyFile(policyFile.toFile());
		apply.setRunDirectory(workDir.resolve("runs").toFile());
		apply.setAllowedOperations(Set.of(MaintenanceOperation.PARTITION_DETACH));
		apply.setLockTimeout(Duration.ofSeconds(60));
		apply.setStatementTimeout(statementTimeout);
		try {
			apply.run();
		} catch (CommandException e) {
			// the caller asserts the result of a run that did not succeed
		}
		return apply.getPartitionResult().results().getFirst();
	}

	/**
	 * Db2 finishes a detach in the background and rejects reads of the new table
	 * until then (SQL20285N).
	 */
	private static int countDetached(Statement st, String sql) throws Exception {
		Instant deadline = Instant.now().plusSeconds(60);
		while (true) {
			try {
				return count(st, sql);
			} catch (SQLException e) {
				if (e.getErrorCode() != -20285 || Instant.now().isAfter(deadline)) {
					throw e;
				}
				Thread.sleep(500);
			}
		}
	}

	private static int count(Statement st, String sql) throws SQLException {
		try (ResultSet rs = st.executeQuery(sql)) {
			assertTrue(rs.next());
			return rs.getInt(1);
		}
	}

	private static boolean tableExists(Statement st, String schema, String table) throws SQLException {
		try (ResultSet rs = st.executeQuery(
				"SELECT 1 FROM SYSCAT.TABLES WHERE TABSCHEMA = '" + schema + "' AND TABNAME = '" + table + "'")) {
			return rs.next();
		}
	}

	private static void ageRecords(Path runDir) throws Exception {
		String oldTime = Instant.now().minus(Duration.ofDays(45)).toString();
		try (var stream = Files.walk(runDir)) {
			for (Path file : stream.filter(p -> p.toString().endsWith(".json")).toList()) {
				String text = Files.readString(file, StandardCharsets.UTF_8);
				String aged = text.replaceAll("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?Z", oldTime);
				Files.writeString(file, aged, StandardCharsets.UTF_8);
			}
		}
	}

	private static void dropQuietly(Statement st, String qualified) {
		try {
			st.execute("DROP TABLE " + qualified);
		} catch (SQLException ignored) {
		}
	}

	private static DataSource dataSource(SqlReadyDb2Container container) {
		return new DataSource() {
			@Override
			public Connection getConnection() throws SQLException {
				return container.createConnection("");
			}

			@Override
			public Connection getConnection(String username, String password) throws SQLException {
				return container.createConnection("");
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
			public <T> T unwrap(Class<T> iface) throws SQLException {
				throw new SQLException("Unsupported unwrap: " + iface);
			}

			@Override
			public boolean isWrapperFor(Class<?> iface) {
				return false;
			}
		};
	}
}
