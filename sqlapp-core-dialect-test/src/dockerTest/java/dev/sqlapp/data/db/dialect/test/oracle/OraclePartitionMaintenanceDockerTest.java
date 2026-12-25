/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.testcontainers.oracle.OracleContainer;

import dev.sqlapp.data.db.maintenance.MaintenanceOperation;
import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiryResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionParentApplyResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult;
import dev.sqlapp.data.db.command.exceptions.CommandException;

import oracle.jdbc.pool.OracleDataSource;

/**
 * Real-engine verification of Oracle partition maintenance
 * ({@code planPartitionMaintenance} / {@code applyPartitionMaintenance}):
 * advance creation on {@code DATE} and {@code TIMESTAMP} keys, splitting a
 * non-empty {@code MAXVALUE} partition, expiry by {@code EXCHANGE PARTITION} +
 * {@code DROP PARTITION}, {@code FINALIZE} recovery of an interrupted detach,
 * and {@code DROP} retirement from run records.
 */
class OraclePartitionMaintenanceDockerTest {

	private static final DateTimeFormatter YM = DateTimeFormatter.ofPattern("yyyyMM");

	private static final OracleContainer ORACLE = ReusableTestcontainers
			.configure(new OracleContainer(OracleTestEnvironment.image()));

	@TempDir
	Path directory;

	@BeforeAll
	static void start() {
		ReusableTestcontainers.start(ORACLE);
	}

	@AfterAll
	static void stop() {
		ReusableTestcontainers.stop(ORACLE);
	}

	private static OracleDataSource dataSource() throws SQLException {
		OracleDataSource ds = new OracleDataSource();
		ds.setURL(ORACLE.getJdbcUrl());
		ds.setUser(ORACLE.getUsername());
		ds.setPassword(ORACLE.getPassword());
		return ds;
	}

	private static String toDate(LocalDate d) {
		return "TO_DATE('" + d + " 00:00:00', 'SYYYY-MM-DD HH24:MI:SS', 'NLS_CALENDAR=GREGORIAN')";
	}

	@Test
	void plansAppliesDetachesAndDropsRetiredPartitions() throws Exception {
		OracleDataSource ds = dataSource();
		LocalDate currentMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		LocalDate mMinus3 = currentMonth.minusMonths(3);
		LocalDate mMinus2 = currentMonth.minusMonths(2);
		LocalDate mMinus1 = currentMonth.minusMonths(1);
		String pOld = "PM_ORDERS_P" + YM.format(mMinus3);
		String pMid = "PM_ORDERS_P" + YM.format(mMinus2);
		String pPrev = "PM_ORDERS_P" + YM.format(mMinus1);

		Path workDir = Files.createTempDirectory(directory, "lifecycle-");
		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			String schema = conn.getMetaData().getUserName().toUpperCase(Locale.ROOT);
			try {
				sql.execute(
						"CREATE TABLE PM_ORDERS (ID NUMBER(10) NOT NULL, CREATED_AT DATE NOT NULL, NOTE VARCHAR2(20))"
								+ " PARTITION BY RANGE (CREATED_AT) (" + " PARTITION " + pOld + " VALUES LESS THAN ("
								+ toDate(mMinus2) + ")," + " PARTITION " + pMid + " VALUES LESS THAN ("
								+ toDate(mMinus1) + ")," + " PARTITION " + pPrev + " VALUES LESS THAN ("
								+ toDate(currentMonth) + "))");
				sql.execute("INSERT INTO PM_ORDERS VALUES (1, " + toDate(mMinus3.plusDays(5)) + ", 'expired')");
				sql.execute("INSERT INTO PM_ORDERS VALUES (2, " + toDate(mMinus1.plusDays(5)) + ", 'kept')");

				File policyFile = workDir.resolve("policy.yaml").toFile();
				Files.writeString(policyFile.toPath(), """
						partitions:
						  - id: orders-monthly
						    table: %s.PM_ORDERS
						    interval: MONTH
						    timeZone: UTC
						    ahead: 1
						    retention:
						      months: 1
						    nameTemplate: "PM_ORDERS_P{start:yyyyMM}"
						    expiry:
						      action: DETACH
						      mode: NORMAL
						      maxPerRun: 1
						      finalizePending: true
						      drop:
						        after:
						          days: 1
						        maxPerRun: 1
						""".formatted(schema), StandardCharsets.UTF_8);

				File planFile = workDir.resolve("plan.json").toFile();
				File runDir = workDir.resolve("runs").toFile();

				// 1. Plan: creates current + next month, detaches pOld
				PlanMaintenanceCommand planCmd = new PlanMaintenanceCommand();
				planCmd.setDataSource(ds);
				planCmd.setPolicyFile(policyFile);
				planCmd.setOutputFile(planFile);
				planCmd.setRunDirectory(runDir);
				planCmd.run();
				PartitionPolicyResult pr = planCmd.getPartitionResult().results().getFirst();
				assertEquals(PartitionPolicyResult.Status.CHANGES, pr.status(), () -> pr.issues().toString());
				assertEquals(2, pr.plan().creates().size(), () -> pr.plan().creates().toString());
				assertEquals(1, pr.plan().expiries().size(), () -> pr.plan().expiries().toString());
				assertEquals(pOld, pr.plan().expiries().getFirst().name());

				// 2. Apply: create + detach via FOR EXCHANGE + EXCHANGE + DROP PARTITION
				ApplyMaintenanceCommand applyCmd = new ApplyMaintenanceCommand();
				applyCmd.setDataSource(ds);
				applyCmd.setPolicyFile(policyFile);
				applyCmd.setApprovedPlanFile(planFile);
				applyCmd.setRunDirectory(runDir);
				applyCmd.setAllowedOperations(
						Set.of(MaintenanceOperation.PARTITION_DETACH, MaintenanceOperation.DETACHED_TABLE_DROP));
				applyCmd.run();
				PartitionParentApplyResult applyResult = applyCmd.getPartitionResult().results().getFirst();
				assertEquals(PartitionParentApplyResult.Status.APPLIED, applyResult.status(),
						() -> applyResult.toString());
				assertNotNull(applyResult.expiry());
				assertEquals(PartitionExpiryResult.Status.APPLIED, applyResult.expiry().status(),
						() -> applyResult.expiry().toString());

				assertEquals(1, count(sql, "SELECT COUNT(*) FROM PM_ORDERS"));
				assertEquals(1, count(sql, "SELECT COUNT(*) FROM " + pOld));

				// Age the detach run record so pOld is eligible for DROP retirement
				ageRecords(runDir.toPath());

				// 3. Re-plan & Apply DROP retirement of pOld
				File planFile2 = workDir.resolve("plan2.json").toFile();
				PlanMaintenanceCommand planCmd2 = new PlanMaintenanceCommand();
				planCmd2.setDataSource(ds);
				planCmd2.setPolicyFile(policyFile);
				planCmd2.setOutputFile(planFile2);
				planCmd2.setRunDirectory(runDir);
				planCmd2.run();

				ApplyMaintenanceCommand dropCmd = new ApplyMaintenanceCommand();
				dropCmd.setDataSource(ds);
				dropCmd.setPolicyFile(policyFile);
				dropCmd.setApprovedPlanFile(planFile2);
				dropCmd.setRunDirectory(runDir);
				dropCmd.setAllowedOperations(
						Set.of(MaintenanceOperation.PARTITION_DETACH, MaintenanceOperation.DETACHED_TABLE_DROP));
				dropCmd.run();
				assertFalse(tableExists(sql, pOld), "Detached table should have been dropped");
			} finally {
				dropQuietly(sql, pOld);
				dropQuietly(sql, "PM_ORDERS");
			}
		}
	}

	@Test
	void splitsMaxValuePartitionAndBlocksUntrackedPendingDetach() throws Exception {
		OracleDataSource ds = dataSource();
		LocalDate currentMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		LocalDate mMinus3 = currentMonth.minusMonths(3);
		LocalDate mMinus2 = currentMonth.minusMonths(2);
		LocalDate mMinus1 = currentMonth.minusMonths(1);
		String pOld = "PM_SPLIT_P" + YM.format(mMinus3);
		String pPrev = "PM_SPLIT_P" + YM.format(mMinus1);
		String pCur = "PM_SPLIT_P" + YM.format(currentMonth);

		Path workDir = Files.createTempDirectory(directory, "split-");
		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			String schema = conn.getMetaData().getUserName().toUpperCase(Locale.ROOT);
			try {
				sql.execute("CREATE TABLE PM_SPLIT (ID NUMBER(10) NOT NULL, CREATED_AT TIMESTAMP NOT NULL)"
						+ " PARTITION BY RANGE (CREATED_AT) (" + " PARTITION " + pOld + " VALUES LESS THAN (TIMESTAMP '"
						+ mMinus2 + " 00:00:00')," + " PARTITION " + pPrev + " VALUES LESS THAN (TIMESTAMP '"
						+ currentMonth + " 00:00:00')," + " PARTITION PMAX VALUES LESS THAN (MAXVALUE))");
				sql.execute("INSERT INTO PM_SPLIT VALUES (1, TIMESTAMP '" + mMinus3.plusDays(3) + " 12:00:00')");
				sql.execute("INSERT INTO PM_SPLIT VALUES (2, TIMESTAMP '" + currentMonth.plusDays(3) + " 12:00:00')");

				File policyFile = workDir.resolve("policy.yaml").toFile();
				Files.writeString(policyFile.toPath(), """
						partitions:
						  - id: split-monthly
						    table: %s.PM_SPLIT
						    interval: MONTH
						    timeZone: UTC
						    ahead: 0
						    retention:
						      months: 1
						    nameTemplate: "PM_SPLIT_P{start:yyyyMM}"
						    defaultPartition:
						      moveRows: true
						      maxRows: 100
						    expiry:
						      action: DETACH
						      mode: NORMAL
						      maxPerRun: 1
						""".formatted(schema), StandardCharsets.UTF_8);

				File planFile = workDir.resolve("plan.json").toFile();
				File runDir = workDir.resolve("runs").toFile();

				PlanMaintenanceCommand planCmd = new PlanMaintenanceCommand();
				planCmd.setDataSource(ds);
				planCmd.setPolicyFile(policyFile);
				planCmd.setOutputFile(planFile);
				planCmd.setRunDirectory(runDir);
				planCmd.run();

				ApplyMaintenanceCommand applyCmd = new ApplyMaintenanceCommand();
				applyCmd.setDataSource(ds);
				applyCmd.setPolicyFile(policyFile);
				applyCmd.setApprovedPlanFile(planFile);
				applyCmd.setRunDirectory(runDir);
				applyCmd.setAllowedOperations(Set.of(MaintenanceOperation.PARTITION_DEFAULT_ROW_MOVE,
						MaintenanceOperation.PARTITION_DETACH, MaintenanceOperation.DETACHED_TABLE_DROP));
				applyCmd.run();

				PartitionParentApplyResult result = applyCmd.getPartitionResult().results().getFirst();
				assertEquals(PartitionParentApplyResult.Status.APPLIED, result.status(), () -> result.toString());
				// Row 2 was moved out of PMAX into pCur; row 1 was detached into pOld
				assertEquals(1, count(sql, "SELECT COUNT(*) FROM PM_SPLIT PARTITION (" + pCur + ")"));
				assertEquals(0, count(sql, "SELECT COUNT(*) FROM PM_SPLIT PARTITION (PMAX)"));
				assertEquals(1, count(sql, "SELECT COUNT(*) FROM " + pOld));
				assertTrue(tableExists(sql, pOld));
			} finally {
				dropQuietly(sql, pOld);
				dropQuietly(sql, "PM_SPLIT");
			}
		}
	}

	@Test
	void detachesAndDropsEmptyDeferredSegmentPartition() throws Exception {
		OracleDataSource ds = dataSource();
		LocalDate currentMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		LocalDate mMinus3 = currentMonth.minusMonths(3);
		LocalDate mMinus2 = currentMonth.minusMonths(2);
		LocalDate mMinus1 = currentMonth.minusMonths(1);
		String pOld = "PM_DEF_P" + YM.format(mMinus3);
		String pPrev = "PM_DEF_P" + YM.format(mMinus1);

		Path workDir = Files.createTempDirectory(directory, "deferred-");
		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			String schema = conn.getMetaData().getUserName().toUpperCase(Locale.ROOT);
			try {
				sql.execute("CREATE TABLE PM_DEFERRED (ID NUMBER(10) NOT NULL, CREATED_AT DATE NOT NULL)"
						+ " SEGMENT CREATION DEFERRED" + " PARTITION BY RANGE (CREATED_AT) (" + " PARTITION " + pOld
						+ " VALUES LESS THAN (" + toDate(mMinus2) + ")," + " PARTITION " + pPrev + " VALUES LESS THAN ("
						+ toDate(currentMonth) + "))");
				// Insert only into pPrev; leave pOld empty so DATA_OBJECT_ID stays NULL
				sql.execute("INSERT INTO PM_DEFERRED VALUES (2, " + toDate(mMinus1.plusDays(5)) + ")");
				// Verify pOld has SEGMENT_CREATED = 'NO' (deferred segment creation)
				try (ResultSet rs = sql.executeQuery("SELECT SEGMENT_CREATED FROM USER_TAB_PARTITIONS"
						+ " WHERE TABLE_NAME = 'PM_DEFERRED' AND PARTITION_NAME = '" + pOld + "'")) {
					assertTrue(rs.next());
					assertEquals("NO", rs.getString(1), "Expected SEGMENT_CREATED = 'NO' for deferred segment");
				}

				File policyFile = workDir.resolve("policy.yaml").toFile();
				Files.writeString(policyFile.toPath(), """
						partitions:
						  - id: deferred-monthly
						    table: %s.PM_DEFERRED
						    interval: MONTH
						    timeZone: UTC
						    ahead: 0
						    retention:
						      months: 1
						    nameTemplate: "PM_DEF_P{start:yyyyMM}"
						    expiry:
						      action: DETACH
						      mode: NORMAL
						      maxPerRun: 1
						      drop:
						        after:
						          days: 1
						        maxPerRun: 1
						""".formatted(schema), StandardCharsets.UTF_8);

				File planFile = workDir.resolve("plan.json").toFile();
				File runDir = workDir.resolve("runs").toFile();

				PlanMaintenanceCommand planCmd = new PlanMaintenanceCommand();
				planCmd.setDataSource(ds);
				planCmd.setPolicyFile(policyFile);
				planCmd.setOutputFile(planFile);
				planCmd.setRunDirectory(runDir);
				planCmd.run();

				ApplyMaintenanceCommand applyCmd = new ApplyMaintenanceCommand();
				applyCmd.setDataSource(ds);
				applyCmd.setPolicyFile(policyFile);
				applyCmd.setApprovedPlanFile(planFile);
				applyCmd.setRunDirectory(runDir);
				applyCmd.setAllowedOperations(
						Set.of(MaintenanceOperation.PARTITION_DETACH, MaintenanceOperation.DETACHED_TABLE_DROP));
				applyCmd.run();

				PartitionParentApplyResult applyResult = applyCmd.getPartitionResult().results().getFirst();
				assertEquals(PartitionParentApplyResult.Status.APPLIED, applyResult.status(),
						() -> applyResult.toString());
				assertNotNull(applyResult.expiry());
				assertEquals(PartitionExpiryResult.Status.APPLIED, applyResult.expiry().status(),
						() -> applyResult.expiry().toString());
				assertEquals(1, count(sql, "SELECT COUNT(*) FROM PM_DEFERRED"));
				assertTrue(tableExists(sql, pOld));
				assertEquals(0, count(sql, "SELECT COUNT(*) FROM " + pOld));

				// Age record and verify DROP retirement finds and drops the empty detached
				// table
				ageRecords(runDir.toPath());
				File planFile2 = workDir.resolve("plan2.json").toFile();
				PlanMaintenanceCommand planCmd2 = new PlanMaintenanceCommand();
				planCmd2.setDataSource(ds);
				planCmd2.setPolicyFile(policyFile);
				planCmd2.setOutputFile(planFile2);
				planCmd2.setRunDirectory(runDir);
				planCmd2.run();

				ApplyMaintenanceCommand dropCmd = new ApplyMaintenanceCommand();
				dropCmd.setDataSource(ds);
				dropCmd.setPolicyFile(policyFile);
				dropCmd.setApprovedPlanFile(planFile2);
				dropCmd.setRunDirectory(runDir);
				dropCmd.setAllowedOperations(
						Set.of(MaintenanceOperation.PARTITION_DETACH, MaintenanceOperation.DETACHED_TABLE_DROP));
				dropCmd.run();
				assertFalse(tableExists(sql, pOld), "Empty deferred-segment detached table should have been dropped");
			} finally {
				dropQuietly(sql, pOld);
				dropQuietly(sql, "PM_DEFERRED");
			}
		}
	}

	/**
	 * Where another session holds the partition, so that the detach stops half way.
	 */
	enum Interruption {
		/** CREATE TABLE ran; EXCHANGE PARTITION cannot get its lock. */
		AFTER_CREATE,
		/** EXCHANGE PARTITION ran; the lock taken before DROP PARTITION times out. */
		AFTER_EXCHANGE
	}

	@ParameterizedTest
	@CsvSource({ "AFTER_CREATE, IMMEDIATE, true", "AFTER_EXCHANGE, IMMEDIATE, true", "AFTER_CREATE, IMMEDIATE, false",
			"AFTER_EXCHANGE, IMMEDIATE, false", "AFTER_CREATE, DEFERRED, false", "AFTER_EXCHANGE, DEFERRED, false" })
	void finishesDetachInterruptedByALock(Interruption interruption, String segment, boolean withRow) throws Exception {
		OracleDataSource ds = dataSource();
		LocalDate currentMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		String pOld = "PM_INT_P" + YM.format(currentMonth.minusMonths(3));
		Path workDir = Files.createTempDirectory(directory, "interrupted-");
		try (Connection conn = ds.getConnection();
				Statement sql = conn.createStatement();
				Connection blocker = ds.getConnection();
				Statement blocking = blocker.createStatement()) {
			try {
				createInterruptTable(sql, segment, currentMonth);
				if (withRow) {
					sql.execute("INSERT INTO PM_INT VALUES (1, " + toDate(currentMonth.minusMonths(3)) + ")");
				}
				File policyFile = interruptPolicy(conn, workDir);
				blocker.setAutoCommit(false);
				String hook = interruption == Interruption.AFTER_CREATE ? " EXCHANGE PARTITION " : "LOCK TABLE ";
				DataSource interrupted = beforeStatement(ds, hook,
						() -> blocking.execute("LOCK TABLE PM_INT PARTITION (" + pOld + ") IN SHARE MODE"));

				PartitionParentApplyResult first = applyInterrupt(interrupted, policyFile, workDir);
				assertEquals(PartitionExpiryResult.Status.PENDING_DETACH, first.expiry().status(),
						() -> first.toString());
				assertTrue(tableExists(sql, pOld));
				assertEquals(1, partitions(sql, pOld));
				blocker.rollback();

				PartitionParentApplyResult second = applyInterrupt(ds, policyFile, workDir);
				assertEquals(PartitionExpiryResult.Status.APPLIED, second.recovery().status(),
						() -> second.recovery().toString());
				assertEquals(0, partitions(sql, pOld));
				assertEquals(withRow ? 1 : 0, count(sql, "SELECT COUNT(*) FROM " + pOld));
				assertEquals(1, count(sql, "SELECT COUNT(*) FROM PM_INT"));
			} finally {
				blocker.rollback();
				dropQuietly(sql, pOld);
				dropQuietly(sql, "PM_INT");
			}
		}
	}

	@Test
	void keepsRowsThatArriveBetweenExchangeAndDrop() throws Exception {
		OracleDataSource ds = dataSource();
		LocalDate currentMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		String pOld = "PM_INT_P" + YM.format(currentMonth.minusMonths(3));
		Path workDir = Files.createTempDirectory(directory, "late-");
		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			try {
				createInterruptTable(sql, "IMMEDIATE", currentMonth);
				String old = toDate(currentMonth.minusMonths(3));
				sql.execute("INSERT INTO PM_INT VALUES (1, " + old + ")");
				File policyFile = interruptPolicy(conn, workDir);
				DataSource late = beforeStatement(ds, "LOCK TABLE ",
						() -> sql.execute("INSERT INTO PM_INT VALUES (9, " + old + ")"));

				PartitionParentApplyResult first = applyInterrupt(late, policyFile, workDir);
				assertEquals(PartitionExpiryResult.Status.PENDING_DETACH, first.expiry().status(),
						() -> first.toString());
				assertEquals(9, count(sql, "SELECT MAX(ID) FROM PM_INT PARTITION (" + pOld + ")"));
				assertEquals(1, count(sql, "SELECT MAX(ID) FROM " + pOld));

				// both have rows: the next run does not choose one of them either
				PartitionParentApplyResult second = applyInterrupt(ds, policyFile, workDir);
				assertFalse(second.recovery().isSuccessful(), () -> second.recovery().toString());
				assertEquals(9, count(sql, "SELECT MAX(ID) FROM PM_INT PARTITION (" + pOld + ")"));
				assertEquals(1, count(sql, "SELECT MAX(ID) FROM " + pOld));
			} finally {
				dropQuietly(sql, pOld);
				dropQuietly(sql, "PM_INT");
			}
		}
	}

	private static void createInterruptTable(Statement sql, String segment, LocalDate currentMonth)
			throws SQLException {
		sql.execute("CREATE TABLE PM_INT (ID NUMBER(10) NOT NULL, CREATED_AT DATE NOT NULL) SEGMENT CREATION " + segment
				+ " PARTITION BY RANGE (CREATED_AT) (PARTITION PM_INT_P" + YM.format(currentMonth.minusMonths(3))
				+ " VALUES LESS THAN (" + toDate(currentMonth.minusMonths(2)) + "), PARTITION PM_INT_P"
				+ YM.format(currentMonth.minusMonths(1)) + " VALUES LESS THAN (" + toDate(currentMonth)
				+ "), PARTITION PM_INT_P" + YM.format(currentMonth) + " VALUES LESS THAN ("
				+ toDate(currentMonth.plusMonths(1)) + "))");
		sql.execute("INSERT INTO PM_INT VALUES (2, " + toDate(currentMonth) + ")");
	}

	private static File interruptPolicy(Connection conn, Path workDir) throws Exception {
		Path policyFile = workDir.resolve("policy.yaml");
		Files.writeString(policyFile, """
				partitions:
				  - id: interrupted
				    table: %s.PM_INT
				    interval: MONTH
				    timeZone: UTC
				    ahead: 0
				    retention:
				      months: 1
				    nameTemplate: "PM_INT_P{start:yyyyMM}"
				    expiry:
				      action: DETACH
				      mode: NORMAL
				      maxPerRun: 1
				      finalizePending: true
				""".formatted(conn.getMetaData().getUserName().toUpperCase(Locale.ROOT)), StandardCharsets.UTF_8);
		return policyFile.toFile();
	}

	private static PartitionParentApplyResult applyInterrupt(DataSource ds, File policyFile, Path workDir) {
		ApplyMaintenanceCommand apply = new ApplyMaintenanceCommand();
		apply.setDataSource(ds);
		apply.setPolicyFile(policyFile);
		apply.setRunDirectory(workDir.resolve("runs").toFile());
		apply.setLockTimeout(Duration.ofSeconds(1));
		apply.setAllowedOperations(
				Set.of(MaintenanceOperation.PARTITION_DETACH, MaintenanceOperation.PARTITION_FINALIZE));
		try {
			apply.run();
		} catch (CommandException e) {
			// the caller asserts the result of a run that did not succeed
		}
		assertNotNull(apply.getPartitionResult());
		return apply.getPartitionResult().results().getFirst();
	}

	private static long partitions(Statement sql, String name) throws SQLException {
		return count(sql, "SELECT COUNT(*) FROM USER_TAB_PARTITIONS WHERE TABLE_NAME = 'PM_INT' AND PARTITION_NAME = '"
				+ name + "'");
	}

	private interface SqlAction {
		void run() throws SQLException;
	}

	/**
	 * Runs the action once, just before the first statement that contains the text.
	 */
	private static DataSource beforeStatement(DataSource ds, String text, SqlAction action) {
		AtomicBoolean done = new AtomicBoolean();
		return proxy(DataSource.class, ds,
				(method, args,
						result) -> result instanceof Connection connection ? proxy(Connection.class, connection,
								(m, a, r) -> r instanceof Statement statement && m.equals("createStatement")
										? proxy(Statement.class, statement, (sm, sa, sr) -> sr, (sm, sa) -> {
											if (sm.equals("execute") && ((String) sa[0]).contains(text)
													&& done.compareAndSet(false, true)) {
												action.run();
											}
										})
										: r,
								(m, a) -> {
								}) : result,
				(method, args) -> {
				});
	}

	private interface After {
		Object apply(String method, Object[] args, Object result);
	}

	private interface Before {
		void accept(String method, Object[] args) throws SQLException;
	}

	private static <T> T proxy(Class<T> type, T target, After after, Before before) {
		return type.cast(Proxy.newProxyInstance(
				type.getClassLoader() == null ? OraclePartitionMaintenanceDockerTest.class.getClassLoader()
						: type.getClassLoader(),
				new Class<?>[] { type }, (p, method, args) -> {
					before.accept(method.getName(), args);
					try {
						return after.apply(method.getName(), args, method.invoke(target, args));
					} catch (InvocationTargetException e) {
						throw e.getCause();
					}
				}));
	}

	private static long count(Statement sql, String query) throws SQLException {
		try (ResultSet rs = sql.executeQuery(query)) {
			assertTrue(rs.next());
			return rs.getLong(1);
		}
	}

	private static boolean tableExists(Statement sql, String tableName) throws SQLException {
		try (ResultSet rs = sql.executeQuery(
				"SELECT COUNT(*) FROM USER_TABLES WHERE TABLE_NAME = '" + tableName.toUpperCase(Locale.ROOT) + "'")) {
			assertTrue(rs.next());
			return rs.getInt(1) > 0;
		}
	}

	private static void ageRecords(Path runDir) throws Exception {
		String oldTime = java.time.Instant.now().minus(java.time.Duration.ofDays(2)).toString();
		try (var stream = Files.walk(runDir)) {
			for (Path file : stream.filter(p -> p.toString().endsWith(".json")).toList()) {
				String text = Files.readString(file, StandardCharsets.UTF_8);
				String aged = text.replaceAll("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?Z", oldTime);
				Files.writeString(file, aged, StandardCharsets.UTF_8);
			}
		}
	}

	private static void dropQuietly(Statement sql, String table) {
		try {
			sql.execute("DROP TABLE " + table + " PURGE");
		} catch (SQLException ignored) {
		}
	}
}
