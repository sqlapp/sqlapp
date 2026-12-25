package dev.sqlapp.data.db.dialect.h2.purge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.maintenance.MaintenanceRun;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.purge.CountMode;
import dev.sqlapp.data.db.maintenance.purge.ForeignKeyPolicy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeAction;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeApplier;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeApplyOptions;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeApplyResult;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeApprovedPlan;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeCutoff;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeFilter;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeMaintenance;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicyResult;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeRetention;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeRunRecorder;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableResult;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.parameter.ParametersContextBuilder;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.sql.SqlComparisonOperator;

/**
 * Row purge on an in-memory H2 2.x database, from the live metadata to the
 * batches and their records.
 */
class H2RowPurgeTest {

	private Connection connection;

	private Dialect dialect;

	private final List<String> records = new ArrayList<>();

	@BeforeEach
	void setUp() throws SQLException {
		connection = DriverManager.getConnection("jdbc:h2:mem:purge_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
		dialect = DialectResolver.getInstance().getDialect(connection);
		try (Statement statement = connection.createStatement()) {
			statement.execute("CREATE TABLE JOB_HISTORY (ID BIGINT PRIMARY KEY, CREATED_AT TIMESTAMP NOT NULL, "
					+ "STATUS VARCHAR(10) NOT NULL)");
			statement.execute("CREATE INDEX IX_JOB_HISTORY_CREATED ON JOB_HISTORY (CREATED_AT)");
			// 25 expired rows, 20 of them CLOSED, and 5 current rows
			for (int i = 1; i <= 25; i++) {
				statement.execute("INSERT INTO JOB_HISTORY VALUES (" + i + ", TIMESTAMP '2020-01-01 00:00:00', '"
						+ (i <= 20 ? "CLOSED" : "OPEN") + "')");
			}
			for (int i = 26; i <= 30; i++) {
				statement.execute("INSERT INTO JOB_HISTORY VALUES (" + i + ", CURRENT_TIMESTAMP, 'CLOSED')");
			}
		}
	}

	@AfterEach
	void tearDown() throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.execute("SHUTDOWN");
		}
		connection.close();
	}

	private static RowPurgePolicy policy(RowPurgeAction action, RowPurgePolicy.Execution execution,
			RowPurgeFilter... filters) {
		return new RowPurgePolicy("jobs", null, "PUBLIC", "JOB_HISTORY", "CREATED_AT", ZoneOffset.UTC,
				new RowPurgeRetention(RowPurgeRetention.Unit.DAY, 90), null, List.of(filters), action, execution);
	}

	private static RowPurgePolicy.Execution execution(int batchSize, long maxRowsPerRun) {
		return new RowPurgePolicy.Execution(batchSize, maxRowsPerRun, Duration.ofMinutes(1), Duration.ZERO, true,
				ForeignKeyPolicy.DENY, false, 0);
	}

	private List<Table> tables(Connection c, List<RowPurgePolicy> policies) {
		Set<String> schemas = new LinkedHashSet<>();
		Set<String> names = new LinkedHashSet<>();
		policies.forEach(p -> {
			schemas.add(p.schemaName());
			names.add(p.tableName());
		});
		ParametersContext context = ParametersContextBuilder.create()
				.schemaName(SqlComparisonOperator.IN, schemas.toArray(new String[0]))
				.tableName(SqlComparisonOperator.IN, names.toArray(new String[0])).build();
		return dialect.getCatalogReader().getSchemaReader().getTableReader().getAllFull(c, context);
	}

	private RowPurgePolicyResult plan(RowPurgePolicy policy, CountMode mode) throws SQLException {
		List<RowPurgePolicyResult> results = RowPurgeMaintenance.plan(connection, dialect,
				tables(connection, List.of(policy)), List.of(policy), Instant.now(), mode);
		assertEquals(1, results.size());
		return results.getFirst();
	}

	private RowPurgeApplyResult apply(RowPurgePolicy policy, boolean allowDelete, RowPurgeApprovedPlan approved)
			throws SQLException {
		RowPurgeApplyOptions options = new RowPurgeApplyOptions("run-1", null, null, null, allowDelete, approved);
		return new RowPurgeApplier().apply(connection, dialect, List.of(policy), options, this::tables, recorder());
	}

	private long count(String where) throws SQLException {
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM JOB_HISTORY WHERE " + where)) {
			rs.next();
			return rs.getLong(1);
		}
	}

	@Test
	void plansWithABoundedCountAndTheDeleteTemplate() throws SQLException {
		RowPurgePolicyResult result = plan(policy(RowPurgeAction.DELETE, execution(4, 10)), CountMode.BOUNDED);
		assertEquals(RowPurgePolicyResult.Status.CHANGES, result.status(), result.issues().toString());
		// counted up to maxRowsPerRun + 1 rows, reported up to maxRowsPerRun
		assertEquals(10L, result.estimate().estimatedRows());
		assertTrue(result.estimate().moreRowsExist());
		assertTrue(result.sqlTemplate().contains("FETCH FIRST ? ROWS ONLY"), result.sqlTemplate());
		assertEquals(H2RowPurgeSupport.STRATEGY.id(), result.target().batchStrategy());
		assertTrue(result.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.IN_JVM_RUN_LOCK));
		assertEquals(25L,
				plan(policy(RowPurgeAction.DELETE, execution(4, 10)), CountMode.EXACT).estimate().estimatedRows());
		assertNull(plan(policy(RowPurgeAction.DELETE, execution(4, 10)), CountMode.NONE).estimate().estimatedRows());
	}

	@Test
	void reportsWithoutAnAction() throws SQLException {
		RowPurgeApplyResult result = apply(policy(null, execution(4, 10)), true, null);
		assertEquals(RowPurgeTableResult.Status.NO_CHANGE, result.results().getFirst().status());
		assertEquals(30, count("1 = 1"));
	}

	@Test
	void deletesInBatchesUpToMaxRowsPerRun() throws SQLException {
		RowPurgeApplyResult result = apply(policy(RowPurgeAction.DELETE, execution(4, 10)), true, null);
		RowPurgeTableResult table = result.results().getFirst();
		assertEquals(RowPurgeTableResult.Status.APPLIED, table.status(), table.message());
		assertEquals(10, table.deletedRows());
		assertEquals(3, table.completedBatches());
		assertEquals(RowPurgeTableResult.StopReason.MAX_ROWS_REACHED, table.stopReason());
		assertTrue(result.isSuccessful());
		assertEquals(RowPurgeApplyResult.ConnectionState.OPEN, result.connectionState());
		assertEquals(15, count("CREATED_AT < TIMESTAMP '2021-01-01 00:00:00'"));
		assertEquals(5, count("CREATED_AT > TIMESTAMP '2021-01-01 00:00:00'"));
		assertEquals(List.of("start run-1", "tableStarted jobs", "tableFinished jobs APPLIED", "finish true"), records);
		// a later run deletes the rest and stops on an empty batch
		RowPurgeTableResult rest = apply(policy(RowPurgeAction.DELETE, execution(100, 1000)), true, null).results()
				.getFirst();
		assertEquals(15, rest.deletedRows());
		assertEquals(RowPurgeTableResult.StopReason.NO_ROWS_DELETED, rest.stopReason());
		assertEquals(5, count("1 = 1"));
	}

	@Test
	void deletesOnlyTheRowsOfTheFilters() throws SQLException {
		RowPurgeTableResult table = apply(policy(RowPurgeAction.DELETE, execution(7, 1000),
				new RowPurgeFilter("STATUS", RowPurgeFilter.Operator.EQUALS, List.of("CLOSED"))), true, null).results()
				.getFirst();
		assertEquals(20, table.deletedRows());
		assertEquals(5, count("STATUS = 'OPEN'"));
		assertEquals(5, count("STATUS = 'CLOSED'"));
	}

	@Test
	void doesNotDeleteUnlessTheApplyAllowsIt() throws SQLException {
		RowPurgeApplyResult result = apply(policy(RowPurgeAction.DELETE, execution(4, 10)), false, null);
		RowPurgeTableResult table = result.results().getFirst();
		assertEquals(RowPurgeTableResult.Status.NOT_ALLOWED, table.status());
		assertTrue(table.message().contains("ROW_DELETE"), table.message());
		assertFalse(table.status().isFailure());
		assertEquals(30, count("1 = 1"));
	}

	@Test
	void appliesAnApprovedPlanAndRefusesAChangedOne() throws SQLException {
		RowPurgePolicy policy = policy(RowPurgeAction.DELETE, execution(4, 10));
		RowPurgePolicyResult planned = plan(policy, CountMode.NONE);
		RowPurgeApprovedPlan.Entry entry = new RowPurgeApprovedPlan.Entry(planned.planId(), planned.table().id(),
				planned.table().uid(), planned.policyFingerprint(), planned.stateFingerprint(), RowPurgeAction.DELETE,
				planned.cutoff());
		RowPurgeApprovedPlan approved = new RowPurgeApprovedPlan(new H2MaintenanceSessionSupport().identify(connection),
				Map.of("jobs", entry));
		RowPurgeTableResult applied = apply(policy, true, approved).results().getFirst();
		assertEquals(RowPurgeTableResult.Status.APPLIED, applied.status(), applied.message());
		assertEquals(planned.cutoff(), applied.approvedCutoff());
		assertEquals(planned.planId(), applied.approvedPlanId());

		RowPurgeApprovedPlan stale = new RowPurgeApprovedPlan(approved.database(),
				Map.of("jobs", new RowPurgeApprovedPlan.Entry(entry.planId(), entry.tableId(), entry.tableUid(),
						entry.policyFingerprint(), "other", entry.action(), entry.cutoff())));
		RowPurgeTableResult refused = apply(policy, true, stale).results().getFirst();
		assertEquals(RowPurgeTableResult.Status.NOT_APPLIED, refused.status());
		assertTrue(refused.message().contains("differs from the approved plan"), refused.message());
		assertEquals(20, count("1 = 1"));

		RowPurgeTableResult missing = apply(policy, true, new RowPurgeApprovedPlan(approved.database(), Map.of()))
				.results().getFirst();
		assertEquals(RowPurgeTableResult.Status.NOT_APPLIED, missing.status());
	}

	@Test
	void defersATableLockedByAnotherRun() throws SQLException {
		H2MaintenanceSessionSupport session = new H2MaintenanceSessionSupport();
		TableIdentity table = session.resolveTable(connection, "PUBLIC", "JOB_HISTORY");
		try (Connection other = DriverManager.getConnection(connection.getMetaData().getURL())) {
			assertTrue(session.tryLockSession(other, table));
			RowPurgeTableResult result = apply(policy(RowPurgeAction.DELETE, execution(4, 10)), true, null).results()
					.getFirst();
			assertEquals(RowPurgeTableResult.Status.DEFERRED_CONCURRENT, result.status());
			assertFalse(result.status().isFailure());
			assertTrue(session.unlockSession(other, table));
		}
		assertEquals(30, count("1 = 1"));
		// the lock of the run is given back
		RowPurgeTableResult next = apply(policy(RowPurgeAction.DELETE, execution(4, 4)), true, null).results()
				.getFirst();
		assertEquals(RowPurgeTableResult.Status.APPLIED, next.status(), next.message());
		try (Connection other = DriverManager.getConnection(connection.getMetaData().getURL())) {
			assertTrue(session.tryLockSession(other, table));
			assertTrue(session.unlockSession(other, table));
		}
	}

	@Test
	void restoresTheLockTimeoutOfTheSession() throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.execute("SET LOCK_TIMEOUT 1234");
		}
		apply(policy(RowPurgeAction.DELETE, execution(4, 4)), true, null);
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT LOCK_TIMEOUT()")) {
			rs.next();
			assertEquals(1234, rs.getInt(1));
		}
		assertTrue(connection.getAutoCommit());
	}

	@Test
	void reportsATableWithoutAUsableIndex() throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.execute("DROP INDEX IX_JOB_HISTORY_CREATED");
		}
		RowPurgePolicyResult result = plan(policy(RowPurgeAction.DELETE, execution(4, 10)), CountMode.NONE);
		assertEquals(RowPurgePolicyResult.Status.VALIDATION_FAILED, result.status());
		assertTrue(result.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.MISSING_INDEX),
				result.issues().toString());
	}

	private RowPurgeRunRecorder recorder() {
		return new RowPurgeRunRecorder() {
			@Override
			public void start(MaintenanceRun run) {
				records.add("start " + run.runId());
			}

			@Override
			public void tableStarted(MaintenanceRun run, RowPurgePolicyResult plan, TableIdentity table,
					RowPurgeCutoff effectiveCutoff, RowPurgeCutoff approvedCutoff) {
				records.add("tableStarted " + plan.policy().id());
			}

			@Override
			public void tableFinished(MaintenanceRun run, RowPurgeTableResult result) {
				records.add("tableFinished " + result.policyId() + " " + result.status());
			}

			@Override
			public void finish(RowPurgeApplyResult result) {
				records.add("finish " + result.isSuccessful());
			}
		};
	}
}
