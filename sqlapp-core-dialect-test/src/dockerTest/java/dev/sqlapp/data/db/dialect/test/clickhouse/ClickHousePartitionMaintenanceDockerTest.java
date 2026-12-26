/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.clickhouse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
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
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.command.maintenance.ApprovedPlanFile;
import dev.sqlapp.data.db.command.maintenance.FileRunRecorder;
import dev.sqlapp.data.db.command.maintenance.PartitionCatalogReader;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.clickhouse.partition.ClickHousePartitionApplySupport;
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
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanOptions;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanReport;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanTargets;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult;
import dev.sqlapp.data.db.maintenance.partition.PlannedPartition;
import dev.sqlapp.data.schemas.Catalog;

/**
 * Docker integration tests for ClickHouse Phase 1 partition maintenance
 * ({@code DROP_PARTITION}), including approved-plan stability, late-arriving
 * inserts, {@code max_partition_size_to_drop}, DROP during background merge,
 * and mid-DDL disconnect recovery.
 */
class ClickHousePartitionMaintenanceDockerTest extends ClickHouseDockerTestSupport {

	@Test
	void plansAppliesDropsWithApprovedPlanAndHandlesLateInserts(@TempDir Path runsDir) throws Exception {
		String db = "sqlapp_test_pm_basic";
		try (Connection conn = open(); Statement st = conn.createStatement()) {
			st.execute("DROP DATABASE IF EXISTS " + db);
			st.execute("CREATE DATABASE " + db);
			st.execute("CREATE TABLE " + db + ".events (id UInt64, ts DateTime('UTC'))"
					+ " ENGINE = MergeTree PARTITION BY toYYYYMM(ts) ORDER BY id");

			ZonedDateTime nowUtc = ZonedDateTime.now(ZoneId.of("UTC"));
			ZonedDateTime oldMonth1 = nowUtc.minusMonths(4).withDayOfMonth(15);
			ZonedDateTime oldMonth2 = nowUtc.minusMonths(3).withDayOfMonth(15);
			ZonedDateTime currentMonth = nowUtc.withDayOfMonth(1);
			ZonedDateTime nextMonth = nowUtc.plusMonths(1).withDayOfMonth(1);
			DateTimeFormatter ym = DateTimeFormatter.ofPattern("yyyyMM");
			DateTimeFormatter tsFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

			st.execute("INSERT INTO " + db + ".events VALUES " + "(1, '" + oldMonth1.format(tsFmt) + "'), " + "(2, '"
					+ oldMonth2.format(tsFmt) + "'), " + "(3, '" + currentMonth.format(tsFmt) + "')");

			Dialect dialect = DialectResolver.getInstance().getDialect(conn);
			PartitionPolicy policy = new PartitionPolicy("ch-events", db, "events", PartitionInterval.MONTH,
					ZoneId.of("UTC"), null, 2, null, PartitionExpiry.dropPartition(1));

			// 1. Plan and approve
			PartitionInspector inspector = dialect.createPartitionInspector();
			PartitionApplySupport support = dialect.createPartitionApplySupport();
			Catalog catalog = PartitionCatalogReader.read(conn, dialect, List.of(policy));
			PartitionMaintenanceResult planned = PartitionMaintenance.plan(catalog, List.of(policy),
					new PartitionPlanOptions(dialect, inspector.observe(conn), Instant.now(), null,
							PartitionKey.resolver(conn, support)));
			PartitionPolicyResult pr = planned.results().getFirst();
			assertEquals(PartitionPolicyResult.Status.CHANGES, pr.status(), () -> pr.issues().toString());
			assertEquals(1, pr.plan().expiries().size());
			String expectedDropId = oldMonth1.format(ym);
			assertEquals(expectedDropId, pr.plan().expiries().getFirst().name());
			assertTrue(pr.issues().stream().anyMatch(i -> i.code() == PartitionPlanIssue.Code.IN_JVM_RUN_LOCK));

			TableIdentity parent = support.resolveTable(conn, db, "events");
			assertNotNull(parent.uid());
			String planJson = PartitionPlanReport.toJson(planned, new PartitionPlanTargets(support.identify(conn),
					java.util.Map.of(policy.id(), parent), java.util.Map.of()));
			PartitionApprovedPlan approved = ApprovedPlanFile.read(planJson);

			// 2. Insert a new ACTIVE/FUTURE partition row between plan and apply ->
			// approved plan MUST remain valid
			st.execute("INSERT INTO " + db + ".events VALUES (4, '" + nextMonth.format(tsFmt) + "')");

			// 3. Apply with approved plan
			PartitionApplyOptions options = new PartitionApplyOptions(null, Duration.ofSeconds(5),
					Duration.ofSeconds(30), Duration.ofSeconds(10), approved,
					Set.of(PartitionExpiry.Action.DROP_PARTITION), Duration.ofMinutes(5), false);
			PartitionApplyResult applyResult = new PartitionApplier(Clock.systemUTC()).apply(conn, this::open, dialect,
					List.of(policy), options, (c, p) -> PartitionCatalogReader.read(c, dialect, p),
					new FileRunRecorder(runsDir));
			assertTrue(applyResult.isSuccessful(), () -> applyResult.results().toString());
			assertEquals(PartitionExpiryResult.Status.APPLIED, applyResult.results().getFirst().expiry().status());
			assertEquals(0L, activeRowCount(st, db, "events", expectedDropId));
			assertEquals(1L, activeRowCount(st, db, "events", oldMonth2.format(ym)));

			// 4. Late-arriving INSERT recreates the dropped partition; next run expires it
			// again
			st.execute("INSERT INTO " + db + ".events VALUES (99, '" + oldMonth1.format(tsFmt) + "')");
			assertEquals(1L, activeRowCount(st, db, "events", expectedDropId));

			PartitionApplyOptions unapproved = new PartitionApplyOptions(null, Duration.ofSeconds(5),
					Duration.ofSeconds(30), Duration.ofSeconds(10), null, Set.of(PartitionExpiry.Action.DROP_PARTITION),
					Duration.ofMinutes(5), false);
			PartitionApplyResult secondApply = new PartitionApplier(Clock.systemUTC()).apply(conn, this::open, dialect,
					List.of(policy), unapproved, (c, p) -> PartitionCatalogReader.read(c, dialect, p),
					new FileRunRecorder(runsDir));
			assertTrue(secondApply.isSuccessful(), () -> secondApply.results().toString());
			assertEquals(0L, activeRowCount(st, db, "events", expectedDropId));
		} finally {
			dropDatabase(db);
		}
	}

	@Test
	void supportsDateAndToStartOfHourAndRejectsDate32AndNullable() throws Exception {
		String db = "sqlapp_test_pm_types";
		try (Connection conn = open(); Statement st = conn.createStatement()) {
			st.execute("DROP DATABASE IF EXISTS " + db);
			st.execute("CREATE DATABASE " + db);
			st.execute(
					"CREATE TABLE " + db + ".t_date (id UInt64, d Date) ENGINE = MergeTree PARTITION BY d ORDER BY id");
			st.execute("CREATE TABLE " + db
					+ ".t_hour (id UInt64, ts DateTime('UTC')) ENGINE = MergeTree PARTITION BY toStartOfHour(ts) ORDER BY id");
			st.execute("CREATE TABLE " + db
					+ ".t_date32 (id UInt64, d Date32) ENGINE = MergeTree PARTITION BY toYYYYMM(d) ORDER BY id");
			st.execute("CREATE TABLE " + db
					+ ".t_nullable (id UInt64, ts Nullable(DateTime('UTC'))) ENGINE = MergeTree PARTITION BY toYYYYMM(ts) ORDER BY id SETTINGS allow_nullable_key = 1");

			st.execute("INSERT INTO " + db + ".t_date VALUES (1, '2024-01-10')");
			st.execute("INSERT INTO " + db + ".t_hour VALUES (1, '2024-01-10 05:30:00')");

			Dialect dialect = DialectResolver.getInstance().getDialect(conn);
			PartitionInspector inspector = dialect.createPartitionInspector();
			PartitionApplySupport support = dialect.createPartitionApplySupport();
			List<PartitionPolicy> policies = List.of(
					new PartitionPolicy("p-date", db, "t_date", PartitionInterval.MONTH, ZoneId.of("UTC"), null, 1,
							null, PartitionExpiry.dropPartition(1)),
					new PartitionPolicy("p-hour", db, "t_hour", PartitionInterval.HOUR, ZoneId.of("UTC"), null, 2, null,
							PartitionExpiry.dropPartition(1)),
					new PartitionPolicy("p-date32", db, "t_date32", PartitionInterval.MONTH, ZoneId.of("UTC"), null, 1,
							null, PartitionExpiry.dropPartition(1)),
					new PartitionPolicy("p-nullable", db, "t_nullable", PartitionInterval.MONTH, ZoneId.of("UTC"), null,
							1, null, PartitionExpiry.dropPartition(1)));

			Catalog catalog = PartitionCatalogReader.read(conn, dialect, policies);
			PartitionMaintenanceResult res = PartitionMaintenance.plan(catalog, policies, new PartitionPlanOptions(
					dialect, inspector.observe(conn), Instant.now(), null, PartitionKey.resolver(conn, support)));

			assertEquals(PartitionPolicyResult.Status.CHANGES, res.results().get(0).status());
			assertEquals(PartitionPolicyResult.Status.CHANGES, res.results().get(1).status());
			assertEquals(PartitionPolicyResult.Status.UNSUPPORTED, res.results().get(2).status());
			assertEquals(PartitionPolicyResult.Status.UNSUPPORTED, res.results().get(3).status());
		} finally {
			dropDatabase(db);
		}
	}

	@Test
	void plansAndDropsForEverySupportedPartitionFunction(@TempDir Path runsDir) throws Exception {
		String db = "sqlapp_test_pm_funcs";
		try (Connection conn = open(); Statement st = conn.createStatement()) {
			st.execute("DROP DATABASE IF EXISTS " + db);
			st.execute("CREATE DATABASE " + db);

			record Spec(String table, String ddl, String insertSql, PartitionInterval interval) {
			}
			List<Spec> specs = List.of(
					new Spec("t_yyyymm",
							"(id UInt64, ts DateTime('UTC')) ENGINE = MergeTree PARTITION BY toYYYYMM(ts) ORDER BY id",
							"VALUES (1, '2024-01-15 10:00:00')", PartitionInterval.MONTH),
					new Spec("t_yyyymmdd",
							"(id UInt64, ts DateTime('UTC')) ENGINE = MergeTree PARTITION BY toYYYYMMDD(ts) ORDER BY id",
							"VALUES (1, '2024-01-15 10:00:00')", PartitionInterval.DAY),
					new Spec("t_start_month",
							"(id UInt64, ts DateTime('UTC')) ENGINE = MergeTree PARTITION BY toStartOfMonth(ts) ORDER BY id",
							"VALUES (1, '2024-01-15 10:00:00')", PartitionInterval.MONTH),
					new Spec("t_start_day",
							"(id UInt64, ts DateTime('UTC')) ENGINE = MergeTree PARTITION BY toStartOfDay(ts) ORDER BY id",
							"VALUES (1, '2024-01-15 10:00:00')", PartitionInterval.DAY),
					new Spec("t_todate",
							"(id UInt64, ts DateTime('UTC')) ENGINE = MergeTree PARTITION BY toDate(ts) ORDER BY id",
							"VALUES (1, '2024-01-15 10:00:00')", PartitionInterval.DAY),
					new Spec("t_year",
							"(id UInt64, ts DateTime('UTC')) ENGINE = MergeTree PARTITION BY toYear(ts) ORDER BY id",
							"VALUES (1, '2024-01-15 10:00:00')", PartitionInterval.YEAR),
					new Spec("t_start_year",
							"(id UInt64, ts DateTime('UTC')) ENGINE = MergeTree PARTITION BY toStartOfYear(ts) ORDER BY id",
							"VALUES (1, '2024-01-15 10:00:00')", PartitionInterval.YEAR),
					new Spec("t_start_hour",
							"(id UInt64, ts DateTime('UTC')) ENGINE = MergeTree PARTITION BY toStartOfHour(ts) ORDER BY id",
							"VALUES (1, '2024-01-15 10:00:00')", PartitionInterval.HOUR),
					new Spec("t_bare_date", "(id UInt64, d Date) ENGINE = MergeTree PARTITION BY d ORDER BY id",
							"VALUES (1, '2024-01-15')", PartitionInterval.DAY));

			for (Spec s : specs) {
				st.execute("CREATE TABLE " + db + "." + s.table + " " + s.ddl);
				st.execute("INSERT INTO " + db + "." + s.table + " " + s.insertSql);
			}

			Dialect dialect = DialectResolver.getInstance().getDialect(conn);
			PartitionApplyOptions options = new PartitionApplyOptions(null, Duration.ofSeconds(5),
					Duration.ofSeconds(30), Duration.ofSeconds(10), null, Set.of(PartitionExpiry.Action.DROP_PARTITION),
					Duration.ofMinutes(5), false);

			for (Spec s : specs) {
				PartitionPolicy policy = new PartitionPolicy("p-" + s.table, db, s.table, s.interval, ZoneId.of("UTC"),
						null, 1, null, PartitionExpiry.dropPartition(1));
				PartitionApplyResult applyResult = new PartitionApplier(Clock.systemUTC()).apply(conn, this::open,
						dialect, List.of(policy), options, (c, p) -> PartitionCatalogReader.read(c, dialect, p),
						new FileRunRecorder(runsDir));
				assertTrue(applyResult.isSuccessful(), () -> s.table + " failed: " + applyResult.results());
				assertEquals(PartitionExpiryResult.Status.APPLIED, applyResult.results().getFirst().expiry().status(),
						s.table);
				try (ResultSet rs = st.executeQuery("SELECT count() FROM " + db + "." + s.table)) {
					rs.next();
					assertEquals(0L, rs.getLong(1), s.table + " should have 0 rows after DROP_PARTITION");
				}
			}
		} finally {
			dropDatabase(db);
		}
	}

	@Test
	void enforcesRoleAndTableScopedPermissionsAndCrossDbLockKey(@TempDir Path runsDir) throws Exception {
		String db = "sqlapp_test_pm_perm";
		try (Connection admin = open(); Statement st = admin.createStatement()) {
			st.execute("DROP DATABASE IF EXISTS " + db);
			st.execute("CREATE DATABASE " + db);
			st.execute("CREATE TABLE " + db + ".events (id UInt64, ts DateTime('UTC'))"
					+ " ENGINE = MergeTree PARTITION BY toYYYYMM(ts) ORDER BY id");
			st.execute("CREATE TABLE " + db + ".other_tbl (id UInt64, ts DateTime('UTC'))"
					+ " ENGINE = MergeTree PARTITION BY toYYYYMM(ts) ORDER BY id");
			st.execute("INSERT INTO " + db + ".events VALUES (1, '2024-01-15 00:00:00')");

			// 1. In-JVM lock must contend across connections with different default
			// databases
			ClickHousePartitionApplySupport support = new ClickHousePartitionApplySupport();
			TableIdentity parent = support.resolveTable(admin, db, "events");
			assertNotNull(parent);
			String otherDbUrl = sourceUrl().replace("/default", "/" + db);
			try (Connection cDefault = open();
					Connection cOtherDb = DriverManager.getConnection(otherDbUrl, "default", "")) {
				assertTrue(support.tryLockSession(cDefault, parent));
				assertFalse(support.tryLockSession(cOtherDb, parent),
						"Lock must contend for the same table regardless of connection default database");
				assertTrue(support.unlockSession(cDefault, parent));
				assertTrue(support.tryLockSession(cOtherDb, parent));
				assertTrue(support.unlockSession(cOtherDb, parent));
			}

			// 2. Nested role-granted ALTER DELETE (outer_role -> inner_role -> ALTER DELETE
			// on target table)
			st.execute("DROP USER IF EXISTS sqlapp_role_user");
			st.execute("DROP USER IF EXISTS sqlapp_addcol_user");
			st.execute("DROP ROLE IF EXISTS sqlapp_drop_outer_role");
			st.execute("DROP ROLE IF EXISTS sqlapp_drop_inner_role");
			st.execute("CREATE ROLE sqlapp_drop_inner_role");
			st.execute("CREATE ROLE sqlapp_drop_outer_role");
			st.execute("GRANT SELECT, ALTER DELETE ON " + db + ".events TO sqlapp_drop_inner_role");
			st.execute("GRANT SELECT ON system.tables TO sqlapp_drop_inner_role");
			st.execute("GRANT SELECT ON system.columns TO sqlapp_drop_inner_role");
			st.execute("GRANT SELECT ON system.parts TO sqlapp_drop_inner_role");
			st.execute("GRANT SELECT ON system.databases TO sqlapp_drop_inner_role");
			st.execute("GRANT SELECT ON system.data_skipping_indices TO sqlapp_drop_inner_role");
			st.execute("GRANT sqlapp_drop_inner_role TO sqlapp_drop_outer_role");
			st.execute("CREATE USER sqlapp_role_user IDENTIFIED WITH no_password DEFAULT ROLE sqlapp_drop_outer_role");

			// 3. User with ALTER ADD COLUMN on another table -> DENIED
			st.execute("CREATE USER sqlapp_addcol_user IDENTIFIED WITH no_password");
			st.execute("GRANT SELECT, ALTER ADD COLUMN ON " + db + ".other_tbl TO sqlapp_addcol_user");
			st.execute("GRANT SELECT ON " + db + ".events TO sqlapp_addcol_user");

			try (Connection addColConn = DriverManager.getConnection(sourceUrl(), "sqlapp_addcol_user", "")) {
				var check = support.checkDetachPermissions(addColConn, parent, db);
				assertEquals(PartitionApplySupport.PermissionCheck.Result.DENIED, check.result(),
						() -> "Expected DENIED for ALTER ADD COLUMN on other_tbl, got: " + check);
			}

			try (Connection roleConn = DriverManager.getConnection(sourceUrl(), "sqlapp_role_user", "")) {
				var check = support.checkDetachPermissions(roleConn, parent, db);
				assertEquals(PartitionApplySupport.PermissionCheck.Result.GRANTED, check.result(),
						() -> "Expected GRANTED via active role, got: " + check);

				Dialect dialect = DialectResolver.getInstance().getDialect(roleConn);
				PartitionPolicy policy = new PartitionPolicy("ch-role", db, "events", PartitionInterval.MONTH,
						ZoneId.of("UTC"), null, 1, null, PartitionExpiry.dropPartition(1));
				PartitionApplyOptions options = new PartitionApplyOptions(null, Duration.ofSeconds(5),
						Duration.ofSeconds(30), Duration.ofSeconds(10), null,
						Set.of(PartitionExpiry.Action.DROP_PARTITION), Duration.ofMinutes(5), false);
				PartitionApplyResult applyResult = new PartitionApplier(Clock.systemUTC()).apply(roleConn,
						() -> DriverManager.getConnection(sourceUrl(), "sqlapp_role_user", ""), dialect,
						List.of(policy), options, (c, p) -> PartitionCatalogReader.read(c, dialect, p),
						new FileRunRecorder(runsDir));
				assertTrue(applyResult.isSuccessful(), () -> applyResult.results().toString());
				assertEquals(0L, activeRowCount(st, db, "events", "202401"));
			}
		} finally {
			try (Connection c = open(); Statement st = c.createStatement()) {
				st.execute("DROP USER IF EXISTS sqlapp_role_user");
				st.execute("DROP USER IF EXISTS sqlapp_addcol_user");
				st.execute("DROP ROLE IF EXISTS sqlapp_drop_outer_role");
				st.execute("DROP ROLE IF EXISTS sqlapp_drop_inner_role");
			} catch (SQLException ignored) {
			}
			dropDatabase(db);
		}
	}

	/**
	 * Phase 1 completion gate: confirms via {@code system.merges} that a background
	 * merge is actively running on partition {@code 202401} before issuing
	 * {@code DROP_PARTITION}.
	 */
	@Test
	void dropsPartitionSafelyDuringActiveMerge(@TempDir Path runsDir) throws Exception {
		String db = "sqlapp_test_pm_merge";
		try (Connection conn = open(); Statement st = conn.createStatement()) {
			st.execute("DROP DATABASE IF EXISTS " + db);
			st.execute("CREATE DATABASE " + db);
			st.execute("CREATE TABLE " + db + ".events (id UInt64, ts DateTime('UTC'), payload String)"
					+ " ENGINE = MergeTree PARTITION BY toYYYYMM(ts) ORDER BY (payload, id)");
			// Pause automatic merges while loading parts so OPTIMIZE TABLE ... FINAL has
			// substantial work
			st.execute("SYSTEM STOP MERGES " + db + ".events");
			for (int i = 0; i < 12; i++) {
				st.execute("INSERT INTO " + db + ".events SELECT number + " + (i * 150000)
						+ ", toDateTime('2024-01-15 00:00:00', 'UTC'), toString(cityHash64(number, " + i
						+ ")) || repeat('x', 120) FROM numbers(150000)");
			}
			st.execute("SYSTEM START MERGES " + db + ".events");

			Dialect dialect = DialectResolver.getInstance().getDialect(conn);
			PartitionPolicy policy = new PartitionPolicy("ch-merge", db, "events", PartitionInterval.MONTH,
					ZoneId.of("UTC"), null, 1, null, PartitionExpiry.dropPartition(1));
			PartitionApplyOptions options = new PartitionApplyOptions(null, Duration.ofSeconds(10),
					Duration.ofSeconds(60), Duration.ofSeconds(10), null, Set.of(PartitionExpiry.Action.DROP_PARTITION),
					Duration.ofMinutes(5), false);

			ExecutorService pool = Executors.newSingleThreadExecutor();
			try {
				CountDownLatch started = new CountDownLatch(1);
				Future<Void> mergeFuture = pool.submit((Callable<Void>) () -> {
					try (Connection mc = open(); Statement mst = mc.createStatement()) {
						started.countDown();
						mst.execute("OPTIMIZE TABLE " + db + ".events PARTITION ID '202401' FINAL");
					} catch (SQLException ignored) {
						// Expected if DROP cancels the running merge
					}
					return null;
				});
				assertTrue(started.await(5, TimeUnit.SECONDS));

				// Poll system.merges until the merge on 202401 is observed active
				boolean mergeObserved = false;
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
				while (System.nanoTime() < deadline) {
					try (ResultSet rs = st.executeQuery("SELECT count() FROM system.merges WHERE database = '" + db
							+ "' AND table = 'events' AND partition_id = '202401'")) {
						if (rs.next() && rs.getLong(1) > 0) {
							mergeObserved = true;
							break;
						}
					}
					Thread.sleep(10L);
				}
				assertTrue(mergeObserved, "Expected active merge on 202401 in system.merges before issuing DROP");

				PartitionApplyResult applyResult = new PartitionApplier(Clock.systemUTC()).apply(conn, this::open,
						dialect, List.of(policy), options, (c, p) -> PartitionCatalogReader.read(c, dialect, p),
						new FileRunRecorder(runsDir));
				mergeFuture.get();

				assertTrue(applyResult.isSuccessful(), () -> applyResult.results().toString());
				assertEquals(0L, activeRowCount(st, db, "events", "202401"));
			} finally {
				pool.shutdownNow();
			}
		} finally {
			dropDatabase(db);
		}
	}

	/**
	 * Simulates mid-DDL connection loss via a custom {@code executeExpiry} hook
	 * against real ClickHouse to verify recovery classification:
	 * {@code NEEDS_REVIEW} when the partition still exists (never
	 * {@code VERIFIED_NOT_APPLIED}) and {@code VERIFIED_APPLIED} when the partition
	 * was actually dropped before disconnect. Real TCP-level mid-DDL socket drop is
	 * not automated here.
	 */
	@Test
	void recoversSimulatedMidDdlDisconnectConservatively(@TempDir Path runsDir) throws Exception {
		String db = "sqlapp_test_pm_disconnect";
		try (Connection setupConn = open(); Statement st = setupConn.createStatement()) {
			st.execute("DROP DATABASE IF EXISTS " + db);
			st.execute("CREATE DATABASE " + db);
			st.execute("CREATE TABLE " + db + ".events (id UInt64, ts DateTime('UTC'))"
					+ " ENGINE = MergeTree PARTITION BY toYYYYMM(ts) ORDER BY id");
			st.execute("INSERT INTO " + db + ".events VALUES (1, '2024-01-15 00:00:00'), (2, '2024-02-15 00:00:00')");

			PartitionPolicy policy = new PartitionPolicy("ch-disc", db, "events", PartitionInterval.MONTH,
					ZoneId.of("UTC"), null, 1, null, PartitionExpiry.dropPartition(1));
			PartitionApplyOptions options = new PartitionApplyOptions(null, Duration.ofSeconds(5),
					Duration.ofSeconds(30), Duration.ofSeconds(10), null, Set.of(PartitionExpiry.Action.DROP_PARTITION),
					Duration.ofMinutes(5), false);

			// Case 1: Disconnect BEFORE DROP took effect -> partition still exists ->
			// NEEDS_REVIEW (never VERIFIED_NOT_APPLIED)
			Dialect realDialect = DialectResolver.getInstance().getDialect(setupConn);
			Dialect dropFailsBeforeExec = dialectWithCustomSupport(realDialect, new ClickHousePartitionApplySupport() {
				@Override
				public void executeExpiry(Connection connection, TableIdentity parent, PartitionExpiry.Action action,
						PlannedPartition expiry, Duration lockTimeout, Duration statementTimeout, List<String> executed)
						throws SQLException {
					throw new SQLNonTransientConnectionException("Simulated disconnect before DROP", "08006");
				}
			});
			try (Connection c1 = open()) {
				PartitionApplyResult r1 = new PartitionApplier(Clock.systemUTC()).apply(c1, this::open,
						dropFailsBeforeExec, List.of(policy), options,
						(c, p) -> PartitionCatalogReader.read(c, realDialect, p), new FileRunRecorder(runsDir));
				assertFalse(r1.isSuccessful());
				assertEquals(PartitionExpiryResult.Status.NEEDS_REVIEW, r1.results().getFirst().expiry().status());
			}

			// Case 2: Disconnect AFTER DROP succeeded on server -> partition absent ->
			// VERIFIED_APPLIED
			Dialect dropFailsAfterExec = dialectWithCustomSupport(realDialect, new ClickHousePartitionApplySupport() {
				private final AtomicBoolean fired = new AtomicBoolean();

				@Override
				public void executeExpiry(Connection connection, TableIdentity parent, PartitionExpiry.Action action,
						PlannedPartition expiry, Duration lockTimeout, Duration statementTimeout, List<String> executed)
						throws SQLException {
					super.executeExpiry(connection, parent, action, expiry, lockTimeout, statementTimeout, executed);
					if (fired.compareAndSet(false, true)) {
						throw new SQLNonTransientConnectionException("Simulated disconnect after DROP", "08006");
					}
				}
			});
			try (Connection c2 = open()) {
				PartitionApplyResult r2 = new PartitionApplier(Clock.systemUTC()).apply(c2, this::open,
						dropFailsAfterExec, List.of(policy), options,
						(c, p) -> PartitionCatalogReader.read(c, realDialect, p), new FileRunRecorder(runsDir));
				assertTrue(r2.isSuccessful(), () -> r2.results().toString());
				assertEquals(PartitionExpiryResult.Status.VERIFIED_APPLIED, r2.results().getFirst().expiry().status());
				assertEquals(0L, activeRowCount(st, db, "events", "202401"));
			}
		} finally {
			dropDatabase(db);
		}
	}

	@Test
	void movesPartitionsSameAndCrossDatabaseAndDetectsTargetReplacement(@TempDir Path runsDir) throws Exception {
		String db1 = "sqlapp_test_pm_move1";
		String db2 = "sqlapp_test_pm_move2";
		try (Connection conn = open(); Statement st = conn.createStatement()) {
			st.execute("DROP DATABASE IF EXISTS " + db1);
			st.execute("DROP DATABASE IF EXISTS " + db2);
			st.execute("CREATE DATABASE " + db1);
			st.execute("CREATE DATABASE " + db2);

			String schema = " (id UInt64, ts DateTime('UTC')) ENGINE = MergeTree PARTITION BY toYYYYMM(ts) ORDER BY id";
			st.execute("CREATE TABLE " + db1 + ".src" + schema);
			st.execute("CREATE TABLE " + db1 + ".dst_same" + schema);
			st.execute("CREATE TABLE " + db2 + ".dst_cross" + schema);
			st.execute("INSERT INTO " + db1 + ".src VALUES "
					+ "(1, '2024-01-15 00:00:00'), (2, '2024-01-20 00:00:00'), (3, '2024-02-15 00:00:00')");

			Dialect dialect = DialectResolver.getInstance().getDialect(conn);
			PartitionInspector inspector = dialect.createPartitionInspector();
			PartitionApplySupport support = dialect.createPartitionApplySupport();

			// 1. Same-DB MOVE with approved plan
			PartitionPolicy samePolicy = new PartitionPolicy("move-same", db1, "src", PartitionInterval.MONTH,
					ZoneId.of("UTC"), null, 1, null, PartitionExpiry.move(db1 + ".dst_same", 1));
			Catalog catalog = PartitionCatalogReader.read(conn, dialect, List.of(samePolicy));
			PartitionMaintenanceResult planned = PartitionMaintenance.plan(catalog, List.of(samePolicy),
					new PartitionPlanOptions(dialect, inspector.observe(conn), Instant.now(), null,
							PartitionKey.resolver(conn, support)));
			assertEquals(PartitionPolicyResult.Status.CHANGES, planned.results().getFirst().status(),
					() -> planned.results().getFirst().issues().toString());
			TableIdentity parent = support.resolveTable(conn, db1, "src");
			PartitionApprovedPlan approved = ApprovedPlanFile.read(PartitionPlanReport.toJson(planned,
					new PartitionPlanTargets(support.identify(conn), Map.of(samePolicy.id(), parent), Map.of())));

			PartitionApplyOptions options = new PartitionApplyOptions(null, Duration.ofSeconds(5),
					Duration.ofSeconds(30), Duration.ofSeconds(10), approved, Set.of(PartitionExpiry.Action.MOVE),
					Duration.ofMinutes(5), false);
			PartitionApplyResult res = new PartitionApplier(Clock.systemUTC()).apply(conn, this::open, dialect,
					List.of(samePolicy), options, (c, p) -> PartitionCatalogReader.read(c, dialect, p),
					new FileRunRecorder(runsDir));
			assertTrue(res.isSuccessful(), () -> res.results().toString());
			assertEquals(PartitionExpiryResult.Status.APPLIED, res.results().getFirst().expiry().status());
			assertEquals(0L, activeRowCount(st, db1, "src", "202401"));
			assertEquals(2L, activeRowCount(st, db1, "dst_same", "202401"));

			// 2. Cross-DB MOVE + target replacement invalidates approved plan
			PartitionPolicy crossPolicy = new PartitionPolicy("move-cross", db1, "src", PartitionInterval.MONTH,
					ZoneId.of("UTC"), null, 1, null, PartitionExpiry.move(db2 + ".dst_cross", 1));
			Catalog cat2 = PartitionCatalogReader.read(conn, dialect, List.of(crossPolicy));
			PartitionMaintenanceResult plan2 = PartitionMaintenance.plan(cat2, List.of(crossPolicy),
					new PartitionPlanOptions(dialect, inspector.observe(conn), Instant.now(), null,
							PartitionKey.resolver(conn, support)));
			PartitionApprovedPlan approved2 = ApprovedPlanFile.read(PartitionPlanReport.toJson(plan2,
					new PartitionPlanTargets(support.identify(conn), Map.of(crossPolicy.id(), parent), Map.of())));

			// Replace target table (new UUID) -> approved plan MUST be rejected
			st.execute("DROP TABLE " + db2 + ".dst_cross");
			st.execute("CREATE TABLE " + db2 + ".dst_cross" + schema);
			PartitionApplyOptions replacedOpts = new PartitionApplyOptions(null, Duration.ofSeconds(5),
					Duration.ofSeconds(30), Duration.ofSeconds(10), approved2, Set.of(PartitionExpiry.Action.MOVE),
					Duration.ofMinutes(5), false);
			PartitionApplyResult rejected = new PartitionApplier(Clock.systemUTC()).apply(conn, this::open, dialect,
					List.of(crossPolicy), replacedOpts, (c, p) -> PartitionCatalogReader.read(c, dialect, p),
					new FileRunRecorder(runsDir));
			assertFalse(rejected.isSuccessful());
			assertEquals(PartitionExpiryResult.Status.NOT_APPLIED, rejected.results().getFirst().expiry().status());

			// Without stale approval, cross-DB MOVE succeeds
			PartitionApplyOptions unapproved = new PartitionApplyOptions(null, Duration.ofSeconds(5),
					Duration.ofSeconds(30), Duration.ofSeconds(10), null, Set.of(PartitionExpiry.Action.MOVE),
					Duration.ofMinutes(5), false);
			PartitionApplyResult crossRes = new PartitionApplier(Clock.systemUTC()).apply(conn, this::open, dialect,
					List.of(crossPolicy), unapproved, (c, p) -> PartitionCatalogReader.read(c, dialect, p),
					new FileRunRecorder(runsDir));
			assertTrue(crossRes.isSuccessful(), () -> crossRes.results().toString());
			assertEquals(0L, activeRowCount(st, db1, "src", "202402"));
			assertEquals(1L, activeRowCount(st, db2, "dst_cross", "202402"));
		} finally {
			dropDatabase(db1);
			dropDatabase(db2);
		}
	}

	@Test
	void rejectsIncompatibleMoveTargetsAndEnforcesMovePermissions(@TempDir Path runsDir) throws Exception {
		String db = "sqlapp_test_pm_move_chk";
		try (Connection admin = open(); Statement st = admin.createStatement()) {
			st.execute("DROP DATABASE IF EXISTS " + db);
			st.execute("CREATE DATABASE " + db);

			st.execute("CREATE TABLE " + db
					+ ".src (id UInt64, ver UInt64, ts DateTime('UTC')) ENGINE = ReplacingMergeTree(ver) PARTITION BY toYYYYMM(ts) ORDER BY id");
			st.execute("INSERT INTO " + db + ".src VALUES (1, 1, '2024-01-15 00:00:00')");

			// 1. Engine arg mismatch (ReplacingMergeTree() vs ReplacingMergeTree(ver))
			st.execute("CREATE TABLE " + db
					+ ".dst_noarg (id UInt64, ver UInt64, ts DateTime('UTC')) ENGINE = ReplacingMergeTree() PARTITION BY toYYYYMM(ts) ORDER BY id");
			// 2. Target with row-deleting TTL, column-level TTL, and GROUP BY TTL (1 SET
			// and 2 SET items)
			st.execute("CREATE TABLE " + db
					+ ".dst_ttl (id UInt64, ver UInt64, ts DateTime('UTC')) ENGINE = ReplacingMergeTree(ver) PARTITION BY toYYYYMM(ts) ORDER BY id TTL ts + INTERVAL 1 MONTH");
			st.execute("CREATE TABLE " + db
					+ ".dst_col_ttl (id UInt64, ver UInt64 TTL ts + INTERVAL 1 MONTH, ts DateTime('UTC')) ENGINE = ReplacingMergeTree(ver) PARTITION BY toYYYYMM(ts) ORDER BY id");
			st.execute("CREATE TABLE " + db
					+ ".dst_grp1 (id UInt64, ver UInt64, ts DateTime('UTC')) ENGINE = ReplacingMergeTree(ver) PARTITION BY toYYYYMM(ts) ORDER BY id TTL ts + INTERVAL 1 MONTH GROUP BY id SET ver = max(ver)");
			st.execute("CREATE TABLE " + db
					+ ".dst_grp2 (id UInt64, ver UInt64, ts DateTime('UTC')) ENGINE = ReplacingMergeTree(ver) PARTITION BY toYYYYMM(ts) ORDER BY id TTL ts + INTERVAL 1 MONTH GROUP BY id SET ver = max(ver), ts = max(ts)");
			// 3. Target with extra skipping index
			st.execute("CREATE TABLE " + db
					+ ".dst_idx (id UInt64, ver UInt64, ts DateTime('UTC'), INDEX idx_ts ts TYPE minmax GRANULARITY 1) ENGINE = ReplacingMergeTree(ver) PARTITION BY toYYYYMM(ts) ORDER BY id");
			// 4. Plain MergeTree pair for extra projection check (25.8 disallows
			// projections on ReplacingMergeTree by default)
			st.execute("CREATE TABLE " + db
					+ ".src_mt (id UInt64, ts DateTime('UTC')) ENGINE = MergeTree PARTITION BY toYYYYMM(ts) ORDER BY id");
			st.execute("INSERT INTO " + db + ".src_mt VALUES (1, '2024-01-15 00:00:00')");
			st.execute("CREATE TABLE " + db
					+ ".dst_proj (id UInt64, ts DateTime('UTC'), PROJECTION p_ts (SELECT id, ts ORDER BY ts)) ENGINE = MergeTree PARTITION BY toYYYYMM(ts) ORDER BY id");
			// 5. Compatible target
			st.execute("CREATE TABLE " + db
					+ ".dst_ok (id UInt64, ver UInt64, ts DateTime('UTC')) ENGINE = ReplacingMergeTree(ver) PARTITION BY toYYYYMM(ts) ORDER BY id");

			Dialect dialect = DialectResolver.getInstance().getDialect(admin);
			PartitionInspector inspector = dialect.createPartitionInspector();
			PartitionApplySupport support = dialect.createPartitionApplySupport();
			for (String[] pair : List.of(new String[] { "src", "dst_noarg" }, new String[] { "src", "dst_ttl" },
					new String[] { "src", "dst_col_ttl" }, new String[] { "src", "dst_grp1" },
					new String[] { "src", "dst_grp2" }, new String[] { "src", "dst_idx" },
					new String[] { "src_mt", "dst_proj" })) {
				PartitionPolicy p = new PartitionPolicy("bad-" + pair[1], db, pair[0], PartitionInterval.MONTH,
						ZoneId.of("UTC"), null, 1, null, PartitionExpiry.move(db + "." + pair[1], 1));
				Catalog cat = PartitionCatalogReader.read(admin, dialect, List.of(p));
				PartitionMaintenanceResult res = PartitionMaintenance.plan(cat, List.of(p), new PartitionPlanOptions(
						dialect, inspector.observe(admin), Instant.now(), null, PartitionKey.resolver(admin, support)));
				assertTrue(
						res.results().getFirst().issues().stream().anyMatch(
								i -> i.code() == PartitionPlanIssue.Code.MOVE_TARGET_INCOMPATIBLE && i.isError()),
						() -> pair[1] + " should fail with MOVE_TARGET_INCOMPATIBLE: "
								+ res.results().getFirst().issues());
			}

			// Permissions: ALTER DELETE alone (no SELECT) -> DENIED; column SELECT(id) ->
			// DENIED; SELECT + ALTER DELETE + INSERT -> GRANTED & MOVE succeeds
			st.execute("DROP USER IF EXISTS sqlapp_mv_nosel");
			st.execute("DROP USER IF EXISTS sqlapp_mv_colsel");
			st.execute("DROP USER IF EXISTS sqlapp_mv_ok");
			st.execute("CREATE USER sqlapp_mv_nosel IDENTIFIED WITH no_password");
			st.execute("GRANT ALTER DELETE ON " + db + ".src TO sqlapp_mv_nosel");
			st.execute("GRANT INSERT ON " + db + ".dst_ok TO sqlapp_mv_nosel");

			st.execute("CREATE USER sqlapp_mv_colsel IDENTIFIED WITH no_password");
			st.execute("GRANT SELECT(id), ALTER DELETE ON " + db + ".src TO sqlapp_mv_colsel");
			st.execute("GRANT INSERT ON " + db + ".dst_ok TO sqlapp_mv_colsel");

			st.execute("CREATE USER sqlapp_mv_ok IDENTIFIED WITH no_password");
			st.execute("GRANT SELECT, ALTER DELETE ON " + db + ".src TO sqlapp_mv_ok");
			st.execute("GRANT SELECT, INSERT ON " + db + ".dst_ok TO sqlapp_mv_ok");
			st.execute("GRANT SELECT ON system.tables TO sqlapp_mv_ok");
			st.execute("GRANT SELECT ON system.columns TO sqlapp_mv_ok");
			st.execute("GRANT SELECT ON system.parts TO sqlapp_mv_ok");
			st.execute("GRANT SELECT ON system.databases TO sqlapp_mv_ok");
			st.execute("GRANT SELECT ON system.data_skipping_indices TO sqlapp_mv_ok");

			TableIdentity parent = support.resolveTable(admin, db, "src");
			PartitionPolicy okPolicy = new PartitionPolicy("mv-ok", db, "src", PartitionInterval.MONTH,
					ZoneId.of("UTC"), null, 1, null, PartitionExpiry.move(db + ".dst_ok", 1));

			try (Connection c = DriverManager.getConnection(sourceUrl(), "sqlapp_mv_nosel", "")) {
				assertEquals(PartitionApplySupport.PermissionCheck.Result.DENIED,
						support.checkExpiryPermissions(c, parent, okPolicy, db).result());
			}
			try (Connection c = DriverManager.getConnection(sourceUrl(), "sqlapp_mv_colsel", "")) {
				assertEquals(PartitionApplySupport.PermissionCheck.Result.DENIED,
						support.checkExpiryPermissions(c, parent, okPolicy, db).result());
			}
			try (Connection c = DriverManager.getConnection(sourceUrl(), "sqlapp_mv_ok", "")) {
				assertEquals(PartitionApplySupport.PermissionCheck.Result.GRANTED,
						support.checkExpiryPermissions(c, parent, okPolicy, db).result());
				PartitionApplyOptions opts = new PartitionApplyOptions(null, Duration.ofSeconds(5),
						Duration.ofSeconds(30), Duration.ofSeconds(10), null, Set.of(PartitionExpiry.Action.MOVE),
						Duration.ofMinutes(5), false);
				PartitionApplyResult applyRes = new PartitionApplier(Clock.systemUTC()).apply(c,
						() -> DriverManager.getConnection(sourceUrl(), "sqlapp_mv_ok", ""), dialect, List.of(okPolicy),
						opts, (conn2, p) -> PartitionCatalogReader.read(conn2, dialect, p),
						new FileRunRecorder(runsDir));
				assertTrue(applyRes.isSuccessful(), () -> applyRes.results().toString());
				assertEquals(0L, activeRowCount(st, db, "src", "202401"));
				assertEquals(1L, activeRowCount(st, db, "dst_ok", "202401"));
			}
		} finally {
			try (Connection c = open(); Statement st = c.createStatement()) {
				st.execute("DROP USER IF EXISTS sqlapp_mv_nosel");
				st.execute("DROP USER IF EXISTS sqlapp_mv_colsel");
				st.execute("DROP USER IF EXISTS sqlapp_mv_ok");
			} catch (SQLException ignored) {
			}
			dropDatabase(db);
		}
	}

	/**
	 * Simulates mid-MOVE disconnect:
	 * <ol>
	 * <li>If a third party dropped the source partition instead of moving it to
	 * target, recovery returns {@code NEEDS_REVIEW} (never
	 * {@code VERIFIED_APPLIED}).</li>
	 * <li>If the MOVE actually arrived on the same-UUID target with a new block and
	 * {@code >= srcRows} increase, recovery returns {@code VERIFIED_APPLIED}.</li>
	 * </ol>
	 */
	@Test
	void recoversSimulatedMidMoveDisconnectAndDetectsThirdPartyDrop(@TempDir Path runsDir) throws Exception {
		String db = "sqlapp_test_pm_move_disc";
		try (Connection setupConn = open(); Statement st = setupConn.createStatement()) {
			st.execute("DROP DATABASE IF EXISTS " + db);
			st.execute("CREATE DATABASE " + db);
			String schema = " (id UInt64, ts DateTime('UTC')) ENGINE = MergeTree PARTITION BY toYYYYMM(ts) ORDER BY id";
			st.execute("CREATE TABLE " + db + ".src" + schema);
			st.execute("CREATE TABLE " + db + ".dst" + schema);
			st.execute("INSERT INTO " + db + ".src VALUES (1, '2024-01-15 00:00:00'), (2, '2024-02-15 00:00:00')");

			PartitionPolicy policy = new PartitionPolicy("ch-mv-disc", db, "src", PartitionInterval.MONTH,
					ZoneId.of("UTC"), null, 1, null, PartitionExpiry.move(db + ".dst", 1));
			PartitionApplyOptions options = new PartitionApplyOptions(null, Duration.ofSeconds(5),
					Duration.ofSeconds(30), Duration.ofSeconds(10), null, Set.of(PartitionExpiry.Action.MOVE),
					Duration.ofMinutes(5), false);
			Dialect realDialect = DialectResolver.getInstance().getDialect(setupConn);

			// Case 1: Third party drops source 202401 instead of moving it -> NEEDS_REVIEW
			// (NOT VERIFIED_APPLIED!)
			Dialect thirdPartyDropDialect = dialectWithCustomSupport(realDialect,
					new ClickHousePartitionApplySupport() {
						@Override
						public void executeExpiry(Connection connection, TableIdentity parent,
								PartitionExpiry.Action action, PlannedPartition expiry, Duration lockTimeout,
								Duration statementTimeout, List<String> executed) throws SQLException {
							try (Statement s = connection.createStatement()) {
								s.execute("ALTER TABLE " + db + ".src DROP PARTITION ID '202401'");
							}
							throw new SQLNonTransientConnectionException("Simulated disconnect after third-party DROP",
									"08006");
						}
					});
			try (Connection c1 = open()) {
				PartitionApplyResult r1 = new PartitionApplier(Clock.systemUTC()).apply(c1, this::open,
						thirdPartyDropDialect, List.of(policy), options,
						(c, p) -> PartitionCatalogReader.read(c, realDialect, p), new FileRunRecorder(runsDir));
				assertFalse(r1.isSuccessful());
				assertEquals(PartitionExpiryResult.Status.NEEDS_REVIEW, r1.results().getFirst().expiry().status());
				assertTrue(r1.results().getFirst().expiry().message().contains("arrival"),
						r1.results().getFirst().expiry().message());
				assertEquals(0L, activeRowCount(st, db, "dst", "202401"));
			}

			// Case 2: Real MOVE executes on 202402, then connection drops -> target arrival
			// confirmed -> VERIFIED_APPLIED
			Dialect moveThenDropConnDialect = dialectWithCustomSupport(realDialect,
					new ClickHousePartitionApplySupport() {
						private final AtomicBoolean fired = new AtomicBoolean();

						@Override
						public void executeExpiry(Connection connection, TableIdentity parent,
								PartitionExpiry.Action action, PlannedPartition expiry, Duration lockTimeout,
								Duration statementTimeout, List<String> executed) throws SQLException {
							super.executeExpiry(connection, parent, action, expiry, lockTimeout, statementTimeout,
									executed);
							if (fired.compareAndSet(false, true)) {
								throw new SQLNonTransientConnectionException("Simulated disconnect after MOVE",
										"08006");
							}
						}
					});
			try (Connection c2 = open()) {
				PartitionApplyResult r2 = new PartitionApplier(Clock.systemUTC()).apply(c2, this::open,
						moveThenDropConnDialect, List.of(policy), options,
						(c, p) -> PartitionCatalogReader.read(c, realDialect, p), new FileRunRecorder(runsDir));
				assertTrue(r2.isSuccessful(), () -> r2.results().toString());
				assertEquals(PartitionExpiryResult.Status.VERIFIED_APPLIED, r2.results().getFirst().expiry().status());
				assertEquals(0L, activeRowCount(st, db, "src", "202402"));
				assertEquals(1L, activeRowCount(st, db, "dst", "202402"));
			}
		} finally {
			dropDatabase(db);
		}
	}

	@Test
	void moveSucceedsWhenReplacingMergeTreeDeduplicatesBetweenSnapshotAndMove(@TempDir Path runsDir) throws Exception {
		String db = "sqlapp_test_pm_move_dedup";
		try (Connection conn = open(); Statement st = conn.createStatement()) {
			st.execute("DROP DATABASE IF EXISTS " + db);
			st.execute("CREATE DATABASE " + db);
			String schema = " (id UInt64, ver UInt64, ts DateTime('UTC')) ENGINE = ReplacingMergeTree(ver) PARTITION BY toYYYYMM(ts) ORDER BY id";
			st.execute("CREATE TABLE " + db + ".src" + schema);
			st.execute("CREATE TABLE " + db + ".dst" + schema);
			// Pause merges and insert 3 duplicate versions of id=1 in 3 separate parts
			// (srcRows = 3)
			st.execute("SYSTEM STOP MERGES " + db + ".src");
			st.execute("INSERT INTO " + db + ".src VALUES (1, 1, '2024-01-15 00:00:00')");
			st.execute("INSERT INTO " + db + ".src VALUES (1, 2, '2024-01-15 00:00:00')");
			st.execute("INSERT INTO " + db + ".src VALUES (1, 3, '2024-01-15 00:00:00')");
			assertEquals(3L, activeRowCount(st, db, "src", "202401"));

			Dialect realDialect = DialectResolver.getInstance().getDialect(conn);
			// Force deduplicating merge right AFTER snapshot capture (srcRows=3) and BEFORE
			// MOVE executes (moves 1 row)
			Dialect dedupBeforeMove = dialectWithCustomSupport(realDialect, new ClickHousePartitionApplySupport() {
				@Override
				public void executeExpiry(Connection connection, TableIdentity parent, PartitionExpiry.Action action,
						PlannedPartition expiry, Duration lockTimeout, Duration statementTimeout, List<String> executed)
						throws SQLException {
					try (Statement s = connection.createStatement()) {
						s.execute("SYSTEM START MERGES " + db + ".src");
						s.execute("OPTIMIZE TABLE " + db + ".src PARTITION ID '202401' FINAL");
					}
					super.executeExpiry(connection, parent, action, expiry, lockTimeout, statementTimeout, executed);
				}
			});

			PartitionPolicy policy = new PartitionPolicy("ch-mv-dedup", db, "src", PartitionInterval.MONTH,
					ZoneId.of("UTC"), null, 1, null, PartitionExpiry.move(db + ".dst", 1));
			PartitionApplyOptions options = new PartitionApplyOptions(null, Duration.ofSeconds(5),
					Duration.ofSeconds(30), Duration.ofSeconds(10), null, Set.of(PartitionExpiry.Action.MOVE),
					Duration.ofMinutes(5), false);
			PartitionApplyResult res = new PartitionApplier(Clock.systemUTC()).apply(conn, this::open, dedupBeforeMove,
					List.of(policy), options, (c, p) -> PartitionCatalogReader.read(c, realDialect, p),
					new FileRunRecorder(runsDir));
			assertTrue(res.isSuccessful(), () -> res.results().toString());
			assertEquals(PartitionExpiryResult.Status.APPLIED, res.results().getFirst().expiry().status());
			assertEquals(0L, activeRowCount(st, db, "src", "202401"));
			assertEquals(1L, activeRowCount(st, db, "dst", "202401"));
		} finally {
			dropDatabase(db);
		}
	}

	private static Dialect dialectWithCustomSupport(Dialect delegate, PartitionApplySupport customSupport) {
		return new dev.sqlapp.data.db.dialect.clickhouse.ClickHouse(null) {
			private static final long serialVersionUID = 1L;

			@Override
			public PartitionApplySupport createPartitionApplySupport() {
				return customSupport;
			}
		};
	}

	private Connection open() throws SQLException {
		return DriverManager.getConnection(sourceUrl(), "default", "");
	}

	private long activeRowCount(Statement st, String db, String table, String partitionId) throws SQLException {
		try (ResultSet rs = st.executeQuery(
				"SELECT coalesce(sum(rows), 0) FROM system.parts WHERE database = '" + db + "' AND table = '" + table
						+ "' AND partition_id = '" + partitionId + "' AND active = 1 AND rows > 0")) {
			rs.next();
			return rs.getLong(1);
		}
	}

	private void dropDatabase(String db) {
		try (Connection c = open(); Statement st = c.createStatement()) {
			st.execute("DROP DATABASE IF EXISTS " + db);
		} catch (SQLException ignored) {
		}
	}
}
