/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.saphana;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.DockerImageName;

import com.sap.db.jdbcext.DataSourceSAP;
import dev.sqlapp.data.db.maintenance.MaintenanceOperation;
import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.dialect.test.LostConnection;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiryResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionParentApplyResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult;
import dev.sqlapp.data.db.command.exceptions.CommandException;

/**
 * Real-engine verification of SAP HANA 2.0 partition maintenance: planning,
 * applying {@code ADD PARTITION}, {@code PARTITION OTHERS} row-move guard,
 * {@code SECONDDATE}/{@code TIMESTAMP} keys, and retention reporting.
 */
class SapHanaPartitionMaintenanceDockerTest {

	private static final String PASSWORD = "HxeTest9xA";
	private static final String PASSWORD_JSON = "{\"master_password\":\"" + PASSWORD + "\"}";
	private static final GenericContainer<?> HANA = ReusableTestcontainers
			.configure(new GenericContainer<>(DockerImageName.parse("saplabs/hanaexpress:2.00.088.00.20251110.1"))
					// The data stays in the container: HANA stops at a host disk that is 95% full.
					.withCopyToContainer(Transferable.of(PASSWORD_JSON), "/hana/password.json")
					.withCommand("--passwords-url", "file:///hana/password.json", "--agree-to-sap-license",
							"--dont-check-system")
					.withExposedPorts(39041)
					.withCreateContainerCmdModifier(
							command -> command.withHostName("hxehost").getHostConfig().withShmSize(1L << 30))
					.waitingFor(
							Wait.forLogMessage(".*Startup finished.*", 1).withStartupTimeout(Duration.ofMinutes(30))));

	@TempDir
	Path directory;

	@BeforeAll
	static void startContainer() {
		ReusableTestcontainers.start(HANA);
	}

	@AfterAll
	static void stopContainer() {
		ReusableTestcontainers.stop(HANA);
	}

	@Test
	void plansAppliesAndGuardsOthersPartitionOnSapHana2() throws Exception {
		ZoneId tokyo = ZoneId.of("Asia/Tokyo");
		LocalDate currentMonth = LocalDate.now(tokyo).withDayOfMonth(1);
		LocalDate mMinus2 = currentMonth.minusMonths(2);
		LocalDate mMinus1 = currentMonth.minusMonths(1);
		LocalDate mPlus1 = currentMonth.plusMonths(1);

		DataSourceSAP ds = dataSource();
		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			dropQuietly(sql, "DROP SCHEMA HANA_PART_MAINT CASCADE");
			sql.execute("CREATE SCHEMA HANA_PART_MAINT");
			sql.execute("CREATE COLUMN TABLE HANA_PART_MAINT.ORDERS ("
					+ "ID BIGINT NOT NULL, CREATED_AT DATE NOT NULL, NOTE NVARCHAR(50)) "
					+ "PARTITION BY RANGE (CREATED_AT) (" + "PARTITION '" + mMinus2 + "' <= VALUES < '" + mMinus1
					+ "', " + "PARTITION '" + mMinus1 + "' <= VALUES < '" + currentMonth + "', " + "PARTITION OTHERS)");
			// Put one row in OTHERS that belongs to the upcoming currentMonth partition
			sql.execute(
					"INSERT INTO HANA_PART_MAINT.ORDERS VALUES (1, '" + currentMonth.plusDays(3) + "', 'in-others')");

			File policyNoMove = directory.resolve("policy-nomove.yaml").toFile();
			Files.writeString(policyNoMove.toPath(), """
					partitions:
					  - id: orders-monthly
					    table: HANA_PART_MAINT.ORDERS
					    interval: MONTH
					    timeZone: Asia/Tokyo
					    ahead: 1
					    retention:
					      months: 1
					""");

			PlanMaintenanceCommand planBlocked = new PlanMaintenanceCommand();
			planBlocked.setDataSource(ds);
			planBlocked.setPolicyFile(policyNoMove);
			planBlocked.setFailOnProblems(false);
			planBlocked.run();
			PartitionPolicyResult blocked = planBlocked.getPartitionResult().results().getFirst();
			assertEquals(PartitionPolicyResult.Status.VALIDATION_FAILED, blocked.status());
			assertTrue(blocked.issues().stream()
					.anyMatch(i -> i.code() == PartitionPlanIssue.Code.DEFAULT_PARTITION_HAS_ROWS));
			assertEquals(1, blocked.plan().expired().size());

			File policyMove = directory.resolve("policy-move.yaml").toFile();
			Files.writeString(policyMove.toPath(), """
					partitions:
					  - id: orders-monthly
					    table: HANA_PART_MAINT.ORDERS
					    interval: MONTH
					    timeZone: Asia/Tokyo
					    ahead: 1
					    retention:
					      months: 1
					    defaultPartition:
					      moveRows: true
					      maxRows: 100
					""");

			ApplyMaintenanceCommand apply = new ApplyMaintenanceCommand();
			apply.setDataSource(ds);
			apply.setPolicyFile(policyMove);
			apply.setRunDirectory(directory.resolve("runs").toFile());
			apply.setAllowedOperations(Set.of(MaintenanceOperation.PARTITION_DEFAULT_ROW_MOVE));
			apply.run();
			PartitionParentApplyResult applied = apply.getPartitionResult().results().getFirst();
			assertEquals(PartitionParentApplyResult.Status.APPLIED, applied.status());
			assertEquals(2, applied.executedSql().size());

			// Verify row is preserved and partitions exist
			assertEquals(1L, queryLong(sql, "SELECT COUNT(*) FROM HANA_PART_MAINT.ORDERS WHERE ID = 1"));
			assertEquals(5L, queryLong(sql,
					"SELECT COUNT(*) FROM TABLE_PARTITIONS WHERE SCHEMA_NAME = 'HANA_PART_MAINT' AND TABLE_NAME = 'ORDERS'"));

			// Re-planning should be NO_CHANGE
			PlanMaintenanceCommand replan = new PlanMaintenanceCommand();
			replan.setDataSource(ds);
			replan.setPolicyFile(policyMove);
			replan.run();
			assertEquals(PartitionPolicyResult.Status.NO_CHANGE,
					replan.getPartitionResult().results().getFirst().status());
			assertNotNull(mPlus1);
			assertFalse(replan.getPartitionResult().results().getFirst().plan().expired().isEmpty());
		} finally {
			try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
				dropQuietly(sql, "DROP SCHEMA HANA_PART_MAINT CASCADE");
			}
		}
	}

	/**
	 * Verifies SECONDDATE / TIMESTAMP bare column keys (date-only DDL + HOUR
	 * UNSUPPORTED) and HOUR(col) / MONTH(col) / YEAR(col) expression keys on real
	 * SAP HANA 2.0.
	 */
	@Test
	void plansAndAppliesTimestampAndSecondDateAndExpressionKeys() throws Exception {
		ZoneId utc = ZoneOffset.UTC;
		LocalDate currentMonth = LocalDate.now(utc).withDayOfMonth(1);
		LocalDate prevMonth = currentMonth.minusMonths(1);
		LocalDateTime currentHour = LocalDateTime.ofInstant(Instant.now().truncatedTo(ChronoUnit.HOURS), utc);
		LocalDateTime prevHour = currentHour.minusHours(1);
		DateTimeFormatter ym = DateTimeFormatter.ofPattern("uuuuMM", Locale.ROOT);
		DateTimeFormatter ymdh = DateTimeFormatter.ofPattern("uuuuMMddHH", Locale.ROOT);
		DateTimeFormatter ts = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT);

		DataSourceSAP ds = dataSource();
		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			dropQuietly(sql, "DROP SCHEMA HANA_PART_EXPR CASCADE");
			sql.execute("CREATE SCHEMA HANA_PART_EXPR");

			// 1. Bare SECONDDATE and TIMESTAMP columns: MONTH succeeds with date-only DDL;
			// HOUR is UNSUPPORTED
			for (String type : new String[] { "SECONDDATE", "TIMESTAMP" }) {
				String tableName = "EVENTS_" + type;
				sql.execute("CREATE COLUMN TABLE HANA_PART_EXPR." + tableName + " (ID BIGINT NOT NULL, CREATED_AT "
						+ type + " NOT NULL)" + " PARTITION BY RANGE (CREATED_AT) (PARTITION '" + prevMonth
						+ "' <= VALUES < '" + currentMonth + "')");

				File hourPolicy = directory.resolve("bare-hour-" + type + ".yaml").toFile();
				Files.writeString(hourPolicy.toPath(), """
						partitions:
						  - id: bare-hour-%s
						    table: HANA_PART_EXPR.%s
						    interval: HOUR
						    timeZone: UTC
						    ahead: 1
						""".formatted(type.toLowerCase(Locale.ROOT), tableName));
				PlanMaintenanceCommand hourPlan = new PlanMaintenanceCommand();
				hourPlan.setDataSource(ds);
				hourPlan.setPolicyFile(hourPolicy);
				hourPlan.setFailOnProblems(false);
				hourPlan.run();
				PartitionPolicyResult hourRes = hourPlan.getPartitionResult().results().getFirst();
				assertEquals(PartitionPolicyResult.Status.UNSUPPORTED, hourRes.status(),
						() -> hourRes.issues().toString());
				assertTrue(hourRes.issues().stream()
						.anyMatch(i -> i.code() == PartitionPlanIssue.Code.UNSUPPORTED_OPERATION));

				File monthPolicy = directory.resolve("bare-month-" + type + ".yaml").toFile();
				Files.writeString(monthPolicy.toPath(), """
						partitions:
						  - id: bare-month-%s
						    table: HANA_PART_EXPR.%s
						    interval: MONTH
						    timeZone: UTC
						    ahead: 1
						""".formatted(type.toLowerCase(Locale.ROOT), tableName));
				ApplyMaintenanceCommand apply = new ApplyMaintenanceCommand();
				apply.setDataSource(ds);
				apply.setPolicyFile(monthPolicy);
				apply.setRunDirectory(directory.resolve("runs-" + type).toFile());
				apply.run();
				assertEquals(PartitionParentApplyResult.Status.APPLIED,
						apply.getPartitionResult().results().getFirst().status());
				sql.execute("INSERT INTO HANA_PART_EXPR." + tableName + " VALUES (1, '"
						+ ts.format(currentMonth.atTime(12, 34, 56)) + "')");
				assertEquals(1L, queryLong(sql, "SELECT COUNT(*) FROM HANA_PART_EXPR." + tableName));
			}

			// 2. HOUR(CREATED_AT) expression key on TIMESTAMP with PARTITION OTHERS
			sql.execute("CREATE COLUMN TABLE HANA_PART_EXPR.HOURLY_EVENTS"
					+ " (ID BIGINT NOT NULL, CREATED_AT TIMESTAMP NOT NULL)"
					+ " PARTITION BY RANGE (HOUR(CREATED_AT)) (" + "PARTITION '" + ymdh.format(prevHour)
					+ "' <= VALUES < '" + ymdh.format(currentHour) + "', " + "PARTITION OTHERS)");
			sql.execute("INSERT INTO HANA_PART_EXPR.HOURLY_EVENTS VALUES (1, '" + ts.format(currentHour.plusMinutes(15))
					+ "')");

			File hourExprPolicy = directory.resolve("expr-hour.yaml").toFile();
			Files.writeString(hourExprPolicy.toPath(), """
					partitions:
					  - id: hourly-expr
					    table: HANA_PART_EXPR.HOURLY_EVENTS
					    interval: HOUR
					    timeZone: UTC
					    ahead: 1
					    defaultPartition:
					      moveRows: true
					      maxRows: 100
					""");
			ApplyMaintenanceCommand applyHour = new ApplyMaintenanceCommand();
			applyHour.setDataSource(ds);
			applyHour.setPolicyFile(hourExprPolicy);
			applyHour.setRunDirectory(directory.resolve("runs-hour").toFile());
			applyHour.setAllowedOperations(Set.of(MaintenanceOperation.PARTITION_DEFAULT_ROW_MOVE));
			applyHour.run();
			PartitionParentApplyResult hourApplied = applyHour.getPartitionResult().results().getFirst();
			assertEquals(PartitionParentApplyResult.Status.APPLIED, hourApplied.status(), hourApplied::toString);
			assertEquals(2, hourApplied.executedSql().size());
			assertEquals(1L, queryLong(sql, "SELECT COUNT(*) FROM HANA_PART_EXPR.HOURLY_EVENTS WHERE ID = 1"));
			assertEquals(4L, queryLong(sql,
					"SELECT COUNT(*) FROM TABLE_PARTITIONS WHERE SCHEMA_NAME = 'HANA_PART_EXPR' AND TABLE_NAME = 'HOURLY_EVENTS'"));

			PlanMaintenanceCommand replanHour = new PlanMaintenanceCommand();
			replanHour.setDataSource(ds);
			replanHour.setPolicyFile(hourExprPolicy);
			replanHour.run();
			assertEquals(PartitionPolicyResult.Status.NO_CHANGE,
					replanHour.getPartitionResult().results().getFirst().status());

			// 3. MONTH(CREATED_AT) expression key on DATE
			sql.execute("CREATE COLUMN TABLE HANA_PART_EXPR.MONTHLY_ORDERS"
					+ " (ID BIGINT NOT NULL, CREATED_AT DATE NOT NULL)" + " PARTITION BY RANGE (MONTH(CREATED_AT)) ("
					+ "PARTITION " + ym.format(prevMonth) + " <= VALUES < " + ym.format(currentMonth) + ")");
			File monthExprPolicy = directory.resolve("expr-month.yaml").toFile();
			Files.writeString(monthExprPolicy.toPath(), """
					partitions:
					  - id: monthly-expr
					    table: HANA_PART_EXPR.MONTHLY_ORDERS
					    interval: MONTH
					    timeZone: UTC
					    ahead: 1
					""");
			ApplyMaintenanceCommand applyMonth = new ApplyMaintenanceCommand();
			applyMonth.setDataSource(ds);
			applyMonth.setPolicyFile(monthExprPolicy);
			applyMonth.setRunDirectory(directory.resolve("runs-month").toFile());
			applyMonth.run();
			assertEquals(PartitionParentApplyResult.Status.APPLIED,
					applyMonth.getPartitionResult().results().getFirst().status());
			sql.execute("INSERT INTO HANA_PART_EXPR.MONTHLY_ORDERS VALUES (1, '" + currentMonth.plusDays(2) + "')");
			assertEquals(1L, queryLong(sql, "SELECT COUNT(*) FROM HANA_PART_EXPR.MONTHLY_ORDERS"));

			PlanMaintenanceCommand replanMonth = new PlanMaintenanceCommand();
			replanMonth.setDataSource(ds);
			replanMonth.setPolicyFile(monthExprPolicy);
			replanMonth.run();
			assertEquals(PartitionPolicyResult.Status.NO_CHANGE,
					replanMonth.getPartitionResult().results().getFirst().status());

			// 4. YEAR(CREATED_AT) expression key on DATE
			int currentYear = currentMonth.getYear();
			sql.execute("CREATE COLUMN TABLE HANA_PART_EXPR.YEARLY_ORDERS"
					+ " (ID BIGINT NOT NULL, CREATED_AT DATE NOT NULL)" + " PARTITION BY RANGE (YEAR(CREATED_AT)) ("
					+ "PARTITION " + (currentYear - 1) + " <= VALUES < " + currentYear + ")");
			File yearExprPolicy = directory.resolve("expr-year.yaml").toFile();
			Files.writeString(yearExprPolicy.toPath(), """
					partitions:
					  - id: yearly-expr
					    table: HANA_PART_EXPR.YEARLY_ORDERS
					    interval: YEAR
					    timeZone: UTC
					    ahead: 1
					""");
			ApplyMaintenanceCommand applyYear = new ApplyMaintenanceCommand();
			applyYear.setDataSource(ds);
			applyYear.setPolicyFile(yearExprPolicy);
			applyYear.setRunDirectory(directory.resolve("runs-year").toFile());
			applyYear.run();
			assertEquals(PartitionParentApplyResult.Status.APPLIED,
					applyYear.getPartitionResult().results().getFirst().status());
			sql.execute("INSERT INTO HANA_PART_EXPR.YEARLY_ORDERS VALUES (1, '" + currentMonth + "')");
			assertEquals(1L, queryLong(sql, "SELECT COUNT(*) FROM HANA_PART_EXPR.YEARLY_ORDERS"));

			PlanMaintenanceCommand replanYear = new PlanMaintenanceCommand();
			replanYear.setDataSource(ds);
			replanYear.setPolicyFile(yearExprPolicy);
			replanYear.run();
			assertEquals(PartitionPolicyResult.Status.NO_CHANGE,
					replanYear.getPartitionResult().results().getFirst().status());
		} finally {
			try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
				dropQuietly(sql, "DROP SCHEMA HANA_PART_EXPR CASCADE");
			}
		}
	}

	/**
	 * HANA numbers its partitions, so a lost ADD PARTITION is recognized by its
	 * bound. Two partitions are missing and the connection is lost at the last one.
	 */
	@ParameterizedTest
	@CsvSource({ "true, VERIFIED_APPLIED, NO_CHANGE", "false, NEEDS_REVIEW, APPLIED" })
	void readsBackAddPartitionAfterLostConnection(boolean applied, PartitionParentApplyResult.Status expected,
			PartitionParentApplyResult.Status next) throws Exception {
		LocalDate currentMonth = LocalDate.now(ZoneId.of("UTC")).withDayOfMonth(1);
		LocalDate last = currentMonth.plusMonths(1);
		DataSourceSAP ds = dataSource();
		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			dropQuietly(sql, "DROP SCHEMA HANA_PART_LOST CASCADE");
			sql.execute("CREATE SCHEMA HANA_PART_LOST");
			sql.execute("CREATE COLUMN TABLE HANA_PART_LOST.ORDERS (ID BIGINT NOT NULL, CREATED_AT DATE NOT NULL)"
					+ " PARTITION BY RANGE (CREATED_AT) (PARTITION '" + currentMonth.minusMonths(1) + "' <= VALUES < '"
					+ currentMonth + "')");
			Path work = Files.createTempDirectory(directory, "lost-");
			File policyFile = work.resolve("policy.yaml").toFile();
			Files.writeString(policyFile.toPath(), """
					partitions:
					  - id: orders-lost
					    table: HANA_PART_LOST.ORDERS
					    interval: MONTH
					    timeZone: UTC
					    ahead: 1
					""");
			PartitionParentApplyResult first = applyLost(
					LostConnection.atStatement(ds, "ADD PARTITION '" + last + "'", applied, c -> disconnect(ds, c)),
					policyFile, work);
			PartitionParentApplyResult second = applyLost(ds, policyFile, work);
			assertAll(() -> assertEquals(expected, first.status(), () -> first.toString()),
					() -> assertEquals(next, second.status(), () -> second.toString()),
					() -> assertEquals(3L, queryLong(sql, "SELECT COUNT(*) FROM TABLE_PARTITIONS"
							+ " WHERE SCHEMA_NAME = 'HANA_PART_LOST' AND TABLE_NAME = 'ORDERS'")));
		} finally {
			try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
				dropQuietly(sql, "DROP SCHEMA HANA_PART_LOST CASCADE");
			}
		}
	}

	/**
	 * Ends the session on the server. The driver has no abort and does not report
	 * the connection as closed.
	 */
	private static SQLException disconnect(DataSource ds, Connection connection) throws SQLException {
		try (Statement sql = connection.createStatement()) {
			long id = queryLong(sql, "SELECT CURRENT_CONNECTION FROM DUMMY");
			try (Connection admin = ds.getConnection(); Statement kill = admin.createStatement()) {
				kill.execute("ALTER SYSTEM DISCONNECT SESSION '" + id + "'");
			}
			for (int i = 0; i < 50; i++) {
				try {
					sql.execute("SELECT 1 FROM DUMMY");
				} catch (SQLException e) {
					return e;
				}
				Thread.sleep(100);
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		throw new IllegalStateException("The session is still connected");
	}

	/** HANA takes only dates as the bounds of a column with a time of day. */
	@ParameterizedTest
	@ValueSource(strings = { "SECONDDATE", "TIMESTAMP" })
	void addsDailyPartitionsOfColumnWithTime(String type) throws Exception {
		LocalDate today = LocalDate.now(ZoneId.of("UTC"));
		DataSourceSAP ds = dataSource();
		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			dropQuietly(sql, "DROP SCHEMA HANA_PART_DAILY CASCADE");
			sql.execute("CREATE SCHEMA HANA_PART_DAILY");
			sql.execute("CREATE COLUMN TABLE HANA_PART_DAILY.EVENTS (ID BIGINT NOT NULL, CREATED_AT " + type
					+ " NOT NULL) PARTITION BY RANGE (CREATED_AT) (PARTITION '" + today.minusDays(1) + "' <= VALUES < '"
					+ today + "')");
			try {
				Path work = Files.createTempDirectory(directory, "daily-");
				File policyFile = work.resolve("policy.yaml").toFile();
				Files.writeString(policyFile.toPath(), """
						partitions:
						  - id: events-daily
						    table: HANA_PART_DAILY.EVENTS
						    interval: DAY
						    timeZone: UTC
						    ahead: 2
						""");
				PartitionParentApplyResult first = applyLost(ds, policyFile, work);
				assertEquals(PartitionParentApplyResult.Status.APPLIED, first.status(), () -> first.toString());
				sql.execute("INSERT INTO HANA_PART_DAILY.EVENTS VALUES (1, '" + today.plusDays(2) + " 23:59:59')");
				PartitionParentApplyResult second = applyLost(ds, policyFile, work);
				assertEquals(PartitionParentApplyResult.Status.NO_CHANGE, second.status(), () -> second.toString());
			} finally {
				dropQuietly(sql, "DROP SCHEMA HANA_PART_DAILY CASCADE");
			}
		}
	}

	/**
	 * Drops two expired partitions in one run, although HANA numbers the partitions
	 * again after the first, for each form of the key.
	 */
	@ParameterizedTest
	@ValueSource(strings = { "DATE", "TIMESTAMP", "MONTH", "HASH", "MONTH_HASH" })
	void dropsExpiredPartitionsDirectly(String form) throws Exception {
		LocalDate month = LocalDate.now(ZoneId.of("UTC")).withDayOfMonth(1);
		DataSourceSAP ds = dataSource();
		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			dropQuietly(sql, "DROP SCHEMA HANA_PART_DROP CASCADE");
			sql.execute("CREATE SCHEMA HANA_PART_DROP");
			createMonths(sql, form, month);
			for (int i = 0; i < 4; i++) {
				sql.execute("INSERT INTO HANA_PART_DROP.ORDERS VALUES (" + i + ", '" + month.minusMonths(i).plusDays(3)
						+ "')");
			}
			Path work = Files.createTempDirectory(directory, "drop-");
			File policyFile = dropPolicy(work, form.endsWith("HASH"), 5);
			PartitionParentApplyResult refused = applyLost(ds, policyFile, work);
			assertEquals(4L, queryLong(sql, "SELECT COUNT(*) FROM HANA_PART_DROP.ORDERS"), () -> refused.toString());
			PartitionParentApplyResult applied = applyDrop(ds, policyFile, work);
			assertAll(
					() -> assertEquals(PartitionExpiryResult.Status.APPLIED, applied.expiry().status(),
							() -> applied.toString()),
					() -> assertEquals(2, applied.expiry().executedSql().size(), () -> applied.toString()),
					() -> assertEquals(2L, queryLong(sql, "SELECT COUNT(*) FROM HANA_PART_DROP.ORDERS")),
					() -> assertEquals(1L, queryLong(sql, "SELECT MAX(ID) FROM HANA_PART_DROP.ORDERS")),
					() -> assertEquals(2L,
							queryLong(sql, "SELECT COUNT(DISTINCT LEVEL_1_RANGE_MIN_VALUE) FROM TABLE_PARTITIONS"
									+ " WHERE SCHEMA_NAME = 'HANA_PART_DROP' AND TABLE_NAME = 'ORDERS'")));
			PartitionParentApplyResult again = applyDrop(ds, policyFile, work);
			assertEquals(PartitionParentApplyResult.Status.NO_CHANGE, again.status(), () -> again.toString());
			assertEquals(2L, queryLong(sql, "SELECT COUNT(*) FROM HANA_PART_DROP.ORDERS"));
		} finally {
			try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
				dropQuietly(sql, "DROP SCHEMA HANA_PART_DROP CASCADE");
			}
		}
	}

	/** HANA itself drops a partition whose rows are still referenced. */
	@Test
	void keepsPartitionsWithReferencedOrLockedRows() throws Exception {
		LocalDate month = LocalDate.now(ZoneId.of("UTC")).withDayOfMonth(1);
		DataSourceSAP ds = dataSource();
		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			dropQuietly(sql, "DROP SCHEMA HANA_PART_DROP CASCADE");
			sql.execute("CREATE SCHEMA HANA_PART_DROP");
			createMonths(sql, "DATE", month);
			sql.execute("ALTER TABLE HANA_PART_DROP.ORDERS ADD PRIMARY KEY (CREATED_AT, ID)");
			sql.execute("CREATE COLUMN TABLE HANA_PART_DROP.LINES (ORDER_ID BIGINT, ORDER_DATE DATE,"
					+ " FOREIGN KEY (ORDER_DATE, ORDER_ID) REFERENCES HANA_PART_DROP.ORDERS (CREATED_AT, ID))");
			LocalDate old = month.minusMonths(3).plusDays(3);
			sql.execute("INSERT INTO HANA_PART_DROP.ORDERS VALUES (1, '" + old + "')");
			sql.execute("INSERT INTO HANA_PART_DROP.LINES VALUES (1, '" + old + "')");
			Path work = Files.createTempDirectory(directory, "drop-");
			File policyFile = dropPolicy(work, false, 5);
			PartitionParentApplyResult referenced = applyDrop(ds, policyFile, work);
			assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, referenced.expiry().status(),
					() -> referenced.toString());
			assertTrue(referenced.expiry().message().contains("LINES"), () -> referenced.toString());
			assertEquals(1L, queryLong(sql, "SELECT COUNT(*) FROM HANA_PART_DROP.ORDERS"));
			sql.execute("DELETE FROM HANA_PART_DROP.LINES");

			try (Connection writer = ds.getConnection(); Statement write = writer.createStatement()) {
				writer.setAutoCommit(false);
				write.execute("INSERT INTO HANA_PART_DROP.ORDERS VALUES (2, '" + old + "')");
				PartitionParentApplyResult locked = applyDrop(ds, policyFile, work);
				assertEquals(PartitionApplySupport.FailureKind.LOCK_TIMEOUT, locked.expiry().failureKind(),
						() -> locked.toString());
				writer.rollback();
			}
			PartitionParentApplyResult applied = applyDrop(ds, policyFile, work);
			assertEquals(PartitionExpiryResult.Status.APPLIED, applied.expiry().status(), () -> applied.toString());
			assertEquals(0L, queryLong(sql, "SELECT COUNT(*) FROM HANA_PART_DROP.ORDERS"));
		} finally {
			try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
				dropQuietly(sql, "DROP SCHEMA HANA_PART_DROP CASCADE");
			}
		}
	}

	/** A drop whose answer is lost is recognized by the bounds of the partition. */
	@ParameterizedTest
	@CsvSource({ "true, VERIFIED_APPLIED, 3", "false, NEEDS_REVIEW, 4" })
	void readsBackDropPartitionAfterLostConnection(boolean applied, PartitionExpiryResult.Status expected, long left)
			throws Exception {
		LocalDate month = LocalDate.now(ZoneId.of("UTC")).withDayOfMonth(1);
		DataSourceSAP ds = dataSource();
		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			dropQuietly(sql, "DROP SCHEMA HANA_PART_DROP CASCADE");
			sql.execute("CREATE SCHEMA HANA_PART_DROP");
			createMonths(sql, "DATE", month);
			Path work = Files.createTempDirectory(directory, "drop-");
			PartitionParentApplyResult result = applyDrop(
					LostConnection.atStatement(ds, "DROP PARTITION", applied, c -> disconnect(ds, c)),
					dropPolicy(work, false, 1), work);
			assertAll(() -> assertEquals(expected, result.expiry().status(), () -> result.toString()),
					() -> assertEquals(left, queryLong(sql, "SELECT COUNT(*) FROM TABLE_PARTITIONS"
							+ " WHERE SCHEMA_NAME = 'HANA_PART_DROP' AND TABLE_NAME = 'ORDERS'")));
		} finally {
			try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
				dropQuietly(sql, "DROP SCHEMA HANA_PART_DROP CASCADE");
			}
		}
	}

	/** Creates the partitions of this month and of the three months before it. */
	private static void createMonths(Statement sql, String form, LocalDate month) throws SQLException {
		boolean function = form.startsWith("MONTH");
		DateTimeFormatter format = DateTimeFormatter.ofPattern(function ? "uuuuMM" : "uuuu-MM-dd", Locale.ROOT);
		String partitions = IntStream.of(3, 2, 1, 0)
				.mapToObj(i -> "PARTITION '" + format.format(month.minusMonths(i)) + "' <= VALUES < '"
						+ format.format(month.minusMonths(i - 1)) + "'")
				.collect(Collectors.joining(", "));
		sql.execute("CREATE COLUMN TABLE HANA_PART_DROP.ORDERS (ID BIGINT NOT NULL, CREATED_AT "
				+ ("TIMESTAMP".equals(form) ? form : "DATE") + " NOT NULL) PARTITION BY RANGE ("
				+ (function ? "MONTH(CREATED_AT)" : "CREATED_AT") + ") (" + (form.endsWith("HASH")
						? "(" + partitions + ") SUBPARTITION BY HASH (ID) PARTITIONS 2"
						: partitions)
				+ ")");
	}

	private static File dropPolicy(Path work, boolean hash, int maxPerRun) throws Exception {
		File policyFile = work.resolve("policy.yaml").toFile();
		Files.writeString(policyFile.toPath(), """
				partitions:
				  - id: orders-drop
				    table: HANA_PART_DROP.ORDERS
				    interval: MONTH
				    timeZone: UTC
				    ahead: 0
				    retention:
				      months: 1
				    expiry:
				      action: DROP_PARTITION
				      maxPerRun: %d
				%s""".formatted(maxPerRun, hash ? "    partitionBy: CREATED_AT\n    subpartitionBy: {type: HASH, column: ID, count: 2}\n" : ""));
		return policyFile;
	}

	private static PartitionParentApplyResult applyDrop(DataSource ds, File policyFile, Path work) {
		ApplyMaintenanceCommand apply = new ApplyMaintenanceCommand();
		apply.setAllowedOperations(Set.of(MaintenanceOperation.PARTITION_DROP));
		return run(apply, ds, policyFile, work);
	}

	private static PartitionParentApplyResult applyLost(DataSource ds, File policyFile, Path work) {
		return run(new ApplyMaintenanceCommand(), ds, policyFile, work);
	}

	private static PartitionParentApplyResult run(ApplyMaintenanceCommand apply, DataSource ds, File policyFile,
			Path work) {
		apply.setDataSource(ds);
		apply.setPolicyFile(policyFile);
		apply.setRunDirectory(work.resolve("runs").toFile());
		try {
			apply.run();
		} catch (CommandException e) {
			// the caller asserts the result of a run that did not succeed
			if (apply.getPartitionResult() == null) {
				throw e;
			}
		}
		return apply.getPartitionResult().results().getFirst();
	}

	private static DataSourceSAP dataSource() {
		DataSourceSAP ds = new DataSourceSAP();
		ds.setUrl("jdbc:sap://" + HANA.getHost() + ":" + HANA.getMappedPort(39041) + "/?databaseName=HXE");
		ds.setUser("SYSTEM");
		ds.setPassword(PASSWORD);
		return ds;
	}

	private static long queryLong(Statement st, String sql) throws SQLException {
		try (ResultSet rs = st.executeQuery(sql)) {
			assertTrue(rs.next());
			return rs.getLong(1);
		}
	}

	private static void dropQuietly(Statement st, String sql) {
		try {
			st.execute(sql);
		} catch (SQLException ignored) {
		}
	}
}
