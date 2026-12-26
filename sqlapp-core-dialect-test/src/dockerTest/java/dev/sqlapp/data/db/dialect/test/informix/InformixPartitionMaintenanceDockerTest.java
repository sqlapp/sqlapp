/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.informix;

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
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Set;
import java.util.logging.Logger;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import dev.sqlapp.data.db.maintenance.MaintenanceOperation;
import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.informix.Informix;
import dev.sqlapp.data.db.dialect.test.LostConnection;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiryResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionParentApplyResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult;
import dev.sqlapp.data.db.command.exceptions.CommandException;

/**
 * Real-engine verification of IBM Informix partition maintenance on Informix
 * 14.10: {@code FRAGMENT BY EXPRESSION} {@code ADD PARTITION},
 * {@code BEFORE remainder} row-move guard, {@code DETACH PARTITION},
 * {@code DROP TABLE} retirement, {@code DATETIME YEAR TO SECOND} key support,
 * and {@code FRAGMENT BY RANGE ... INTERVAL(...)} rejection.
 */
class InformixPartitionMaintenanceDockerTest {

	private static final DateTimeFormatter YM = DateTimeFormatter.ofPattern("yyyyMM");

	private static final String INFORMIX_ENVIRONMENT = "for candidate in /opt/ibm/informix /opt/ibm/informix/v*; do "
			+ "if [ -x \"$candidate/bin/dbaccess\" ]; then export INFORMIXDIR=\"$candidate\"; break; fi; done; "
			+ "test -n \"$INFORMIXDIR\" || exit 1; "
			+ "export INFORMIXSERVER=informix LD_LIBRARY_PATH=\"$INFORMIXDIR/lib:$INFORMIXDIR/lib/esql\"; ";

	private static final GenericContainer<?> INFORMIX = ReusableTestcontainers
			.configure(new GenericContainer<>(DockerImageName.parse(System.getProperty("sqlapp.test.informix.image",
					"icr.io/informix/informix-developer-database:14.10.FC9W1DE"))).withEnv("LICENSE", "accept")
					.withEnv("STORAGE", "local").withEnv("SIZE", "small").withExposedPorts(9088)
					.waitingFor(Wait
							.forSuccessfulCommand("sh -c '" + INFORMIX_ENVIRONMENT
									+ "\"$INFORMIXDIR/bin/dbaccess\" sysmaster - </dev/null'")
							.withStartupTimeout(Duration.ofMinutes(3))));

	@TempDir
	Path directory;

	@BeforeAll
	static void start() {
		ReusableTestcontainers.start(INFORMIX);
	}

	@AfterAll
	static void stop() {
		ReusableTestcontainers.stop(INFORMIX);
	}

	@Test
	void plansAppliesDetachesMovesRemainderRowsAndDropsOnInformix() throws Exception {
		final String database = "ifxpm_" + Long.toUnsignedString(System.nanoTime(), 36);
		final String endpoint = "jdbc:informix-sqli://localhost:" + INFORMIX.getMappedPort(9088) + "/";
		final String options = ":INFORMIXSERVER=informix;DELIMIDENT=Y";
		try (Connection setup = DriverManager.getConnection(endpoint + "sysmaster" + options, "informix", "in4mix");
				Statement st = setup.createStatement()) {
			st.execute("CREATE DATABASE " + database + " WITH LOG");
		}
		try {
			DataSource ds = dataSource(endpoint + database + options, "informix", "in4mix");
			try (Connection conn = ds.getConnection()) {
				Dialect dialect = DialectResolver.getInstance().getDialect(conn);
				assertInstanceOf(Informix.class, dialect, "Expected Informix dialect, got " + dialect);
			}
			verifyDateLifecycle(ds, Files.createTempDirectory(directory, "ifx-date-"));
			verifyRemainderRowMove(ds, Files.createTempDirectory(directory, "ifx-rem-"));
			verifyDateTimeLifecycle(ds, Files.createTempDirectory(directory, "ifx-dt-"));
			verifyIntervalTableRejected(ds, Files.createTempDirectory(directory, "ifx-interval-"));
			for (boolean applied : new boolean[] { true, false }) {
				verifyLostDetach(ds, applied, Files.createTempDirectory(directory, "ifx-lost-"));
			}
		} finally {
			try (Connection cleanup = DriverManager.getConnection(endpoint + "sysmaster" + options, "informix",
					"in4mix"); Statement st = cleanup.createStatement()) {
				st.execute("DROP DATABASE " + database);
			}
		}
	}

	private void verifyDateLifecycle(DataSource ds, Path workDir) throws Exception {
		LocalDate currentMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		LocalDate mMinus3 = currentMonth.minusMonths(3);
		LocalDate mMinus2 = currentMonth.minusMonths(2);
		LocalDate mMinus1 = currentMonth.minusMonths(1);

		String table = "pm_events";
		String pOld = table + "_p" + YM.format(mMinus3);
		String pPrev = table + "_p" + YM.format(mMinus1);

		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			st.execute("CREATE TABLE informix." + table + " (id INTEGER NOT NULL, created_at DATE NOT NULL)"
					+ " FRAGMENT BY EXPRESSION" + " PARTITION " + pOld + " (created_at >= " + mdy(mMinus3)
					+ " AND created_at < " + mdy(mMinus2) + ") IN rootdbs," + " PARTITION " + pPrev + " (created_at >= "
					+ mdy(mMinus1) + " AND created_at < " + mdy(currentMonth) + ") IN rootdbs");
			st.execute("INSERT INTO informix." + table + " VALUES (1, " + mdy(mMinus3.plusDays(5)) + ")");
			st.execute("INSERT INTO informix." + table + " VALUES (2, " + mdy(mMinus1.plusDays(5)) + ")");
		}

		Path policyFile = workDir.resolve("policies.yaml");
		String yaml = "partitions:\n" + "  - id: ifx-events\n" + "    table: informix." + table + "\n"
				+ "    interval: MONTH\n" + "    timeZone: UTC\n" + "    ahead: 1\n" + "    nameTemplate: \"" + table
				+ "_p{start:yyyyMM}\"\n" + "    retention:\n" + "      months: 2\n" + "    expiry:\n"
				+ "      action: DETACH\n" + "      mode: NORMAL\n" + "      maxPerRun: 1\n" + "      drop:\n"
				+ "        after:\n" + "          months: 1\n";
		Files.writeString(policyFile, yaml, StandardCharsets.UTF_8);

		PlanMaintenanceCommand planCmd = new PlanMaintenanceCommand();
		planCmd.setDataSource(ds);
		planCmd.setPolicyFile(policyFile.toFile());
		planCmd.run();
		PartitionPolicyResult planned = planCmd.getPartitionResult().results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, planned.status(), () -> planned.issues().toString());
		assertEquals(2, planned.plan().creates().size());
		assertEquals(1, planned.plan().expiries().size());
		assertEquals(pOld, planned.plan().expiries().getFirst().name());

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

		PartitionParentApplyResult applied = applyCmd.getPartitionResult().results().getFirst();
		assertEquals(PartitionParentApplyResult.Status.APPLIED, applied.status(), applied::message);
		assertEquals(PartitionExpiryResult.Status.APPLIED, applied.expiry().status(), () -> applied.expiry().message());

		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			assertEquals(1, count(st, "SELECT COUNT(*) FROM informix." + pOld));
			st.execute("INSERT INTO informix." + table + " VALUES (3, " + mdy(currentMonth.plusDays(1)) + ")");
			assertEquals(2, count(st, "SELECT COUNT(*) FROM informix." + table));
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
			assertFalse(tableExists(st, "informix", pOld), "Detached table should be dropped by DROP retirement");
		}
	}

	private void verifyRemainderRowMove(DataSource ds, Path workDir) throws Exception {
		LocalDate currentMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		LocalDate mMinus1 = currentMonth.minusMonths(1);
		String table = "pm_rem_events";
		String pPrev = table + "_p" + YM.format(mMinus1);

		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			st.execute("CREATE TABLE informix." + table + " (id INTEGER NOT NULL, created_at DATE NOT NULL)"
					+ " FRAGMENT BY EXPRESSION" + " PARTITION " + pPrev + " (created_at >= " + mdy(mMinus1)
					+ " AND created_at < " + mdy(currentMonth) + ") IN rootdbs," + " PARTITION " + table
					+ "_rem REMAINDER IN rootdbs");
			// Insert a row falling into currentMonth -> lands in REMAINDER
			st.execute("INSERT INTO informix." + table + " VALUES (10, " + mdy(currentMonth.plusDays(2)) + ")");
		}

		// Without moveRows -> blocked by DEFAULT_PARTITION_HAS_ROWS
		Path noMovePolicy = workDir.resolve("no-move.yaml");
		Files.writeString(noMovePolicy,
				"partitions:\n" + "  - id: ifx-rem\n" + "    table: informix." + table + "\n" + "    interval: MONTH\n"
						+ "    timeZone: UTC\n" + "    ahead: 0\n" + "    nameTemplate: \"" + table
						+ "_p{start:yyyyMM}\"\n",
				StandardCharsets.UTF_8);

		PlanMaintenanceCommand blockedPlan = new PlanMaintenanceCommand();
		blockedPlan.setDataSource(ds);
		blockedPlan.setPolicyFile(noMovePolicy.toFile());
		blockedPlan.setFailOnProblems(false);
		blockedPlan.run();
		PartitionPolicyResult blocked = blockedPlan.getPartitionResult().results().getFirst();
		assertEquals(PartitionPolicyResult.Status.VALIDATION_FAILED, blocked.status(),
				() -> blocked.issues().toString());
		assertTrue(blocked.issues().stream()
				.anyMatch(i -> i.code() == PartitionPlanIssue.Code.DEFAULT_PARTITION_HAS_ROWS));

		// With moveRows + PARTITION_DEFAULT_ROW_MOVE -> ADD PARTITION ... BEFORE
		// remainder
		// moves the row
		Path movePolicy = workDir.resolve("move.yaml");
		Files.writeString(movePolicy,
				"partitions:\n" + "  - id: ifx-rem\n" + "    table: informix." + table + "\n" + "    interval: MONTH\n"
						+ "    timeZone: UTC\n" + "    ahead: 0\n" + "    nameTemplate: \"" + table
						+ "_p{start:yyyyMM}\"\n" + "    defaultPartition:\n" + "      moveRows: true\n"
						+ "      maxRows: 100\n",
				StandardCharsets.UTF_8);

		ApplyMaintenanceCommand applyCmd = new ApplyMaintenanceCommand();
		applyCmd.setDataSource(ds);
		applyCmd.setPolicyFile(movePolicy.toFile());
		applyCmd.setRunDirectory(workDir.resolve("runs").toFile());
		applyCmd.setAllowedOperations(Set.of(MaintenanceOperation.PARTITION_DEFAULT_ROW_MOVE));
		applyCmd.run();
		assertEquals(PartitionParentApplyResult.Status.APPLIED,
				applyCmd.getPartitionResult().results().getFirst().status(),
				() -> applyCmd.getPartitionResult().results().getFirst().message());

		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			assertEquals(1, count(st, "SELECT COUNT(*) FROM informix." + table));
		}
	}

	private void verifyDateTimeLifecycle(DataSource ds, Path workDir) throws Exception {
		LocalDate currentMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		LocalDate mMinus2 = currentMonth.minusMonths(2);
		LocalDate mMinus1 = currentMonth.minusMonths(1);
		String table = "pm_logs";
		String pPrev2 = table + "_p" + YM.format(mMinus2);
		String pPrev = table + "_p" + YM.format(mMinus1);

		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			st.execute("CREATE TABLE informix." + table
					+ " (id INTEGER NOT NULL, created_at DATETIME YEAR TO SECOND NOT NULL)" + " FRAGMENT BY EXPRESSION"
					+ " PARTITION " + pPrev2 + " (created_at >= DATETIME(" + mMinus2
					+ " 00:00:00) YEAR TO SECOND AND created_at < DATETIME(" + mMinus1
					+ " 00:00:00) YEAR TO SECOND) IN rootdbs," + " PARTITION " + pPrev + " (created_at >= DATETIME("
					+ mMinus1 + " 00:00:00) YEAR TO SECOND AND created_at < DATETIME(" + currentMonth
					+ " 00:00:00) YEAR TO SECOND) IN rootdbs");
		}

		Path policyFile = workDir.resolve("dt-policies.yaml");
		Files.writeString(policyFile,
				"partitions:\n" + "  - id: ifx-logs\n" + "    table: informix." + table + "\n" + "    interval: MONTH\n"
						+ "    timeZone: UTC\n" + "    ahead: 1\n" + "    nameTemplate: \"" + table
						+ "_p{start:yyyyMM}\"\n",
				StandardCharsets.UTF_8);

		ApplyMaintenanceCommand applyCmd = new ApplyMaintenanceCommand();
		applyCmd.setDataSource(ds);
		applyCmd.setPolicyFile(policyFile.toFile());
		applyCmd.setRunDirectory(workDir.resolve("runs").toFile());
		applyCmd.run();
		assertEquals(PartitionParentApplyResult.Status.APPLIED,
				applyCmd.getPartitionResult().results().getFirst().status(),
				() -> applyCmd.getPartitionResult().results().getFirst().message());

		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			st.execute("INSERT INTO informix." + table + " VALUES (1, DATETIME(" + currentMonth
					+ " 12:30:00) YEAR TO SECOND)");
			assertEquals(1, count(st, "SELECT COUNT(*) FROM informix." + table));
		}
	}

	private void verifyIntervalTableRejected(DataSource ds, Path workDir) throws Exception {
		String table = "pm_auto_interval";
		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			st.execute("CREATE TABLE informix." + table + " (id INTEGER NOT NULL, created_at DATE NOT NULL)"
					+ " FRAGMENT BY RANGE(created_at) INTERVAL(NUMTOYMINTERVAL(1, 'MONTH')) STORE IN(rootdbs)"
					+ " PARTITION p0 VALUES < MDY(1, 1, 2026) IN rootdbs");
		}
		Path policyFile = workDir.resolve("interval-policy.yaml");
		Files.writeString(policyFile, "partitions:\n" + "  - id: ifx-auto\n" + "    table: informix." + table + "\n"
				+ "    interval: MONTH\n" + "    timeZone: UTC\n" + "    ahead: 1\n", StandardCharsets.UTF_8);

		PlanMaintenanceCommand planCmd = new PlanMaintenanceCommand();
		planCmd.setDataSource(ds);
		planCmd.setPolicyFile(policyFile.toFile());
		planCmd.setFailOnProblems(false);
		planCmd.run();
		assertEquals(PartitionPolicyResult.Status.UNSUPPORTED,
				planCmd.getPartitionResult().results().getFirst().status());
	}

	private void verifyLostDetach(DataSource ds, boolean applied, Path workDir) throws Exception {
		LocalDate currentMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		LocalDate mMinus3 = currentMonth.minusMonths(3);
		LocalDate mMinus2 = currentMonth.minusMonths(2);
		LocalDate mMinus1 = currentMonth.minusMonths(1);
		LocalDate mPlus1 = currentMonth.plusMonths(1);

		String table = "pm_lost";
		String pOld = table + "_p" + YM.format(mMinus3);
		String pPrev = table + "_p" + YM.format(mMinus1);
		String pCur = table + "_p" + YM.format(currentMonth);
		String label = "Informix DETACH applied=" + applied + ": ";

		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			dropQuietly(st, "informix." + pOld);
			dropQuietly(st, "informix." + table);
			st.execute("CREATE TABLE informix." + table + " (id INTEGER NOT NULL, created_at DATE NOT NULL)"
					+ " FRAGMENT BY EXPRESSION" + " PARTITION " + pOld + " (created_at >= " + mdy(mMinus3)
					+ " AND created_at < " + mdy(mMinus2) + ") IN rootdbs," + " PARTITION " + pPrev + " (created_at >= "
					+ mdy(mMinus1) + " AND created_at < " + mdy(currentMonth) + ") IN rootdbs," + " PARTITION " + pCur
					+ " (created_at >= " + mdy(currentMonth) + " AND created_at < " + mdy(mPlus1) + ") IN rootdbs");
			st.execute("INSERT INTO informix." + table + " VALUES (1, " + mdy(mMinus3.plusDays(5)) + ")");
			st.execute("INSERT INTO informix." + table + " VALUES (2, " + mdy(mMinus1.plusDays(5)) + ")");

			Path policyFile = workDir.resolve("lost-policy.yaml");
			Files.writeString(policyFile, """
					partitions:
					  - id: ifx-lost
					    table: informix.%s
					    interval: MONTH
					    timeZone: UTC
					    ahead: 0
					    nameTemplate: "%s_p{start:yyyyMM}"
					    retention:
					      months: 1
					    expiry:
					      action: DETACH
					      mode: NORMAL
					      maxPerRun: 1
					""".formatted(table, table), StandardCharsets.UTF_8);

			PartitionParentApplyResult first = applyLost(LostConnection.atCommitAfter(ds, "DETACH PARTITION", applied),
					policyFile, workDir);
			PartitionExpiryResult.Status expectedFirst = applied ? PartitionExpiryResult.Status.VERIFIED_APPLIED
					: PartitionExpiryResult.Status.VERIFIED_NOT_APPLIED;

			PartitionParentApplyResult second = applyLost(ds, policyFile, workDir);
			PartitionExpiryResult.Status expectedSecond = applied ? PartitionExpiryResult.Status.NO_CHANGE
					: PartitionExpiryResult.Status.APPLIED;

			assertAll(() -> assertEquals(expectedFirst, first.expiry().status(), () -> label + first),
					() -> assertEquals(expectedSecond, second.expiry().status(), () -> label + second),
					() -> assertEquals(1, count(st, "SELECT COUNT(*) FROM informix." + pOld), label),
					() -> assertEquals(1, count(st, "SELECT COUNT(*) FROM informix." + table), label));
		} finally {
			try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
				dropQuietly(st, "informix." + pOld);
				dropQuietly(st, "informix." + table);
			}
		}
	}

	private static PartitionParentApplyResult applyLost(DataSource ds, Path policyFile, Path workDir) {
		ApplyMaintenanceCommand apply = new ApplyMaintenanceCommand();
		apply.setDataSource(ds);
		apply.setPolicyFile(policyFile.toFile());
		apply.setRunDirectory(workDir.resolve("runs").toFile());
		apply.setAllowedOperations(Set.of(MaintenanceOperation.PARTITION_DETACH));
		apply.setLockTimeout(Duration.ofSeconds(5));
		apply.setStatementTimeout(Duration.ofSeconds(30));
		try {
			apply.run();
		} catch (CommandException e) {
			// caller asserts the result of a run that did not succeed
		}
		return apply.getPartitionResult().results().getFirst();
	}

	private static void dropQuietly(Statement st, String qualified) {
		try {
			st.execute("DROP TABLE " + qualified);
		} catch (SQLException ignored) {
		}
	}

	private static String mdy(LocalDate d) {
		return "MDY(" + d.getMonthValue() + ", " + d.getDayOfMonth() + ", " + d.getYear() + ")";
	}

	private static int count(Statement st, String sql) throws SQLException {
		try (ResultSet rs = st.executeQuery(sql)) {
			assertTrue(rs.next());
			return rs.getInt(1);
		}
	}

	private static boolean tableExists(Statement st, String owner, String table) throws SQLException {
		try (ResultSet rs = st.executeQuery(
				"SELECT 1 FROM \"informix\".systables WHERE owner = '" + owner + "' AND tabname = '" + table + "'")) {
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

	private static DataSource dataSource(String url, String user, String password) {
		return new DataSource() {
			@Override
			public Connection getConnection() throws SQLException {
				return DriverManager.getConnection(url, user, password);
			}

			@Override
			public Connection getConnection(String username, String pwd) throws SQLException {
				return DriverManager.getConnection(url, username, pwd);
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
