/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.vertica;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import dev.sqlapp.data.db.command.maintenance.ApprovedPlanFile;
import dev.sqlapp.data.db.command.maintenance.FileRunRecorder;
import dev.sqlapp.data.db.command.maintenance.PartitionCatalogReader;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.dialect.vertica.Vertica25_1;
import dev.sqlapp.data.db.dialect.vertica.partition.VerticaPartitionApplySupport;
import dev.sqlapp.data.db.maintenance.partition.ExistingPartition;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplier;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplyOptions;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplyResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport;
import dev.sqlapp.data.db.maintenance.partition.PartitionApprovedPlan;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiry;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiryResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionInspector;
import dev.sqlapp.data.db.maintenance.partition.PartitionInterval;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.db.maintenance.partition.PartitionMaintenance;
import dev.sqlapp.data.db.maintenance.partition.PartitionMaintenanceResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionParentApplyResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanOptions;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanReport;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanTargets;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult;
import dev.sqlapp.data.db.maintenance.partition.PlannedPartition;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Table;

/**
 * Docker integration tests for Vertica 25.1.0+ partition maintenance
 * ({@code DROP_PARTITION} and {@code MOVE}).
 */
class VerticaPartitionMaintenanceDockerTest {

	private static final GenericContainer<?> VERTICA = ReusableTestcontainers
			.configure(new GenericContainer<>(DockerImageName.parse("ratiopbc/vertica-ce:v25.1.0-0"))
					.withExposedPorts(5433).waitingFor(Wait.forLogMessage(".*Vertica is now running.*\\n", 1)
							.withStartupTimeout(Duration.ofMinutes(3))));

	@BeforeAll
	static void startContainer() {
		assertNotNull(HookedApplySupport.class);
		assertNotNull(CustomSupportDialect.class);
		ReusableTestcontainers.start(VERTICA);
	}

	@AfterAll
	static void stopContainer() {
		ReusableTestcontainers.stop(VERTICA);
	}

	private Connection open() throws SQLException {
		return open("dbadmin", "");
	}

	private Connection open(String user, String password) throws SQLException {
		String url = "jdbc:vertica://" + VERTICA.getHost() + ":" + VERTICA.getMappedPort(5433) + "/VMart";
		return DriverManager.getConnection(url, user, password);
	}

	private static PartitionApplyOptions applyOptions(PartitionApprovedPlan approved,
			Set<PartitionExpiry.Action> allowed, Duration lockTimeout, Duration statementTimeout) {
		return new PartitionApplyOptions(null, lockTimeout, statementTimeout, Duration.ofSeconds(10), approved, allowed,
				Duration.ofMinutes(5), false);
	}

	private static PartitionApplyOptions applyOptions(PartitionApprovedPlan approved,
			Set<PartitionExpiry.Action> allowed) {
		return applyOptions(approved, allowed, Duration.ofSeconds(5), Duration.ofSeconds(30));
	}

	@FunctionalInterface
	private interface ExpiryHook {
		void run(VerticaPartitionApplySupport base, Connection c, TableIdentity p, PartitionExpiry.Action action,
				PlannedPartition expiry, Duration lockTimeout, Duration statementTimeout, List<String> executed)
				throws SQLException;
	}

	private static final class HookedApplySupport extends VerticaPartitionApplySupport {
		private final ExpiryHook hook;

		HookedApplySupport(ExpiryHook hook) {
			this.hook = hook;
		}

		void superExecuteExpiry(Connection c, TableIdentity p, PartitionExpiry.Action action, PlannedPartition expiry,
				Duration lockTimeout, Duration statementTimeout, List<String> executed) throws SQLException {
			super.executeExpiry(c, p, action, expiry, lockTimeout, statementTimeout, executed);
		}

		@Override
		public void executeExpiry(Connection c, TableIdentity p, PartitionExpiry.Action action, PlannedPartition expiry,
				Duration lockTimeout, Duration statementTimeout, List<String> executed) throws SQLException {
			hook.run(this, c, p, action, expiry, lockTimeout, statementTimeout, executed);
		}
	}

	private static final class CustomSupportDialect extends Vertica25_1 {
		private static final long serialVersionUID = 1L;
		private final PartitionApplySupport customSupport;

		CustomSupportDialect(PartitionApplySupport customSupport) {
			super(() -> null);
			this.customSupport = customSupport;
		}

		@Override
		public PartitionApplySupport createPartitionApplySupport() {
			return customSupport;
		}
	}

	private static Dialect dialectWithCustomSupport(ExpiryHook hook) {
		return new CustomSupportDialect(new HookedApplySupport(hook));
	}

	/**
	 * Both hours of a daylight saving overlap have one key, whose bound must hold
	 * the rows of both.
	 */
	@Test
	void boundOfOverlapHourHoldsRowsOfBothHours() throws Exception {
		String schema = "sqlapp_pm_dst";
		try (Connection conn = open(); Statement st = conn.createStatement()) {
			st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
			st.execute("CREATE SCHEMA " + schema);
			st.execute("CREATE TABLE " + schema + ".events (id INT NOT NULL, ts TIMESTAMPTZ NOT NULL)"
					+ " PARTITION BY date_trunc('hour', ts AT TIME ZONE 'Europe/Berlin')");
			List<Instant> rows = List.of(Instant.parse("2025-10-26T00:30:00Z"), Instant.parse("2025-10-26T01:30:00Z"));
			for (Instant row : rows) {
				st.execute(
						"INSERT INTO " + schema + ".events VALUES (1, '" + row.toString().replace("Z", "+00") + "')");
			}
			Dialect dialect = DialectResolver.getInstance().getDialect(conn);
			PartitionPolicy policy = new PartitionPolicy("v-dst", schema, "events", PartitionInterval.HOUR,
					ZoneId.of("Europe/Berlin"), null, 2, null, PartitionExpiry.dropPartition(1));
			Catalog catalog = PartitionCatalogReader.read(conn, dialect, List.of(policy));
			Table table = catalog.getSchemas().get(schema).getTables().get("events");
			List<ExistingPartition> partitions = dialect.createPartitionInspector().partitionsOf(table, List.of(table));
			assertEquals(1, partitions.size(), () -> partitions.toString());
			Instant lower = ((OffsetDateTime) partitions.getFirst().bound().lower().getFirst().value()).toInstant();
			Instant upper = ((OffsetDateTime) partitions.getFirst().bound().upper().getFirst().value()).toInstant();
			for (Instant row : rows) {
				assertTrue(!row.isBefore(lower) && row.isBefore(upper), () -> row + " not in " + partitions);
			}
			st.execute("DROP SCHEMA " + schema + " CASCADE");
		}
	}

	@Test
	void plansAppliesDropWithApprovedPlanAndHandlesLateInserts(@TempDir Path runsDir) throws Exception {
		String schema = "sqlapp_pm_drop";
		try (Connection conn = open(); Statement st = conn.createStatement()) {
			st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
			st.execute("CREATE SCHEMA " + schema);
			st.execute("CREATE TABLE " + schema + ".events (id INT NOT NULL, ts TIMESTAMP NOT NULL)"
					+ " PARTITION BY date_trunc('month', ts)");

			ZonedDateTime nowUtc = ZonedDateTime.now(ZoneId.of("UTC"));
			ZonedDateTime oldMonth1 = nowUtc.minusMonths(4).withDayOfMonth(15);
			ZonedDateTime oldMonth2 = nowUtc.minusMonths(3).withDayOfMonth(15);
			ZonedDateTime currentMonth = nowUtc.withDayOfMonth(1);
			ZonedDateTime nextMonth = nowUtc.plusMonths(1).withDayOfMonth(1);
			DateTimeFormatter tsFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
			String expectedDropKey = oldMonth1.withDayOfMonth(1).withHour(0).withMinute(0).withSecond(0).format(tsFmt);

			st.execute("INSERT INTO " + schema + ".events VALUES (1, '" + oldMonth1.format(tsFmt) + "')");
			st.execute("INSERT INTO " + schema + ".events VALUES (2, '" + oldMonth2.format(tsFmt) + "')");
			st.execute("INSERT INTO " + schema + ".events VALUES (3, '" + currentMonth.format(tsFmt) + "')");

			Dialect dialect = DialectResolver.getInstance().getDialect(conn);
			PartitionPolicy policy = new PartitionPolicy("v-drop", schema, "events", PartitionInterval.MONTH,
					ZoneId.of("UTC"), null, 2, null, PartitionExpiry.dropPartition(1));

			PartitionInspector inspector = dialect.createPartitionInspector();
			PartitionApplySupport support = dialect.createPartitionApplySupport();
			Catalog catalog = PartitionCatalogReader.read(conn, dialect, List.of(policy));
			PartitionMaintenanceResult planned = PartitionMaintenance.plan(catalog, List.of(policy),
					new PartitionPlanOptions(dialect, inspector.observe(conn), Instant.now(), null,
							PartitionKey.resolver(conn, support)));
			PartitionPolicyResult pr = planned.results().getFirst();
			assertEquals(PartitionPolicyResult.Status.CHANGES, pr.status(), () -> pr.issues().toString());
			assertEquals(1, pr.plan().expiries().size());
			assertEquals(expectedDropKey, pr.plan().expiries().getFirst().name());
			assertTrue(pr.issues().stream().anyMatch(i -> i.code() == PartitionPlanIssue.Code.IN_JVM_RUN_LOCK));

			TableIdentity parent = support.resolveTable(conn, schema, "events");
			assertNotNull(parent.uid());
			String planJson = PartitionPlanReport.toJson(planned,
					new PartitionPlanTargets(support.identify(conn), Map.of(policy.id(), parent), Map.of()));
			PartitionApprovedPlan approved = ApprovedPlanFile.read(planJson);

			// Active-period INSERT between plan and apply must NOT invalidate the approved
			// plan
			st.execute("INSERT INTO " + schema + ".events VALUES (4, '" + nextMonth.format(tsFmt) + "')");

			PartitionApplyResult applied = new PartitionApplier(Clock.systemUTC()).apply(conn, this::open, dialect,
					List.of(policy), applyOptions(approved, Set.of(PartitionExpiry.Action.DROP_PARTITION)),
					(c, p) -> PartitionCatalogReader.read(c, dialect, p), new FileRunRecorder(runsDir));
			assertTrue(applied.isSuccessful(), () -> applied.results().toString());
			assertEquals(PartitionExpiryResult.Status.APPLIED, applied.results().getFirst().expiry().status());
			assertEquals(3L, countRows(conn, schema + ".events"));

			// Late-arriving INSERT into the dropped period recreates the partition; next
			// run drops it
			st.execute("INSERT INTO " + schema + ".events VALUES (5, '" + oldMonth1.format(tsFmt) + "')");
			assertEquals(4L, countRows(conn, schema + ".events"));

			PartitionApplyResult nextRun = new PartitionApplier(Clock.systemUTC()).apply(conn, this::open, dialect,
					List.of(policy), applyOptions(null, Set.of(PartitionExpiry.Action.DROP_PARTITION)),
					(c, p) -> PartitionCatalogReader.read(c, dialect, p), new FileRunRecorder(runsDir));
			assertTrue(nextRun.isSuccessful(), () -> nextRun.results().toString());
			assertEquals(3L, countRows(conn, schema + ".events"));
		}
	}

	@Test
	void movesExpiredPartitionAndRejectsTargetReplacement(@TempDir Path runsDir) throws Exception {
		String schema = "sqlapp_pm_move";
		try (Connection conn = open(); Statement st = conn.createStatement()) {
			st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
			st.execute("CREATE SCHEMA " + schema);
			st.execute("CREATE TABLE " + schema + ".src (id INT NOT NULL, ts TIMESTAMP NOT NULL)"
					+ " PARTITION BY date_trunc('month', ts)");
			st.execute("CREATE TABLE " + schema + ".dst (id INT NOT NULL, ts TIMESTAMP NOT NULL)"
					+ " PARTITION BY date_trunc('month', ts)");

			ZonedDateTime nowUtc = ZonedDateTime.now(ZoneId.of("UTC"));
			ZonedDateTime oldMonth = nowUtc.minusMonths(4).withDayOfMonth(10);
			ZonedDateTime currentMonth = nowUtc.withDayOfMonth(1);
			DateTimeFormatter tsFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

			st.execute("INSERT INTO " + schema + ".src VALUES (1, '" + oldMonth.format(tsFmt) + "')");
			st.execute("INSERT INTO " + schema + ".src VALUES (2, '" + oldMonth.format(tsFmt) + "')");
			st.execute("INSERT INTO " + schema + ".src VALUES (3, '" + currentMonth.format(tsFmt) + "')");

			Dialect dialect = DialectResolver.getInstance().getDialect(conn);
			PartitionPolicy policy = new PartitionPolicy("v-move", schema, "src", PartitionInterval.MONTH,
					ZoneId.of("UTC"), null, 2, null, PartitionExpiry.move(schema + ".dst", 1));

			PartitionInspector inspector = dialect.createPartitionInspector();
			PartitionApplySupport support = dialect.createPartitionApplySupport();
			Catalog catalog = PartitionCatalogReader.read(conn, dialect, List.of(policy));
			PartitionMaintenanceResult planned = PartitionMaintenance.plan(catalog, List.of(policy),
					new PartitionPlanOptions(dialect, inspector.observe(conn), Instant.now(), null,
							PartitionKey.resolver(conn, support)));
			assertEquals(PartitionPolicyResult.Status.CHANGES, planned.results().getFirst().status(),
					() -> planned.results().getFirst().issues().toString());

			TableIdentity parent = support.resolveTable(conn, schema, "src");
			String planJson = PartitionPlanReport.toJson(planned,
					new PartitionPlanTargets(support.identify(conn), Map.of(policy.id(), parent), Map.of()));
			PartitionApprovedPlan approved = ApprovedPlanFile.read(planJson);

			// Replace target table (new table_id) -> approved plan MUST be rejected
			st.execute("DROP TABLE " + schema + ".dst");
			st.execute("CREATE TABLE " + schema + ".dst (id INT NOT NULL, ts TIMESTAMP NOT NULL)"
					+ " PARTITION BY date_trunc('month', ts)");

			PartitionApplyResult rejected = new PartitionApplier(Clock.systemUTC()).apply(conn, this::open, dialect,
					List.of(policy), applyOptions(approved, Set.of(PartitionExpiry.Action.MOVE)),
					(c, p) -> PartitionCatalogReader.read(c, dialect, p), new FileRunRecorder(runsDir));
			assertFalse(rejected.isSuccessful());
			assertEquals(PartitionParentApplyResult.Status.NOT_APPLIED, rejected.results().getFirst().status(),
					() -> rejected.results().toString());

			// Re-plan and apply MOVE -> succeeds, 2 rows moved to dst, 1 remains in src
			PartitionApplyResult applied = new PartitionApplier(Clock.systemUTC()).apply(conn, this::open, dialect,
					List.of(policy), applyOptions(null, Set.of(PartitionExpiry.Action.MOVE)),
					(c, p) -> PartitionCatalogReader.read(c, dialect, p), new FileRunRecorder(runsDir));
			assertTrue(applied.isSuccessful(), () -> applied.results().toString());
			assertEquals(PartitionExpiryResult.Status.APPLIED, applied.results().getFirst().expiry().status());
			assertEquals(1L, countRows(conn, schema + ".src"));
			assertEquals(2L, countRows(conn, schema + ".dst"));
		}
	}

	@Test
	void disconnectBeforeDropFollowedByMergeoutReturnsNeedsReview(@TempDir Path runsDir) throws Exception {
		String schema = "sqlapp_pm_mergeout";
		try (Connection conn = open(); Statement st = conn.createStatement()) {
			st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
			st.execute("CREATE SCHEMA " + schema);
			st.execute("CREATE TABLE " + schema + ".events (id INT NOT NULL, ts TIMESTAMP NOT NULL)"
					+ " PARTITION BY date_trunc('month', ts)");

			ZonedDateTime nowUtc = ZonedDateTime.now(ZoneId.of("UTC"));
			ZonedDateTime oldMonth = nowUtc.minusMonths(4).withDayOfMonth(10);
			DateTimeFormatter tsFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
			// 4 separate inserts -> 4 ROS containers so mergeout produces a strictly newer
			// ros_id
			for (int i = 1; i <= 4; i++) {
				st.execute("INSERT INTO " + schema + ".events VALUES (" + i + ", '" + oldMonth.format(tsFmt) + "')");
			}

			Dialect realDialect = DialectResolver.getInstance().getDialect(conn);
			PartitionPolicy policy = new PartitionPolicy("v-mergeout", schema, "events", PartitionInterval.MONTH,
					ZoneId.of("UTC"), null, 2, null, PartitionExpiry.dropPartition(1));

			Dialect disconnectBeforeDropWithMergeout = dialectWithCustomSupport(
					(base, c, p, action, expiry, lockTimeout, statementTimeout, executed) -> {
						// Simulate disconnect BEFORE DROP runs, while mergeout consolidates ROS
						// containers
						try (Connection tmConn = open(); Statement tmSt = tmConn.createStatement()) {
							tmSt.execute("SELECT DO_TM_TASK('mergeout', '" + schema + ".events')");
						}
						throw new SQLNonTransientConnectionException("Simulated disconnect before DROP", "08006");
					});
			try (Connection c = open()) {
				PartitionApplyResult res = new PartitionApplier(Clock.systemUTC()).apply(c, this::open,
						disconnectBeforeDropWithMergeout, List.of(policy),
						applyOptions(null, Set.of(PartitionExpiry.Action.DROP_PARTITION)),
						(cn, p) -> PartitionCatalogReader.read(cn, realDialect, p), new FileRunRecorder(runsDir));
				assertFalse(res.isSuccessful());
				assertEquals(PartitionExpiryResult.Status.NEEDS_REVIEW, res.results().getFirst().expiry().status(),
						() -> res.results().toString());
			}
			// All 4 rows must still be present
			assertEquals(4L, countRows(conn, schema + ".events"));
		}
	}

	@Test
	void thirdPartyDropBeforeSqlappDropFailsInsteadOfVerifiedApplied(@TempDir Path runsDir) throws Exception {
		String schema = "sqlapp_pm_noop";
		try (Connection conn = open(); Statement st = conn.createStatement()) {
			st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
			st.execute("CREATE SCHEMA " + schema);
			st.execute("CREATE TABLE " + schema + ".events (id INT NOT NULL, ts TIMESTAMP NOT NULL)"
					+ " PARTITION BY date_trunc('month', ts)");

			ZonedDateTime nowUtc = ZonedDateTime.now(ZoneId.of("UTC"));
			ZonedDateTime oldMonth = nowUtc.minusMonths(4).withDayOfMonth(10);
			DateTimeFormatter tsFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
			String key = oldMonth.withDayOfMonth(1).withHour(0).withMinute(0).withSecond(0).format(tsFmt);
			st.execute("INSERT INTO " + schema + ".events VALUES (1, '" + oldMonth.format(tsFmt) + "')");

			Dialect realDialect = DialectResolver.getInstance().getDialect(conn);
			PartitionPolicy policy = new PartitionPolicy("v-noop", schema, "events", PartitionInterval.MONTH,
					ZoneId.of("UTC"), null, 2, null, PartitionExpiry.dropPartition(1));

			Dialect thirdPartyDropsFirst = dialectWithCustomSupport(
					(base, c, p, action, expiry, lockTimeout, statementTimeout, executed) -> {
						try (Connection other = open(); Statement ost = other.createStatement()) {
							ost.executeQuery("SELECT DROP_PARTITIONS('\"" + schema + "\".\"events\"', '" + key + "', '"
									+ key + "', false)");
						}
						// Now sqlapp runs DROP_PARTITIONS and receives "Partition does not exist"
						((HookedApplySupport) base).superExecuteExpiry(c, p, action, expiry, lockTimeout,
								statementTimeout, executed);
					});
			try (Connection c = open()) {
				PartitionApplyResult res = new PartitionApplier(Clock.systemUTC()).apply(c, this::open,
						thirdPartyDropsFirst, List.of(policy),
						applyOptions(null, Set.of(PartitionExpiry.Action.DROP_PARTITION)),
						(cn, p) -> PartitionCatalogReader.read(cn, realDialect, p), new FileRunRecorder(runsDir));
				assertFalse(res.isSuccessful());
				assertEquals(PartitionExpiryResult.Status.FAILED, res.results().getFirst().expiry().status(),
						() -> res.results().toString());
				assertEquals(PartitionApplySupport.FailureKind.DDL_ERROR,
						res.results().getFirst().expiry().failureKind(), () -> res.results().toString());
			}
		}
	}

	@Test
	void restoresPriorSessionTimeoutsForAdminAndCappedUser(@TempDir Path runsDir) throws Exception {
		String schema = "sqlapp_pm_sess";
		try (Connection admin = open(); Statement st = admin.createStatement()) {
			st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
			st.execute("DROP USER IF EXISTS pm_capped_user CASCADE");
			st.execute("CREATE SCHEMA " + schema);
			st.execute("CREATE TABLE " + schema + ".events (id INT NOT NULL, ts TIMESTAMP NOT NULL)"
					+ " PARTITION BY date_trunc('month', ts)");
			st.execute("CREATE USER pm_capped_user IDENTIFIED BY 'cap_pass_123' RUNTIMECAP '10 minutes'");
			st.execute("GRANT USAGE ON SCHEMA " + schema + " TO pm_capped_user");
			st.execute("GRANT SELECT, TRUNCATE ON " + schema + ".events TO pm_capped_user");

			ZonedDateTime nowUtc = ZonedDateTime.now(ZoneId.of("UTC"));
			DateTimeFormatter tsFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
			st.execute("INSERT INTO " + schema + ".events VALUES (1, '"
					+ nowUtc.minusMonths(5).withDayOfMonth(5).format(tsFmt) + "')");
			st.execute("INSERT INTO " + schema + ".events VALUES (2, '"
					+ nowUtc.minusMonths(4).withDayOfMonth(5).format(tsFmt) + "')");

			Dialect dialect = DialectResolver.getInstance().getDialect(admin);
			PartitionPolicy policy = new PartitionPolicy("v-sess", schema, "events", PartitionInterval.MONTH,
					ZoneId.of("UTC"), null, 2, null, PartitionExpiry.dropPartition(1));

			// Case A: Admin connection with custom RUNTIMECAP 7 minutes & LockTimeout 77s
			try (Connection adminConn = open(); Statement ast = adminConn.createStatement()) {
				ast.execute("SET SESSION RUNTIMECAP '7 minutes'");
				ast.execute("ALTER SESSION SET LockTimeout = 77");
				PartitionApplyResult resA = new PartitionApplier(Clock.systemUTC()).apply(adminConn, this::open,
						dialect, List.of(policy), applyOptions(null, Set.of(PartitionExpiry.Action.DROP_PARTITION)),
						(cn, p) -> PartitionCatalogReader.read(cn, dialect, p), new FileRunRecorder(runsDir));
				assertTrue(resA.isSuccessful(), () -> resA.results().toString());
				assertFalse(adminConn.isClosed(), "Admin connection must remain open");
				assertEquals("00:07", readRuntimeCap(adminConn));
				assertEquals("77|SESSION", readLockTimeout(adminConn));
			}

			// Case B: User with 10-minute RUNTIMECAP ceiling, session set to 7 minutes &
			// LockTimeout 77s,
			// and statementTimeout (20 minutes) exceeding user ceiling
			try (Connection userConn = open("pm_capped_user", "cap_pass_123");
					Statement ust = userConn.createStatement()) {
				ust.execute("SET SESSION RUNTIMECAP '7 minutes'");
				ust.execute("ALTER SESSION SET LockTimeout = 77");
				PartitionApplyResult resB = new PartitionApplier(Clock.systemUTC()).apply(userConn,
						() -> open("pm_capped_user", "cap_pass_123"), dialect, List.of(policy),
						applyOptions(null, Set.of(PartitionExpiry.Action.DROP_PARTITION), Duration.ofSeconds(5),
								Duration.ofMinutes(20)),
						(cn, p) -> PartitionCatalogReader.read(cn, dialect, p), new FileRunRecorder(runsDir));
				assertTrue(resB.isSuccessful(), () -> resB.results().toString());
				assertFalse(userConn.isClosed(), "Capped user connection must remain open");
				assertEquals("00:07", readRuntimeCap(userConn));
				assertEquals("77|SESSION", readLockTimeout(userConn));
			}
		}
	}

	@Test
	void recognizesSchemaUsageGrantedToPublic(@TempDir Path runsDir) throws Exception {
		String schema = "sqlapp_pm_pub";
		try (Connection admin = open(); Statement st = admin.createStatement()) {
			st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
			st.execute("DROP USER IF EXISTS pm_pub_user CASCADE");
			st.execute("CREATE SCHEMA " + schema);
			st.execute("GRANT USAGE ON SCHEMA " + schema + " TO PUBLIC");
			st.execute("CREATE TABLE " + schema + ".events (id INT NOT NULL, ts TIMESTAMP NOT NULL)"
					+ " PARTITION BY date_trunc('month', ts)");
			st.execute("CREATE USER pm_pub_user IDENTIFIED BY 'pub_pass_123'");
			st.execute("GRANT SELECT, TRUNCATE ON " + schema + ".events TO pm_pub_user");

			ZonedDateTime nowUtc = ZonedDateTime.now(ZoneId.of("UTC"));
			DateTimeFormatter tsFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
			st.execute("INSERT INTO " + schema + ".events VALUES (1, '"
					+ nowUtc.minusMonths(4).withDayOfMonth(5).format(tsFmt) + "')");
			st.execute(
					"INSERT INTO " + schema + ".events VALUES (2, '" + nowUtc.withDayOfMonth(1).format(tsFmt) + "')");

			Dialect dialect = DialectResolver.getInstance().getDialect(admin);
			VerticaPartitionApplySupport support = new VerticaPartitionApplySupport();
			TableIdentity parent = support.resolveTable(admin, schema, "events");
			PartitionPolicy policy = new PartitionPolicy("v-pub", schema, "events", PartitionInterval.MONTH,
					ZoneId.of("UTC"), null, 2, null, PartitionExpiry.dropPartition(1));

			try (Connection userConn = open("pm_pub_user", "pub_pass_123")) {
				var check = support.checkExpiryPermissions(userConn, parent, policy, schema);
				assertEquals(PartitionApplySupport.PermissionCheck.Result.GRANTED, check.result(),
						() -> check.toString());

				PartitionApplyResult res = new PartitionApplier(Clock.systemUTC()).apply(userConn,
						() -> open("pm_pub_user", "pub_pass_123"), dialect, List.of(policy),
						applyOptions(null, Set.of(PartitionExpiry.Action.DROP_PARTITION)),
						(cn, p) -> PartitionCatalogReader.read(cn, dialect, p), new FileRunRecorder(runsDir));
				assertTrue(res.isSuccessful(), () -> res.results().toString());
				assertEquals(1L, countRows(admin, schema + ".events"));
			}
		}
	}

	private static String readRuntimeCap(Connection conn) throws SQLException {
		try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SHOW RUNTIMECAP")) {
			rs.next();
			return rs.getString(2).trim();
		}
	}

	private static String readLockTimeout(Connection conn) throws SQLException {
		try (Statement st = conn.createStatement();
				ResultSet rs = st.executeQuery(
						"SELECT current_value, current_level FROM v_monitor.configuration_parameters WHERE parameter_name = 'LockTimeout'")) {
			rs.next();
			return rs.getString(1).trim() + "|" + rs.getString(2).trim();
		}
	}

	@Test
	void supportsAllPartitionExpressionForms(@TempDir Path runsDir) throws Exception {
		String schema = "sqlapp_pm_exprs";
		try (Connection conn = open(); Statement st = conn.createStatement()) {
			st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
			st.execute("CREATE SCHEMA " + schema);
			Dialect dialect = DialectResolver.getInstance().getDialect(conn);
			ZonedDateTime nowUtc = ZonedDateTime.now(ZoneId.of("UTC"));
			DateTimeFormatter tsFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
			DateTimeFormatter dFmt = DateTimeFormatter.ISO_LOCAL_DATE;

			record Case(String table, String colDef, String partExpr, PartitionInterval interval, int retain,
					String oldVal, String curVal) {
			}
			List<Case> cases = List.of(
					new Case("t_trunc_day", "ts TIMESTAMP NOT NULL", "date_trunc('day', ts)", PartitionInterval.DAY, 5,
							nowUtc.minusDays(10).format(tsFmt), nowUtc.format(tsFmt)),
					new Case("t_trunc_year", "ts TIMESTAMP NOT NULL", "date_trunc('year', ts)", PartitionInterval.YEAR,
							1, nowUtc.minusYears(3).withMonth(6).format(tsFmt), nowUtc.format(tsFmt)),
					new Case("t_trunc_hour", "ts TIMESTAMP NOT NULL", "date_trunc('hour', ts)", PartitionInterval.HOUR,
							3, nowUtc.minusHours(8).format(tsFmt), nowUtc.format(tsFmt)),
					new Case("t_ym", "ts TIMESTAMP NOT NULL", "EXTRACT(YEAR FROM ts)*100 + EXTRACT(MONTH FROM ts)",
							PartitionInterval.MONTH, 2, nowUtc.minusMonths(4).withDayOfMonth(5).format(tsFmt),
							nowUtc.format(tsFmt)),
					new Case("t_year", "ts TIMESTAMP NOT NULL", "EXTRACT(YEAR FROM ts)", PartitionInterval.YEAR, 1,
							nowUtc.minusYears(3).withMonth(3).format(tsFmt), nowUtc.format(tsFmt)),
					new Case("t_cast_date", "ts TIMESTAMP NOT NULL", "ts::date", PartitionInterval.DAY, 5,
							nowUtc.minusDays(10).format(tsFmt), nowUtc.format(tsFmt)),
					new Case("t_bare_date", "d DATE NOT NULL", "d", PartitionInterval.DAY, 5,
							LocalDate.now(ZoneId.of("UTC")).minusDays(10).format(dFmt),
							LocalDate.now(ZoneId.of("UTC")).format(dFmt)),
					new Case("t_tstz", "tstz TIMESTAMPTZ NOT NULL", "date_trunc('month', tstz AT TIME ZONE 'UTC')",
							PartitionInterval.MONTH, 2, nowUtc.minusMonths(4).withDayOfMonth(5).format(tsFmt) + "+00",
							nowUtc.format(tsFmt) + "+00"),
					new Case("t_year_month_fn", "ts TIMESTAMP NOT NULL", "YEAR(ts)*100 + MONTH(ts)",
							PartitionInterval.MONTH, 2, nowUtc.minusMonths(4).withDayOfMonth(5).format(tsFmt),
							nowUtc.format(tsFmt)),
					new Case("t_year_fn", "ts TIMESTAMP NOT NULL", "YEAR(ts)", PartitionInterval.YEAR, 1,
							nowUtc.minusYears(3).withMonth(3).format(tsFmt), nowUtc.format(tsFmt)),
					// DATE column with EXTRACT and YEAR()/MONTH()
					new Case("t_date_extract_ym", "d DATE NOT NULL", "EXTRACT(YEAR FROM d)*100 + EXTRACT(MONTH FROM d)",
							PartitionInterval.MONTH, 2,
							LocalDate.now(ZoneId.of("UTC")).minusMonths(4).withDayOfMonth(5).format(dFmt),
							LocalDate.now(ZoneId.of("UTC")).format(dFmt)),
					new Case("t_date_extract_y", "d DATE NOT NULL", "EXTRACT(YEAR FROM d)", PartitionInterval.YEAR, 1,
							LocalDate.now(ZoneId.of("UTC")).minusYears(3).withMonth(3).format(dFmt),
							LocalDate.now(ZoneId.of("UTC")).format(dFmt)),
					new Case("t_date_year_month_fn", "d DATE NOT NULL", "YEAR(d)*100 + MONTH(d)",
							PartitionInterval.MONTH, 2,
							LocalDate.now(ZoneId.of("UTC")).minusMonths(4).withDayOfMonth(5).format(dFmt),
							LocalDate.now(ZoneId.of("UTC")).format(dFmt)),
					new Case("t_date_year_fn", "d DATE NOT NULL", "YEAR(d)", PartitionInterval.YEAR, 1,
							LocalDate.now(ZoneId.of("UTC")).minusYears(3).withMonth(3).format(dFmt),
							LocalDate.now(ZoneId.of("UTC")).format(dFmt)),
					// TIMESTAMPTZ column (AT TIME ZONE 'UTC') with EXTRACT and YEAR()/MONTH()
					new Case("t_tz_extract_ym", "tstz TIMESTAMPTZ NOT NULL",
							"EXTRACT(YEAR FROM tstz AT TIME ZONE 'UTC')*100 + EXTRACT(MONTH FROM tstz AT TIME ZONE 'UTC')",
							PartitionInterval.MONTH, 2, nowUtc.minusMonths(4).withDayOfMonth(5).format(tsFmt) + "+00",
							nowUtc.format(tsFmt) + "+00"),
					new Case("t_tz_extract_y", "tstz TIMESTAMPTZ NOT NULL",
							"EXTRACT(YEAR FROM tstz AT TIME ZONE 'UTC')", PartitionInterval.YEAR, 1,
							nowUtc.minusYears(3).withMonth(3).format(tsFmt) + "+00", nowUtc.format(tsFmt) + "+00"),
					new Case("t_tz_year_month_fn", "tstz TIMESTAMPTZ NOT NULL",
							"YEAR(tstz AT TIME ZONE 'UTC')*100 + MONTH(tstz AT TIME ZONE 'UTC')",
							PartitionInterval.MONTH, 2, nowUtc.minusMonths(4).withDayOfMonth(5).format(tsFmt) + "+00",
							nowUtc.format(tsFmt) + "+00"),
					new Case("t_tz_year_fn", "tstz TIMESTAMPTZ NOT NULL", "YEAR(tstz AT TIME ZONE 'UTC')",
							PartitionInterval.YEAR, 1, nowUtc.minusYears(3).withMonth(3).format(tsFmt) + "+00",
							nowUtc.format(tsFmt) + "+00"));

			for (Case c : cases) {
				st.execute("CREATE TABLE " + schema + "." + c.table + " (id INT NOT NULL, " + c.colDef
						+ ") PARTITION BY " + c.partExpr);
				st.execute("INSERT INTO " + schema + "." + c.table + " VALUES (1, '" + c.oldVal + "')");
				st.execute("INSERT INTO " + schema + "." + c.table + " VALUES (2, '" + c.curVal + "')");

				PartitionPolicy policy = new PartitionPolicy("p-" + c.table, schema, c.table, c.interval,
						ZoneId.of("UTC"), null, c.retain, null, PartitionExpiry.dropPartition(1));
				PartitionApplyResult res = new PartitionApplier(Clock.systemUTC()).apply(conn, this::open, dialect,
						List.of(policy), applyOptions(null, Set.of(PartitionExpiry.Action.DROP_PARTITION)),
						(cn, p) -> PartitionCatalogReader.read(cn, dialect, p), new FileRunRecorder(runsDir));
				assertTrue(res.isSuccessful(), () -> c.table + ": " + res.results());
				assertEquals(1L, countRows(conn, schema + "." + c.table), c.table);
			}
		}
	}

	@Test
	void handlesQuotedIdentifiersWithUppercaseDotsAndQuotes(@TempDir Path runsDir) throws Exception {
		String schema = "My.PmSchema";
		String srcTable = "My.Src\"Q";
		String qSchema = "\"My.PmSchema\"";
		String qSrc = qSchema + ".\"My.Src\"\"Q\"";
		String qDst = qSchema + ".\"My.Dst\"\"Q\"";
		try (Connection conn = open(); Statement st = conn.createStatement()) {
			st.execute("DROP SCHEMA IF EXISTS " + qSchema + " CASCADE");
			st.execute("CREATE SCHEMA " + qSchema);
			st.execute("CREATE TABLE " + qSrc + " (id INT NOT NULL, \"My.Ts\" TIMESTAMP NOT NULL)"
					+ " PARTITION BY date_trunc('month', \"My.Ts\")");
			st.execute("CREATE TABLE " + qDst + " (id INT NOT NULL, \"My.Ts\" TIMESTAMP NOT NULL)"
					+ " PARTITION BY date_trunc('month', \"My.Ts\")");

			ZonedDateTime nowUtc = ZonedDateTime.now(ZoneId.of("UTC"));
			DateTimeFormatter tsFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
			st.execute("INSERT INTO " + qSrc + " VALUES (1, '" + nowUtc.minusMonths(5).withDayOfMonth(5).format(tsFmt)
					+ "')");
			st.execute("INSERT INTO " + qSrc + " VALUES (2, '" + nowUtc.minusMonths(4).withDayOfMonth(5).format(tsFmt)
					+ "')");
			st.execute("INSERT INTO " + qSrc + " VALUES (3, '" + nowUtc.withDayOfMonth(1).format(tsFmt) + "')");

			Dialect dialect = DialectResolver.getInstance().getDialect(conn);
			// 1. MOVE with quoted schema/table containing uppercase, dots, and quotes
			PartitionPolicy movePolicy = new PartitionPolicy("v-quoted-move", schema, srcTable, PartitionInterval.MONTH,
					ZoneId.of("UTC"), null, 2, null, PartitionExpiry.move("\"My.PmSchema\".\"My.Dst\"\"Q\"", 1));
			PartitionApplyResult moveRes = new PartitionApplier(Clock.systemUTC()).apply(conn, this::open, dialect,
					List.of(movePolicy), applyOptions(null, Set.of(PartitionExpiry.Action.MOVE)),
					(c, p) -> PartitionCatalogReader.read(c, dialect, p), new FileRunRecorder(runsDir));
			assertTrue(moveRes.isSuccessful(), () -> moveRes.results().toString());
			assertEquals(2L, countRows(conn, qSrc));
			assertEquals(1L, countRows(conn, qDst));

			// 2. DROP_PARTITION on the remaining expired partition
			PartitionPolicy dropPolicy = new PartitionPolicy("v-quoted-drop", schema, srcTable, PartitionInterval.MONTH,
					ZoneId.of("UTC"), null, 2, null, PartitionExpiry.dropPartition(1));
			PartitionApplyResult dropRes = new PartitionApplier(Clock.systemUTC()).apply(conn, this::open, dialect,
					List.of(dropPolicy), applyOptions(null, Set.of(PartitionExpiry.Action.DROP_PARTITION)),
					(c, p) -> PartitionCatalogReader.read(c, dialect, p), new FileRunRecorder(runsDir));
			assertTrue(dropRes.isSuccessful(), () -> dropRes.results().toString());
			assertEquals(1L, countRows(conn, qSrc));
		}
	}

	@Test
	void checksPermissionsIncludingNestedRolesAndSchemaUsage() throws Exception {
		String schema = "sqlapp_pm_priv";
		try (Connection admin = open(); Statement st = admin.createStatement()) {
			st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
			st.execute("DROP USER IF EXISTS pm_user CASCADE");
			st.execute("DROP ROLE IF EXISTS pm_outer CASCADE");
			st.execute("DROP ROLE IF EXISTS pm_inner CASCADE");

			st.execute("CREATE SCHEMA " + schema);
			st.execute("CREATE TABLE " + schema + ".src (id INT NOT NULL, ts TIMESTAMP NOT NULL)"
					+ " PARTITION BY date_trunc('month', ts)");
			st.execute("CREATE TABLE " + schema + ".dst (id INT NOT NULL, ts TIMESTAMP NOT NULL)"
					+ " PARTITION BY date_trunc('month', ts)");
			st.execute("CREATE ROLE pm_inner");
			st.execute("CREATE ROLE pm_outer");
			st.execute("GRANT pm_inner TO pm_outer");
			st.execute("CREATE USER pm_user IDENTIFIED BY 'pm_pass_123'");
			st.execute("GRANT pm_outer TO pm_user");
			st.execute("ALTER USER pm_user DEFAULT ROLE pm_outer");

			VerticaPartitionApplySupport support = new VerticaPartitionApplySupport();
			TableIdentity parent = support.resolveTable(admin, schema, "src");
			PartitionPolicy dropPolicy = new PartitionPolicy("priv-drop", schema, "src", PartitionInterval.MONTH,
					ZoneId.of("UTC"), null, 2, null, PartitionExpiry.dropPartition(1));
			PartitionPolicy movePolicy = new PartitionPolicy("priv-move", schema, "src", PartitionInterval.MONTH,
					ZoneId.of("UTC"), null, 2, null, PartitionExpiry.move(schema + ".dst", 1));

			// 1. No privileges -> DENIED
			try (Connection userConn = open("pm_user", "pm_pass_123")) {
				assertEquals(PartitionApplySupport.PermissionCheck.Result.DENIED,
						support.checkExpiryPermissions(userConn, parent, dropPolicy, schema).result());
			}

			// 2. TRUNCATE on src via nested role, but NO schema USAGE -> DENIED
			st.execute("GRANT TRUNCATE ON " + schema + ".src TO pm_inner");
			try (Connection userConn = open("pm_user", "pm_pass_123")) {
				assertEquals(PartitionApplySupport.PermissionCheck.Result.DENIED,
						support.checkExpiryPermissions(userConn, parent, dropPolicy, schema).result());
			}

			// 3. Add schema USAGE via nested role -> DROP_PARTITION GRANTED, MOVE still
			// DENIED
			st.execute("GRANT USAGE ON SCHEMA " + schema + " TO pm_inner");
			try (Connection userConn = open("pm_user", "pm_pass_123")) {
				assertEquals(PartitionApplySupport.PermissionCheck.Result.GRANTED,
						support.checkExpiryPermissions(userConn, parent, dropPolicy, schema).result());
				var moveCheck = support.checkExpiryPermissions(userConn, parent, movePolicy, schema);
				assertEquals(PartitionApplySupport.PermissionCheck.Result.DENIED, moveCheck.result(),
						() -> moveCheck.toString());
			}

			// 4. Add SELECT on src + INSERT on dst via nested role -> MOVE GRANTED
			st.execute("GRANT SELECT ON " + schema + ".src TO pm_inner");
			st.execute("GRANT INSERT ON " + schema + ".dst TO pm_inner");
			try (Connection userConn = open("pm_user", "pm_pass_123")) {
				assertEquals(PartitionApplySupport.PermissionCheck.Result.GRANTED,
						support.checkExpiryPermissions(userConn, parent, movePolicy, schema).result());
			}
		}
	}

	@Test
	void lockTimeoutAbortsMoveUnderLockContention(@TempDir Path runsDir) throws Exception {
		String schema = "sqlapp_pm_lock";
		try (Connection conn = open(); Connection blocker = open(); Statement st = conn.createStatement()) {
			st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
			st.execute("CREATE SCHEMA " + schema);
			st.execute("CREATE TABLE " + schema + ".src (id INT NOT NULL, ts TIMESTAMP NOT NULL)"
					+ " PARTITION BY date_trunc('month', ts)");
			st.execute("CREATE TABLE " + schema + ".dst (id INT NOT NULL, ts TIMESTAMP NOT NULL)"
					+ " PARTITION BY date_trunc('month', ts)");

			ZonedDateTime nowUtc = ZonedDateTime.now(ZoneId.of("UTC"));
			DateTimeFormatter tsFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
			st.execute("INSERT INTO " + schema + ".src VALUES (1, '"
					+ nowUtc.minusMonths(4).withDayOfMonth(5).format(tsFmt) + "')");
			st.execute("INSERT INTO " + schema + ".src VALUES (2, '" + nowUtc.withDayOfMonth(1).format(tsFmt) + "')");

			// Hold an uncommitted INSERT on blocker to take an I-lock that blocks MOVE's
			// O-lock
			blocker.setAutoCommit(false);
			try (Statement bst = blocker.createStatement()) {
				bst.execute(
						"INSERT INTO " + schema + ".src VALUES (99, '" + nowUtc.withDayOfMonth(2).format(tsFmt) + "')");
			}
			try {
				Dialect dialect = DialectResolver.getInstance().getDialect(conn);
				PartitionPolicy policy = new PartitionPolicy("v-lock", schema, "src", PartitionInterval.MONTH,
						ZoneId.of("UTC"), null, 2, null, PartitionExpiry.move(schema + ".dst", 1));
				PartitionApplyResult res = new PartitionApplier(Clock.systemUTC()).apply(conn, this::open, dialect,
						List.of(policy),
						applyOptions(null, Set.of(PartitionExpiry.Action.MOVE), Duration.ofSeconds(2),
								Duration.ofSeconds(10)),
						(c, p) -> PartitionCatalogReader.read(c, dialect, p), new FileRunRecorder(runsDir));
				assertFalse(res.isSuccessful());
				assertEquals(PartitionExpiryResult.Status.FAILED, res.results().getFirst().expiry().status(),
						() -> res.results().toString());
				assertEquals(PartitionApplySupport.FailureKind.LOCK_TIMEOUT,
						res.results().getFirst().expiry().failureKind(), () -> res.results().toString());
			} finally {
				blocker.rollback();
			}
		}
	}

	@Test
	void rejectsUnreorganizedEmptyPartitionKeyAndGroupBy() throws Exception {
		String schema = "sqlapp_pm_invalid";
		try (Connection conn = open(); Statement st = conn.createStatement()) {
			st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
			st.execute("CREATE SCHEMA " + schema);

			// 1. Table altered with PARTITION BY without REORGANIZE -> empty partition_key
			// -> UNREADABLE_BOUND
			st.execute("CREATE TABLE " + schema + ".unreorg (id INT NOT NULL, ts TIMESTAMP NOT NULL)");
			st.execute("INSERT INTO " + schema + ".unreorg VALUES (1, '2024-01-15 00:00:00')");
			st.execute("ALTER TABLE " + schema + ".unreorg PARTITION BY date_trunc('month', ts)");

			Dialect dialect = DialectResolver.getInstance().getDialect(conn);
			PartitionInspector inspector = dialect.createPartitionInspector();
			PartitionApplySupport support = dialect.createPartitionApplySupport();
			PartitionPolicy unreorgPolicy = new PartitionPolicy("v-unreorg", schema, "unreorg", PartitionInterval.MONTH,
					ZoneId.of("UTC"), null, 2, null, PartitionExpiry.dropPartition(1));
			Catalog cat1 = PartitionCatalogReader.read(conn, dialect, List.of(unreorgPolicy));
			PartitionMaintenanceResult res1 = PartitionMaintenance.plan(cat1, List.of(unreorgPolicy),
					new PartitionPlanOptions(dialect, inspector.observe(conn), Instant.now(), null,
							PartitionKey.resolver(conn, support)));
			assertEquals(PartitionPolicyResult.Status.VALIDATION_FAILED, res1.results().getFirst().status());
			assertTrue(
					res1.results().getFirst().issues().stream()
							.anyMatch(i -> i.code() == PartitionPlanIssue.Code.UNREADABLE_BOUND),
					() -> res1.results().getFirst().issues().toString());

			// 2. Hierarchical GROUP BY partitioning -> UNSUPPORTED_KEY
			st.execute("CREATE TABLE " + schema + ".grouped (id INT NOT NULL, ts TIMESTAMP NOT NULL)"
					+ " PARTITION BY date_trunc('day', ts)" + " GROUP BY date_trunc('month', date_trunc('day', ts))");
			PartitionPolicy groupedPolicy = new PartitionPolicy("v-grouped", schema, "grouped", PartitionInterval.DAY,
					ZoneId.of("UTC"), null, 5, null, PartitionExpiry.dropPartition(1));
			Catalog cat2 = PartitionCatalogReader.read(conn, dialect, List.of(groupedPolicy));
			PartitionMaintenanceResult res2 = PartitionMaintenance.plan(cat2, List.of(groupedPolicy),
					new PartitionPlanOptions(dialect, inspector.observe(conn), Instant.now(), null,
							PartitionKey.resolver(conn, support)));
			assertEquals(PartitionPolicyResult.Status.UNSUPPORTED, res2.results().getFirst().status());
			assertTrue(
					res2.results().getFirst().issues().stream()
							.anyMatch(i -> i.code() == PartitionPlanIssue.Code.UNSUPPORTED_KEY),
					() -> res2.results().getFirst().issues().toString());
		}
	}

	@Test
	void simulatedMoveDisconnectDistinguishesRealMoveFromThirdPartyDropAndHandlesDeletedRows(@TempDir Path runsDir)
			throws Exception {
		String schema = "sqlapp_pm_rec";
		try (Connection conn = open(); Statement st = conn.createStatement()) {
			st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
			st.execute("CREATE SCHEMA " + schema);
			st.execute("CREATE TABLE " + schema + ".src (id INT NOT NULL, ts TIMESTAMP NOT NULL)"
					+ " PARTITION BY date_trunc('month', ts)");
			// Add a second projection to verify row counting does not double-count across
			// projections
			st.execute("CREATE PROJECTION " + schema + ".src_p2 AS SELECT id, ts FROM " + schema + ".src ORDER BY ts");
			st.execute("CREATE TABLE " + schema + ".dst (id INT NOT NULL, ts TIMESTAMP NOT NULL)"
					+ " PARTITION BY date_trunc('month', ts)");
			st.execute("CREATE PROJECTION " + schema + ".dst_p2 AS SELECT id, ts FROM " + schema + ".dst ORDER BY ts");

			ZonedDateTime nowUtc = ZonedDateTime.now(ZoneId.of("UTC"));
			ZonedDateTime oldMonth1 = nowUtc.minusMonths(5).withDayOfMonth(5);
			ZonedDateTime oldMonth2 = nowUtc.minusMonths(4).withDayOfMonth(5);
			ZonedDateTime curMonth = nowUtc.withDayOfMonth(1);
			DateTimeFormatter tsFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

			// Insert 3 rows in oldMonth1, delete 1 -> 2 live rows (ros_row_count=3,
			// deleted_row_count=1)
			st.execute("INSERT INTO " + schema + ".src VALUES (1, '" + oldMonth1.format(tsFmt) + "')");
			st.execute("INSERT INTO " + schema + ".src VALUES (2, '" + oldMonth1.format(tsFmt) + "')");
			st.execute("INSERT INTO " + schema + ".src VALUES (3, '" + oldMonth1.format(tsFmt) + "')");
			st.execute("DELETE FROM " + schema + ".src WHERE id = 3");
			st.execute("INSERT INTO " + schema + ".src VALUES (4, '" + oldMonth2.format(tsFmt) + "')");
			st.execute("INSERT INTO " + schema + ".src VALUES (5, '" + curMonth.format(tsFmt) + "')");

			Dialect realDialect = DialectResolver.getInstance().getDialect(conn);
			PartitionPolicy policy = new PartitionPolicy("v-rec", schema, "src", PartitionInterval.MONTH,
					ZoneId.of("UTC"), null, 2, null, PartitionExpiry.move(schema + ".dst", 1));

			// Case A: Simulated disconnect AFTER real MOVE completed -> VERIFIED_APPLIED
			AtomicBoolean failOnce = new AtomicBoolean(true);
			Dialect realMoveThenDisconnect = dialectWithCustomSupport(
					(base, c, p, action, expiry, lockTimeout, statementTimeout, executed) -> {
						((HookedApplySupport) base).superExecuteExpiry(c, p, action, expiry, lockTimeout,
								statementTimeout, executed);
						if (failOnce.compareAndSet(true, false)) {
							throw new SQLNonTransientConnectionException("Simulated disconnect after MOVE", "08006");
						}
					});
			try (Connection c1 = open()) {
				PartitionApplyResult resA = new PartitionApplier(Clock.systemUTC()).apply(c1, this::open,
						realMoveThenDisconnect, List.of(policy),
						applyOptions(null, Set.of(PartitionExpiry.Action.MOVE)),
						(c, p) -> PartitionCatalogReader.read(c, realDialect, p), new FileRunRecorder(runsDir));
				assertTrue(resA.isSuccessful(), () -> resA.results().toString());
				assertEquals(PartitionExpiryResult.Status.VERIFIED_APPLIED,
						resA.results().getFirst().expiry().status());
			}
			assertEquals(2L, countRows(conn, schema + ".dst"));

			// Case B: Simulated disconnect where third-party DROPPED source without moving
			// to target -> NEEDS_REVIEW
			String key2 = oldMonth2.withDayOfMonth(1).withHour(0).withMinute(0).withSecond(0).format(tsFmt);
			Dialect thirdPartyDropThenDisconnect = dialectWithCustomSupport(
					(base, c, p, action, expiry, lockTimeout, statementTimeout, executed) -> {
						try (Statement s = c.createStatement()) {
							s.executeQuery("SELECT DROP_PARTITIONS('\"" + schema + "\".\"src\"', '" + key2 + "', '"
									+ key2 + "', false)");
						}
						throw new SQLNonTransientConnectionException("Simulated disconnect after third-party DROP",
								"08006");
					});
			try (Connection c2 = open()) {
				PartitionApplyResult resB = new PartitionApplier(Clock.systemUTC()).apply(c2, this::open,
						thirdPartyDropThenDisconnect, List.of(policy),
						applyOptions(null, Set.of(PartitionExpiry.Action.MOVE)),
						(c, p) -> PartitionCatalogReader.read(c, realDialect, p), new FileRunRecorder(runsDir));
				assertFalse(resB.isSuccessful());
				assertEquals(PartitionExpiryResult.Status.NEEDS_REVIEW, resB.results().getFirst().expiry().status(),
						() -> resB.results().toString());
			}
			assertEquals(2L, countRows(conn, schema + ".dst"));
		}
	}

	private static long countRows(Connection conn, String tableRef) throws SQLException {
		try (Statement st = conn.createStatement();
				ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + tableRef)) {
			rs.next();
			return rs.getLong(1);
		}
	}
}
