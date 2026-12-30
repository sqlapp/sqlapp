/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.mariadb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mariadb.jdbc.MariaDbDataSource;
import org.testcontainers.mariadb.MariaDBContainer;

import dev.sqlapp.data.db.maintenance.MaintenanceOperation;
import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mariadb.Mariadb10_50;
import dev.sqlapp.data.db.dialect.mariadb.Mariadb11_40;
import dev.sqlapp.data.db.dialect.mariadb.Mariadb11_80;
import dev.sqlapp.data.db.dialect.mariadb.partition.MariadbPartitionApplySupport;
import dev.sqlapp.data.db.dialect.mariadb.partition.MariadbPartitionDdlFactory;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport.FailureKind;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiryResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionParentApplyResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionParentApplyResult.Status;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.db.command.exceptions.CommandException;

/**
 * Partition maintenance on MariaDB 10.5, 11.4 and 11.8 through the plan and
 * apply commands. Covers creation across all supported RANGE keys, MAXVALUE
 * splits, {@code lock_wait_timeout} and {@code max_statement_time} handling,
 * MariaDB 10.5 exchange-based detach with {@code FINALIZE} recovery, MariaDB
 * 10.7+ (11.4 / 11.8) native {@code ALTER TABLE ... CONVERT PARTITION ... TO
 * TABLE}, archive ({@code RENAME TABLE}), drop ({@code DROP TABLE}), view
 * checks and privileges.
 */
class MariadbPartitionMaintenanceDockerTest {

	private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyyMM");

	private static final Set<MaintenanceOperation> ALL_EXPIRY = Set.of(MaintenanceOperation.PARTITION_DETACH,
			MaintenanceOperation.DETACHED_TABLE_ARCHIVE, MaintenanceOperation.DETACHED_TABLE_DROP);

	private static final Set<MaintenanceOperation> DETACH_AND_FINALIZE = Set.of(MaintenanceOperation.PARTITION_DETACH,
			MaintenanceOperation.PARTITION_FINALIZE);

	@TempDir
	Path directory;

	private static MariaDBContainer main;

	private static int tables;

	@BeforeAll
	static void startMain() throws SQLException {
		main = container("mariadb:11.4");
		ReusableTestcontainers.start(main);
		prepareArchiveDb(main);
	}

	@AfterAll
	static void stopMain() {
		if (main != null) {
			ReusableTestcontainers.stop(main);
		}
	}

	/**
	 * A container in UTC. The driver asks for TLS by default, which 10.5 does not
	 * set up by itself, so the test connections do without it.
	 */
	private static MariaDBContainer container(String image) {
		return ReusableTestcontainers.configure(new MariaDBContainer(image).withCommand("--default-time-zone=+00:00")
				.withUrlParam("connectionTimeZone", "UTC").withUrlParam("forceConnectionTimeZoneToSession", "true")
				.withUrlParam("sslMode", "disable"));
	}

	private static void prepareArchiveDb(MariaDBContainer db) throws SQLException {
		try (Connection connection = root(db).getConnection(); Statement sql = connection.createStatement()) {
			sql.execute("CREATE DATABASE IF NOT EXISTS arch");
		}
	}

	private static MariaDbDataSource root(MariaDBContainer db) throws SQLException {
		MariaDbDataSource ds = new MariaDbDataSource();
		ds.setUrl(db.getJdbcUrl());
		ds.setUser("root");
		ds.setPassword(db.getPassword());
		return ds;
	}

	private static MariaDbDataSource user(MariaDBContainer db) throws SQLException {
		MariaDbDataSource ds = new MariaDbDataSource();
		ds.setUrl(db.getJdbcUrl());
		ds.setUser(db.getUsername());
		ds.setPassword(db.getPassword());
		return ds;
	}

	private static LocalDate thisMonth() {
		return LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
	}

	private static String nextTable() {
		return "orders_" + (++tables);
	}

	private static String partition(String table, LocalDate month) {
		return table + "_p" + MONTH.format(month);
	}

	private File writePolicy(String yaml) throws Exception {
		Path file = directory.resolve("policy-" + (++tables) + ".yaml");
		Files.writeString(file, yaml, StandardCharsets.UTF_8);
		return file.toFile();
	}

	private List<String> partitionNames(Connection connection, String table) throws SQLException {
		List<String> names = new ArrayList<>();
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery(
						"SELECT PARTITION_NAME FROM information_schema.PARTITIONS WHERE TABLE_SCHEMA = DATABASE()"
								+ " AND TABLE_NAME = '" + table
								+ "' AND PARTITION_NAME IS NOT NULL ORDER BY PARTITION_ORDINAL_POSITION")) {
			while (rs.next()) {
				names.add(rs.getString(1));
			}
		}
		return names;
	}

	private static long countRows(Connection connection, String tableExpr) throws SQLException {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + tableExpr)) {
			rs.next();
			return rs.getLong(1);
		}
	}

	private static boolean tableExists(Connection connection, String schema, String table) throws SQLException {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = '"
						+ schema + "' AND TABLE_NAME = '" + table + "' AND TABLE_TYPE = 'BASE TABLE'")) {
			rs.next();
			return rs.getLong(1) > 0;
		}
	}

	private static String queryString(Connection connection, String sql) throws SQLException {
		try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery(sql)) {
			return rs.next() ? rs.getString(1) : null;
		}
	}

	private void ageRecordsBackDays(Path runs, int days) throws Exception {
		String oldTimestamp = LocalDate.now(ZoneOffset.UTC).minusDays(days) + "T00:00:00Z";
		try (Stream<Path> walk = Files.walk(runs)) {
			for (Path file : walk.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".json")).toList()) {
				String text = Files.readString(file, StandardCharsets.UTF_8);
				text = text.replaceAll("\"confirmedAt\"\\s*:\\s*\"[^\"]+\"",
						"\"confirmedAt\": \"" + oldTimestamp + "\"");
				Files.writeString(file, text, StandardCharsets.UTF_8);
			}
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "mariadb:10.5", "mariadb:11.4", "mariadb:11.8" })
	void createsDetachesArchivesAndDropsAcrossSupportedVersions(String image) throws Exception {
		MariaDBContainer db = image.equals("mariadb:11.4") ? main : container(image);
		if (db != main) {
			ReusableTestcontainers.start(db);
			prepareArchiveDb(db);
		}
		try {
			MariaDbDataSource ds = root(db);
			boolean expectNativeConvert = !image.equals("mariadb:10.5");
			try (Connection c = ds.getConnection()) {
				Dialect dialect = DialectResolver.getInstance().getDialect(c);
				if (image.equals("mariadb:10.5")) {
					assertEquals(Mariadb10_50.class, dialect.getClass());
				} else if (image.equals("mariadb:11.4")) {
					assertInstanceOf(Mariadb11_40.class, dialect);
				} else {
					assertInstanceOf(Mariadb11_80.class, dialect);
				}
				MariadbPartitionDdlFactory factory = assertInstanceOf(MariadbPartitionDdlFactory.class,
						dialect.createPartitionDdlFactory());
				assertEquals(expectNativeConvert, factory.usesNativeConvert());

				MariadbPartitionApplySupport support = assertInstanceOf(MariadbPartitionApplySupport.class,
						dialect.createPartitionApplySupport());
				DatabaseIdentity identity = support.identify(c);
				assertTrue(identity.systemIdentifier().startsWith("mariadb-server:"),
						"Unexpected identity: " + identity);
			}

			String table = nextTable();
			LocalDate current = thisMonth();
			LocalDate oldMonth = current.minusMonths(4);
			LocalDate prevMonth = current.minusMonths(1);
			LocalDate nextMonth = current.plusMonths(1);
			String oldPart = partition(table, oldMonth);

			try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
				st.execute("CREATE TABLE " + table + " (" + "id BIGINT NOT NULL, " + "created DATE NOT NULL, "
						+ "PRIMARY KEY (id, created), " + "KEY idx_created (created)) "
						+ "PARTITION BY RANGE COLUMNS(created) (" + "PARTITION " + oldPart + " VALUES LESS THAN ('"
						+ oldMonth.plusMonths(1) + "'), " + "PARTITION " + partition(table, prevMonth)
						+ " VALUES LESS THAN ('" + current + "'), " + "PARTITION " + partition(table, current)
						+ " VALUES LESS THAN ('" + nextMonth + "'))");
				st.execute("INSERT INTO " + table + " VALUES (1, '" + oldMonth.plusDays(2) + "'), " + "(2, '"
						+ current.plusDays(1) + "')");
			}

			Path runs = directory.resolve("runs-" + image.replace(':', '-'));
			File policy = writePolicy("""
					partitions:
					  - id: orders-monthly
					    table: test.%s
					    interval: MONTH
					    timeZone: UTC
					    ahead: 2
					    retention:
					      months: 2
					    expiry:
					      action: DETACH
					      mode: NORMAL
					      maxPerRun: 1
					      archive:
					        schema: arch
					        maxPerRun: 1
					      drop:
					        after:
					          days: 1
					        maxPerRun: 1
					""".formatted(table));

			// 1. Plan & write approved plan, then apply creation + detach
			Path planFile = directory.resolve("plan-" + image.replace(':', '-') + ".json");
			PlanMaintenanceCommand planCmd = new PlanMaintenanceCommand();
			planCmd.setDataSource(ds);
			planCmd.setPolicyFile(policy);
			planCmd.setOutputFile(planFile.toFile());
			planCmd.setRunDirectory(runs.toFile());
			planCmd.run();
			assertTrue(Files.exists(planFile));

			ApplyMaintenanceCommand apply1 = new ApplyMaintenanceCommand();
			apply1.setDataSource(ds);
			apply1.setPolicyFile(policy);
			apply1.setApprovedPlanFile(planFile.toFile());
			apply1.setRunDirectory(runs.toFile());
			apply1.setAllowedOperations(ALL_EXPIRY);
			apply1.run();

			PartitionParentApplyResult res1 = apply1.getPartitionResult().results().get(0);
			assertEquals(Status.APPLIED, res1.status(), res1.message());
			assertEquals(PartitionExpiryResult.Status.APPLIED, res1.expiry().status(), res1.expiry().message());
			if (expectNativeConvert) {
				assertTrue(res1.expiry().executedSql().stream().anyMatch(s -> s.contains("CONVERT PARTITION")),
						"Expected CONVERT PARTITION on " + image + ", got: " + res1.expiry().executedSql());
				assertFalse(res1.expiry().executedSql().stream().anyMatch(s -> s.contains("EXCHANGE PARTITION")));
			} else {
				assertTrue(res1.expiry().executedSql().stream().anyMatch(s -> s.contains("EXCHANGE PARTITION")),
						"Expected EXCHANGE PARTITION on 10.5, got: " + res1.expiry().executedSql());
			}

			try (Connection c = ds.getConnection()) {
				List<String> parts = partitionNames(c, table);
				assertFalse(parts.contains(oldPart), "Detached partition should be gone: " + parts);
				assertTrue(parts.contains(partition(table, nextMonth)));
				assertTrue(parts.contains(partition(table, current.plusMonths(2))));
				assertTrue(tableExists(c, "test", oldPart));
				assertEquals(1L, countRows(c, "test." + oldPart));
			}

			// 2. Next run archives the detached table to arch
			ApplyMaintenanceCommand apply2 = new ApplyMaintenanceCommand();
			apply2.setDataSource(ds);
			apply2.setPolicyFile(policy);
			apply2.setRunDirectory(runs.toFile());
			apply2.setAllowedOperations(ALL_EXPIRY);
			apply2.run();

			PartitionParentApplyResult res2 = apply2.getPartitionResult().results().get(0);
			assertEquals(Status.NO_CHANGE, res2.status());
			assertEquals(PartitionExpiryResult.Status.APPLIED, res2.archive().status(), res2.archive().message());

			try (Connection c = ds.getConnection()) {
				assertFalse(tableExists(c, "test", oldPart));
				assertTrue(tableExists(c, "arch", oldPart));
				assertEquals(1L, countRows(c, "arch." + oldPart));
			}

			// 3. Age confirmation record back and run drop
			ageRecordsBackDays(runs, 5);
			ApplyMaintenanceCommand apply3 = new ApplyMaintenanceCommand();
			apply3.setDataSource(ds);
			apply3.setPolicyFile(policy);
			apply3.setRunDirectory(runs.toFile());
			apply3.setAllowedOperations(ALL_EXPIRY);
			apply3.run();

			PartitionParentApplyResult res3 = apply3.getPartitionResult().results().get(0);
			assertEquals(PartitionExpiryResult.Status.APPLIED, res3.drop().status(), res3.drop().message());
			try (Connection c = ds.getConnection()) {
				assertFalse(tableExists(c, "arch", oldPart));
			}
		} finally {
			if (db != main) {
				ReusableTestcontainers.stop(db);
			}
		}
	}

	@ParameterizedTest
	@CsvSource({ "DATE, RANGE COLUMNS(created), MONTH, UTC", "DATETIME, RANGE COLUMNS(created), MONTH, UTC",
			"DATE, RANGE (TO_DAYS(created)), MONTH, UTC", "DATETIME, RANGE (TO_SECONDS(created)), MONTH, UTC",
			"TIMESTAMP, RANGE (UNIX_TIMESTAMP(created)), MONTH, Asia/Tokyo", "DATE, RANGE (YEAR(created)), YEAR, UTC",
			"DATE, RANGE (EXTRACT(YEAR_MONTH FROM created)), MONTH, UTC" })
	void supportsAllRangeKeyForms(String colType, String partitionClause, String interval, String timeZone)
			throws Exception {
		MariaDbDataSource ds = root(main);
		String table = nextTable();
		LocalDate current = thisMonth();
		String firstBound = switch (partitionClause) {
		case "RANGE COLUMNS(created)" -> "'" + current + (colType.equals("DATETIME") ? " 00:00:00" : "") + "'";
		case "RANGE (TO_DAYS(created))" -> Long.toString(current.toEpochDay() + 719528L);
		case "RANGE (TO_SECONDS(created))" -> Long.toString((current.toEpochDay() + 719528L) * 86400L);
		case "RANGE (UNIX_TIMESTAMP(created))" ->
			Long.toString(current.atStartOfDay(java.time.ZoneId.of(timeZone)).toEpochSecond());
		case "RANGE (YEAR(created))" -> Integer.toString(current.getYear());
		case "RANGE (EXTRACT(YEAR_MONTH FROM created))" ->
			Integer.toString(current.getYear() * 100 + current.getMonthValue());
		default -> throw new IllegalStateException(partitionClause);
		};

		try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
			st.execute("CREATE TABLE " + table + " (id BIGINT NOT NULL, created " + colType
					+ " NOT NULL, PRIMARY KEY (id, created)) PARTITION BY " + partitionClause
					+ " (PARTITION p_init VALUES LESS THAN (" + firstBound + "))");
		}

		File policy = writePolicy("""
				partitions:
				  - id: key-test
				    table: test.%s
				    interval: %s
				    timeZone: %s
				    ahead: 1
				""".formatted(table, interval, timeZone));

		ApplyMaintenanceCommand cmd = new ApplyMaintenanceCommand();
		cmd.setDataSource(ds);
		cmd.setPolicyFile(policy);
		cmd.setRunDirectory(directory.resolve("runs-key-" + table).toFile());
		cmd.run();

		PartitionParentApplyResult res = cmd.getPartitionResult().results().get(0);
		assertEquals(Status.APPLIED, res.status(), res.message());
		assertEquals(2, res.executedSql().size(), "Expected current + 1 ahead: " + res.executedSql());
	}

	@Test
	void maxvalueSplitRequiresMoveRowsWhenNonEmptyAndRestoresSessionTimeouts() throws Exception {
		MariaDbDataSource ds = root(main);
		String table = nextTable();
		LocalDate current = thisMonth();
		try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
			st.execute(
					"CREATE TABLE " + table + " (id BIGINT NOT NULL, created DATE NOT NULL, PRIMARY KEY (id, created)) "
							+ "PARTITION BY RANGE COLUMNS(created) (" + "PARTITION p_init VALUES LESS THAN ('" + current
							+ "'), " + "PARTITION pmax VALUES LESS THAN (MAXVALUE))");
			st.execute("INSERT INTO " + table + " VALUES (1, '" + current.plusDays(1) + "')");
		}

		// Without moveRows -> NOT_APPLIED with DEFAULT_PARTITION_HAS_ROWS
		File strictPolicy = writePolicy("""
				partitions:
				  - id: maxval
				    table: test.%s
				    interval: MONTH
				    timeZone: UTC
				    ahead: 1
				""".formatted(table));
		ApplyMaintenanceCommand cmd1 = new ApplyMaintenanceCommand();
		cmd1.setDataSource(ds);
		cmd1.setPolicyFile(strictPolicy);
		cmd1.setRunDirectory(directory.resolve("runs-maxval-1").toFile());
		assertThrows(CommandException.class, cmd1::run);
		assertEquals(Status.NOT_APPLIED, cmd1.getPartitionResult().results().get(0).status());

		// With moveRows + PARTITION_DEFAULT_ROW_MOVE -> APPLIED
		File movePolicy = writePolicy("""
				partitions:
				  - id: maxval
				    table: test.%s
				    interval: MONTH
				    timeZone: UTC
				    ahead: 1
				    defaultPartition:
				      moveRows: true
				      maxRows: 10
				""".formatted(table));
		ApplyMaintenanceCommand cmd2 = new ApplyMaintenanceCommand();
		cmd2.setDataSource(ds);
		cmd2.setPolicyFile(movePolicy);
		cmd2.setRunDirectory(directory.resolve("runs-maxval-2").toFile());
		cmd2.setAllowedOperations(Set.of(MaintenanceOperation.PARTITION_DEFAULT_ROW_MOVE));
		cmd2.run();
		assertEquals(Status.APPLIED, cmd2.getPartitionResult().results().get(0).status());

		try (Connection c = ds.getConnection()) {
			assertEquals(1L, countRows(c, "test." + table));
		}
	}

	@Test
	void enforcesLockWaitTimeoutAndMaxStatementTimeAndRestoresSettings() throws Exception {
		MariaDbDataSource ds = root(main);
		String table = nextTable();
		LocalDate current = thisMonth();
		try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
			st.execute("CREATE TABLE " + table
					+ " (id BIGINT NOT NULL, created DATE NOT NULL, PRIMARY KEY (id, created)) "
					+ "PARTITION BY RANGE COLUMNS(created) (PARTITION p_init VALUES LESS THAN ('" + current + "'))");
		}

		// Verify max_statement_time actually triggers error 1969 and is restored
		MariadbPartitionApplySupport support = new MariadbPartitionApplySupport(true);
		try (Connection c = ds.getConnection()) {
			String beforeLock = queryString(c, "SELECT @@SESSION.lock_wait_timeout");
			String beforeStmt = queryString(c, "SELECT @@SESSION.max_statement_time");

			support.setTimeouts(c, Duration.ofSeconds(1), Duration.ofMillis(200));
			SQLException timeoutEx = assertThrows(SQLException.class, () -> {
				try (Statement st = c.createStatement()) {
					st.executeQuery("SELECT SLEEP(5)");
				}
			});
			assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(timeoutEx),
					"Expected STATEMENT_TIMEOUT, got code=" + timeoutEx.getErrorCode() + " msg="
							+ timeoutEx.getMessage());

			support.runEnded(c);
			assertEquals(beforeLock, queryString(c, "SELECT @@SESSION.lock_wait_timeout"));
			assertEquals(new java.math.BigDecimal(beforeStmt).stripTrailingZeros(),
					new java.math.BigDecimal(queryString(c, "SELECT @@SESSION.max_statement_time"))
							.stripTrailingZeros());
		}

		// Verify lock_wait_timeout triggers LOCK_TIMEOUT when another transaction holds
		// metadata lock
		File policy = writePolicy("""
				partitions:
				  - id: lock-test
				    table: test.%s
				    interval: MONTH
				    timeZone: UTC
				    ahead: 0
				""".formatted(table));
		try (Connection blocker = ds.getConnection()) {
			blocker.setAutoCommit(false);
			try (Statement st = blocker.createStatement()) {
				st.executeQuery("SELECT COUNT(*) FROM " + table).close();
			}
			ApplyMaintenanceCommand cmd = new ApplyMaintenanceCommand();
			cmd.setDataSource(ds);
			cmd.setPolicyFile(policy);
			cmd.setRunDirectory(directory.resolve("runs-lock").toFile());
			cmd.setLockTimeout(Duration.ofSeconds(1));
			cmd.setStatementTimeout(Duration.ofSeconds(10));
			assertThrows(CommandException.class, cmd::run);
			PartitionParentApplyResult res = cmd.getPartitionResult().results().get(0);
			assertEquals(Status.FAILED, res.status());
			assertEquals(FailureKind.LOCK_TIMEOUT, res.failureKind(), res.message());
			blocker.rollback();
		}
	}

	@Test
	void viewBlocksDropAndMissingProcessBlocksExpiry() throws Exception {
		MariaDbDataSource ds = root(main);
		String table = nextTable();
		LocalDate current = thisMonth();
		LocalDate oldMonth = current.minusMonths(4);
		String oldPart = partition(table, oldMonth);
		try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
			st.execute(
					"CREATE TABLE " + table + " (id BIGINT NOT NULL, created DATE NOT NULL, PRIMARY KEY (id, created)) "
							+ "PARTITION BY RANGE COLUMNS(created) (" + "PARTITION " + oldPart + " VALUES LESS THAN ('"
							+ oldMonth.plusMonths(1) + "'), " + "PARTITION " + partition(table, current)
							+ " VALUES LESS THAN ('" + current.plusMonths(1) + "'))");
		}

		Path runs = directory.resolve("runs-view-priv");
		File policy = writePolicy("""
				partitions:
				  - id: view-test
				    table: test.%s
				    interval: MONTH
				    timeZone: UTC
				    ahead: 0
				    retention:
				      months: 2
				    expiry:
				      action: DETACH
				      mode: NORMAL
				      maxPerRun: 1
				      drop:
				        after:
				          days: 1
				        maxPerRun: 1
				""".formatted(table));

		// User without PROCESS cannot detach
		ApplyMaintenanceCommand noPriv = new ApplyMaintenanceCommand();
		noPriv.setDataSource(user(main));
		noPriv.setPolicyFile(policy);
		noPriv.setRunDirectory(runs.toFile());
		noPriv.setAllowedOperations(ALL_EXPIRY);
		assertThrows(CommandException.class, noPriv::run);
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED,
				noPriv.getPartitionResult().results().get(0).expiry().status());

		// Root detaches successfully
		ApplyMaintenanceCommand detach = new ApplyMaintenanceCommand();
		detach.setDataSource(ds);
		detach.setPolicyFile(policy);
		detach.setRunDirectory(runs.toFile());
		detach.setAllowedOperations(ALL_EXPIRY);
		detach.run();
		assertEquals(PartitionExpiryResult.Status.APPLIED,
				detach.getPartitionResult().results().get(0).expiry().status());

		// Create view referencing the detached table -> drop must be refused
		String viewName = "v_" + oldPart;
		try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
			st.execute("CREATE VIEW test." + viewName + " AS SELECT id FROM test." + oldPart);
		}
		ageRecordsBackDays(runs, 5);

		ApplyMaintenanceCommand dropBlocked = new ApplyMaintenanceCommand();
		dropBlocked.setDataSource(ds);
		dropBlocked.setPolicyFile(policy);
		dropBlocked.setRunDirectory(runs.toFile());
		dropBlocked.setAllowedOperations(ALL_EXPIRY);
		assertThrows(CommandException.class, dropBlocked::run);
		PartitionExpiryResult dropRes = dropBlocked.getPartitionResult().results().get(0).drop();
		assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, dropRes.status(), dropRes.message());
		assertTrue(dropRes.message().contains(viewName), dropRes.message());

		try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
			assertTrue(tableExists(c, "test", oldPart));
			st.execute("DROP VIEW test." + viewName);
		}
	}

	@Test
	void mariadb105RecoversInterruptedExchangeDetachWithFinalize() throws Exception {
		MariaDBContainer db = container("mariadb:10.5");
		ReusableTestcontainers.start(db);
		try {
			MariaDbDataSource ds = root(db);
			String table = nextTable();
			LocalDate current = thisMonth();
			LocalDate oldMonth = current.minusMonths(4);
			String oldPart = partition(table, oldMonth);
			try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
				st.execute("CREATE TABLE " + table
						+ " (id BIGINT NOT NULL, created DATE NOT NULL, PRIMARY KEY (id, created)) "
						+ "PARTITION BY RANGE COLUMNS(created) (" + "PARTITION " + oldPart + " VALUES LESS THAN ('"
						+ oldMonth.plusMonths(1) + "'), " + "PARTITION " + partition(table, current)
						+ " VALUES LESS THAN ('" + current.plusMonths(1) + "'))");
				st.execute("INSERT INTO " + table + " VALUES (1, '" + oldMonth.plusDays(1) + "')");
			}

			Path runs = directory.resolve("runs-105-finalize");
			File policyNoFinalize = writePolicy("""
					partitions:
					  - id: finalize-test
					    table: test.%s
					    interval: MONTH
					    timeZone: UTC
					    ahead: 0
					    retention:
					      months: 2
					    expiry:
					      action: DETACH
					      mode: NORMAL
					      maxPerRun: 1
					""".formatted(table));

			// Hold metadata lock on parent so step 3 (LOCK TABLES) times out after CREATE
			// TABLE LIKE + REMOVE PARTITIONING
			try (Connection blocker = ds.getConnection()) {
				blocker.setAutoCommit(false);
				try (Statement st = blocker.createStatement()) {
					st.executeQuery("SELECT COUNT(*) FROM " + table).close();
				}
				ApplyMaintenanceCommand interrupted = new ApplyMaintenanceCommand();
				interrupted.setDataSource(ds);
				interrupted.setPolicyFile(policyNoFinalize);
				interrupted.setRunDirectory(runs.toFile());
				interrupted.setLockTimeout(Duration.ofSeconds(1));
				interrupted.setStatementTimeout(Duration.ofSeconds(5));
				interrupted.setAllowedOperations(DETACH_AND_FINALIZE);
				assertThrows(CommandException.class, interrupted::run);
				assertEquals(PartitionExpiryResult.Status.PENDING_DETACH,
						interrupted.getPartitionResult().results().get(0).expiry().status());
				blocker.rollback();
			}

			// Plan reports DETACH_PENDING
			PlanMaintenanceCommand planPending = new PlanMaintenanceCommand();
			planPending.setDataSource(ds);
			planPending.setPolicyFile(policyNoFinalize);
			planPending.setRunDirectory(runs.toFile());
			planPending.run();
			assertTrue(planPending.getPartitionResult().results().get(0).issues().stream()
					.anyMatch(i -> i.code() == PartitionPlanIssue.Code.DETACH_PENDING));

			// Now finish with finalizePending: true and FINALIZE allowed
			File policyFinalize = writePolicy("""
					partitions:
					  - id: finalize-test
					    table: test.%s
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
					""".formatted(table));
			ApplyMaintenanceCommand finalize = new ApplyMaintenanceCommand();
			finalize.setDataSource(ds);
			finalize.setPolicyFile(policyFinalize);
			finalize.setRunDirectory(runs.toFile());
			finalize.setAllowedOperations(DETACH_AND_FINALIZE);
			finalize.run();

			PartitionParentApplyResult res = finalize.getPartitionResult().results().get(0);
			assertEquals(PartitionExpiryResult.Status.APPLIED, res.recovery().status(), res.recovery().message());
			try (Connection c = ds.getConnection()) {
				assertFalse(partitionNames(c, table).contains(oldPart));
				assertTrue(tableExists(c, "test", oldPart));
				assertEquals(1L, countRows(c, "test." + oldPart));
			}
		} finally {
			ReusableTestcontainers.stop(db);
		}
	}

	/**
	 * A key that is NULL keeps the row in the lowest partition, but the row is not
	 * expired: the detach stops while the partition holds one. 10.5 detaches by
	 * {@code EXCHANGE PARTITION}, 11.4 by {@code CONVERT PARTITION} under
	 * {@code LOCK TABLES}. The column is NULL, or {@code TO_DAYS} of a zero date.
	 */
	@ParameterizedTest
	@CsvSource({ "mariadb:10.5,created,false", "mariadb:11.4,created,false", "mariadb:10.5,TO_DAYS(created),true",
			"mariadb:11.4,TO_DAYS(created),true" })
	void aNullKeyInTheLowestPartitionStopsTheDetach(String image, String key, boolean zeroDate) throws Exception {
		MariaDBContainer db = image.equals("mariadb:11.4") ? main : container(image);
		if (db != main) {
			ReusableTestcontainers.start(db);
		}
		try {
			MariaDbDataSource ds = root(db);
			String table = nextTable();
			LocalDate current = thisMonth();
			LocalDate oldMonth = current.minusMonths(4);
			String oldPart = partition(table, oldMonth);
			boolean columns = !key.contains("(");
			String oldBound = columns ? "'" + oldMonth.plusMonths(1) + "'"
					: "TO_DAYS('" + oldMonth.plusMonths(1) + "')";
			String bound = columns ? "'" + current.plusMonths(1) + "'" : "TO_DAYS('" + current.plusMonths(1) + "')";
			try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
				st.execute("CREATE TABLE test." + table + " (id BIGINT NOT NULL, created DATE"
						+ (zeroDate ? " NOT NULL" : "") + ", KEY (id)) PARTITION BY RANGE"
						+ (columns ? " COLUMNS(" + key + ")" : " (" + key + ")") + " (PARTITION " + oldPart
						+ " VALUES LESS THAN (" + oldBound + "), PARTITION " + partition(table, current)
						+ " VALUES LESS THAN (" + bound + "))");
				st.execute("INSERT INTO test." + table + " VALUES (1, '" + oldMonth.plusDays(3) + "')");
				st.execute("SET SESSION sql_mode = ''");
				st.execute("INSERT INTO test." + table + " VALUES (2, " + (zeroDate ? "'0000-00-00'" : "NULL") + ")");
				assertEquals(2, countRows(c, "test." + table + " PARTITION (" + oldPart + ")"));
			}
			File policy = writePolicy("""
					partitions:
					  - id: %s
					    table: test.%s
					    interval: MONTH
					    timeZone: UTC
					    ahead: 0
					    retention:
					      months: 2
					    expiry:
					      action: DETACH
					      mode: NORMAL
					""".formatted(table, table));
			Path runs = directory.resolve("runs-" + table);
			ApplyMaintenanceCommand stopped = new ApplyMaintenanceCommand();
			stopped.setDataSource(ds);
			stopped.setPolicyFile(policy);
			stopped.setRunDirectory(runs.toFile());
			stopped.setAllowedOperations(ALL_EXPIRY);
			assertThrows(CommandException.class, stopped::run);
			PartitionExpiryResult failed = stopped.getPartitionResult().results().get(0).expiry();
			assertEquals(PartitionExpiryResult.Status.FAILED, failed.status(), failed.message());
			assertTrue(failed.message().contains("partition key is NULL"), failed.message());
			try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
				assertTrue(partitionNames(c, table).contains(oldPart));
				assertEquals(2, countRows(c, "test." + table + " PARTITION (" + oldPart + ")"));
				assertFalse(tableExists(c, "test", oldPart));
				// LOCK TABLES of the detach was ended: another session writes at once
				st.execute("SET SESSION lock_wait_timeout = 2");
				st.execute("INSERT INTO test." + table + " VALUES (3, '" + oldMonth.plusDays(5) + "')");
				st.execute("DELETE FROM test." + table + " WHERE id IN (2, 3)");
			}
			ApplyMaintenanceCommand applied = new ApplyMaintenanceCommand();
			applied.setDataSource(ds);
			applied.setPolicyFile(policy);
			applied.setRunDirectory(runs.toFile());
			applied.setAllowedOperations(ALL_EXPIRY);
			applied.run();
			PartitionExpiryResult detached = applied.getPartitionResult().results().get(0).expiry();
			assertEquals(PartitionExpiryResult.Status.APPLIED, detached.status(), detached.message());
			if (db == main && !columns) {
				// the key is read under the lock of the conversion
				assertTrue(detached.executedSql().stream().anyMatch(q -> q.startsWith("LOCK TABLES")),
						detached.executedSql()::toString);
			}
			try (Connection c = ds.getConnection()) {
				assertFalse(partitionNames(c, table).contains(oldPart));
				assertEquals(1, countRows(c, "test." + oldPart));
			}
		} finally {
			if (db != main) {
				ReusableTestcontainers.stop(db);
			}
		}
	}

	@Test
	void initializesEmptyTableWithHashSubpartitionsAndAddsAheadPartition() throws Exception {
		MariaDbDataSource ds = root(main);
		String table = "init_events_" + (++tables);
		LocalDate month = thisMonth();
		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			sql.execute("CREATE TABLE test." + table + " (id BIGINT NOT NULL, created_at DATETIME NOT NULL,"
					+ " tenant_id INT NOT NULL, PRIMARY KEY (id, created_at, tenant_id)) ENGINE=InnoDB");
		}
		File policyFile = writePolicy("""
				partitions:
				  - id: %s
				    table: test.%s
				    partitionBy: created_at
				    start: %s
				    subpartitionBy:
				      type: HASH
				      column: tenant_id
				      count: 4
				    interval: MONTH
				    timeZone: UTC
				    ahead: 1
				""".formatted(table, table, month.minusMonths(1)));
		File planFile = directory.resolve("mariadb-init-plan.json").toFile();
		File runsDir = directory.resolve("mariadb-init-runs").toFile();

		PlanMaintenanceCommand planCmd = new PlanMaintenanceCommand();
		planCmd.setDataSource(ds);
		planCmd.setPolicyFile(policyFile);
		planCmd.setOutputFile(planFile);
		planCmd.setRunDirectory(runsDir);
		planCmd.run();

		ApplyMaintenanceCommand applyCmd = new ApplyMaintenanceCommand();
		applyCmd.setDataSource(ds);
		applyCmd.setPolicyFile(policyFile);
		applyCmd.setApprovedPlanFile(planFile);
		applyCmd.setRunDirectory(runsDir);
		applyCmd.run();
		assertEquals(Status.APPLIED, applyCmd.getPartitionResult().results().getFirst().status());

		// Non-empty table initialization is rejected with TABLE_NOT_EMPTY
		String nonEmpty = "non_empty_" + (++tables);
		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			sql.execute("CREATE TABLE test." + nonEmpty + " (id BIGINT NOT NULL, created_at DATETIME NOT NULL,"
					+ " PRIMARY KEY (id, created_at)) ENGINE=InnoDB");
			sql.execute("INSERT INTO test." + nonEmpty + " VALUES (1, '2026-06-01 00:00:00')");
		}
		File nonEmptyPolicy = writePolicy("""
				partitions:
				  - id: %s
				    table: test.%s
				    partitionBy: created_at
				    interval: MONTH
				    timeZone: UTC
				    ahead: 1
				""".formatted(nonEmpty, nonEmpty));
		PlanMaintenanceCommand failPlan = new PlanMaintenanceCommand();
		failPlan.setDataSource(ds);
		failPlan.setPolicyFile(nonEmptyPolicy);
		failPlan.setRunDirectory(runsDir);
		assertThrows(CommandException.class, failPlan::run);
		assertTrue(failPlan.getPartitionResult().results().getFirst().issues().stream()
				.anyMatch(i -> i.code() == PartitionPlanIssue.Code.TABLE_NOT_EMPTY));
	}

	@Test
	void initializesEmptyTableWithKeySubpartitionsForUuidAndAddsAheadPartition() throws Exception {
		MariaDbDataSource ds = root(main);
		String table = "init_key_events_" + (++tables);
		LocalDate month = thisMonth();
		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			sql.execute("CREATE TABLE test." + table + " (id BIGINT NOT NULL, created_at DATETIME NOT NULL,"
					+ " tenant_id UUID NOT NULL, PRIMARY KEY (id, created_at, tenant_id)) ENGINE=InnoDB");
		}
		File policyFile = writePolicy("""
				partitions:
				  - id: %s
				    table: test.%s
				    partitionBy: created_at
				    start: %s
				    subpartitionBy:
				      type: HASH
				      column: tenant_id
				      count: 4
				    interval: MONTH
				    timeZone: UTC
				    ahead: 1
				""".formatted(table, table, month.minusMonths(1)));
		File planFile = directory.resolve("mariadb-init-key-plan.json").toFile();
		File runsDir = directory.resolve("mariadb-init-key-runs").toFile();

		PlanMaintenanceCommand planCmd = new PlanMaintenanceCommand();
		planCmd.setDataSource(ds);
		planCmd.setPolicyFile(policyFile);
		planCmd.setOutputFile(planFile);
		planCmd.setRunDirectory(runsDir);
		planCmd.run();

		ApplyMaintenanceCommand applyCmd = new ApplyMaintenanceCommand();
		applyCmd.setDataSource(ds);
		applyCmd.setPolicyFile(policyFile);
		applyCmd.setApprovedPlanFile(planFile);
		applyCmd.setRunDirectory(runsDir);
		applyCmd.run();
		assertEquals(Status.APPLIED, applyCmd.getPartitionResult().results().getFirst().status());

		// Subsequent run with ahead: 2 recognizes existing KEY subpartitions and adds one more period
		File aheadPolicy = writePolicy("""
				partitions:
				  - id: %s
				    table: test.%s
				    partitionBy: created_at
				    subpartitionBy:
				      type: HASH
				      column: tenant_id
				      count: 4
				    interval: MONTH
				    timeZone: UTC
				    ahead: 2
				""".formatted(table, table));
		ApplyMaintenanceCommand aheadCmd = new ApplyMaintenanceCommand();
		aheadCmd.setDataSource(ds);
		aheadCmd.setPolicyFile(aheadPolicy);
		aheadCmd.setRunDirectory(runsDir);
		aheadCmd.run();
		assertEquals(Status.APPLIED, aheadCmd.getPartitionResult().results().getFirst().status());

		try (Connection conn = ds.getConnection();
				Statement st = conn.createStatement();
				ResultSet rs = st.executeQuery("SELECT MAX(SUBPARTITION_METHOD), COUNT(DISTINCT PARTITION_NAME), COUNT(*) "
						+ "FROM information_schema.PARTITIONS WHERE TABLE_SCHEMA = 'test' AND TABLE_NAME = '"
						+ table + "' AND SUBPARTITION_NAME IS NOT NULL")) {
			assertTrue(rs.next());
			assertEquals("KEY", rs.getString(1));
			assertEquals(4, rs.getInt(2));
			assertEquals(16, rs.getInt(3));
		}
	}

	@Test
	void dropsExpiredSubpartitionedPeriodWithDropPartitionAndRejectsDetach() throws Exception {
		MariaDbDataSource ds = root(main);
		String table = "drop_sub_events_" + (++tables);
		LocalDate month = thisMonth();
		LocalDate oldMonth = month.minusMonths(2);
		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			sql.execute("CREATE TABLE test." + table + " (id BIGINT NOT NULL, created_at DATETIME NOT NULL,"
					+ " tenant_id UUID NOT NULL, PRIMARY KEY (id, created_at, tenant_id)) ENGINE=InnoDB");
		}
		File runsDir = directory.resolve("mariadb-drop-sub-runs").toFile();
		File initPolicy = writePolicy("""
				partitions:
				  - id: %s
				    table: test.%s
				    partitionBy: created_at
				    start: %s
				    subpartitionBy:
				      type: HASH
				      column: tenant_id
				      count: 4
				    interval: MONTH
				    timeZone: UTC
				    ahead: 0
				""".formatted(table, table, oldMonth));
		ApplyMaintenanceCommand initCmd = new ApplyMaintenanceCommand();
		initCmd.setDataSource(ds);
		initCmd.setPolicyFile(initPolicy);
		initCmd.setRunDirectory(runsDir);
		initCmd.run();
		assertEquals(Status.APPLIED, initCmd.getPartitionResult().results().getFirst().status());

		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			sql.execute("INSERT INTO test." + table + " VALUES (1, '" + oldMonth
					+ " 12:00:00', '11111111-1111-1111-1111-111111111111')");
			sql.execute("INSERT INTO test." + table + " VALUES (2, '" + month
					+ " 12:00:00', '22222222-2222-2222-2222-222222222222')");
		}

		// DETACH on subpartitioned table is rejected with UNSUPPORTED_OPERATION
		File detachPolicy = writePolicy("""
				partitions:
				  - id: %s
				    table: test.%s
				    partitionBy: created_at
				    subpartitionBy:
				      type: HASH
				      column: tenant_id
				      count: 4
				    interval: MONTH
				    timeZone: UTC
				    ahead: 0
				    retention:
				      months: 1
				    expiry:
				      action: DETACH
				      mode: NORMAL
				""".formatted(table, table));
		PlanMaintenanceCommand detachPlan = new PlanMaintenanceCommand();
		detachPlan.setDataSource(ds);
		detachPlan.setPolicyFile(detachPolicy);
		detachPlan.setRunDirectory(runsDir);
		assertThrows(CommandException.class, detachPlan::run);
		assertTrue(detachPlan.getPartitionResult().results().getFirst().issues().stream()
				.anyMatch(i -> i.code() == PartitionPlanIssue.Code.UNSUPPORTED_OPERATION));

		// DROP_PARTITION drops the expired period + all 4 subpartitions
		File dropPolicy = writePolicy("""
				partitions:
				  - id: %s
				    table: test.%s
				    partitionBy: created_at
				    subpartitionBy:
				      type: HASH
				      column: tenant_id
				      count: 4
				    interval: MONTH
				    timeZone: UTC
				    ahead: 0
				    retention:
				      months: 1
				    expiry:
				      action: DROP_PARTITION
				      maxPerRun: 1
				""".formatted(table, table));
		ApplyMaintenanceCommand dropCmd = new ApplyMaintenanceCommand();
		dropCmd.setDataSource(ds);
		dropCmd.setPolicyFile(dropPolicy);
		dropCmd.setRunDirectory(runsDir);
		dropCmd.setAllowedOperations(Set.of(MaintenanceOperation.PARTITION_DROP));
		dropCmd.run();
		assertEquals(PartitionExpiryResult.Status.APPLIED,
				dropCmd.getPartitionResult().results().getFirst().expiry().status());

		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			try (ResultSet rs = st.executeQuery("SELECT COUNT(DISTINCT PARTITION_NAME), COUNT(*) "
					+ "FROM information_schema.PARTITIONS WHERE TABLE_SCHEMA = 'test' AND TABLE_NAME = '"
					+ table + "' AND SUBPARTITION_NAME IS NOT NULL")) {
				assertTrue(rs.next());
				assertEquals(2, rs.getInt(1));
				assertEquals(8, rs.getInt(2));
			}
			try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM test." + table)) {
				assertTrue(rs.next());
				assertEquals(1, rs.getInt(1));
			}
		}
	}
}
