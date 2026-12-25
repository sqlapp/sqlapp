package dev.sqlapp.data.db.dialect.sqlserver.purge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.sqlserver.maintenance.SqlServerMaintenanceSessionSupport;
import dev.sqlapp.data.db.purge.CountMode;
import dev.sqlapp.data.db.purge.ForeignKeyPolicy;
import dev.sqlapp.data.db.purge.RowPurgeAction;
import dev.sqlapp.data.db.purge.RowPurgeFilter;
import dev.sqlapp.data.db.purge.RowPurgePlan;
import dev.sqlapp.data.db.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.purge.RowPurgePlanner;
import dev.sqlapp.data.db.purge.RowPurgePolicy;
import dev.sqlapp.data.db.purge.RowPurgeRetention;
import dev.sqlapp.data.db.purge.RowPurgeStatement;
import dev.sqlapp.data.db.purge.RowPurgeSupport.FailureKind;
import dev.sqlapp.data.db.purge.RowPurgeTableMetadata;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

/**
 * SQL, isolation checks, table kinds and failure classification of row purge
 * on SQL Server, without a database.
 */
class SqlServerRowPurgeSupportTest {

	private static final Dialect DIALECT = DialectResolver.getInstance().getDialect("Microsoft SQL Server", 15, 0, 2000);

	private final SqlServerRowPurgeSupport support = new SqlServerRowPurgeSupport(DIALECT);

	private static RowPurgePlan plan(DataType expiryType, boolean skipLocked, List<RowPurgeFilter> filters) {
		Table table = new Table("jobs");
		table.setSchemaName("app");
		table.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("created_at").setDataType(expiryType));
		table.getColumns().add(new Column("status").setDataType(DataType.VARCHAR));
		RowPurgePolicy policy = new RowPurgePolicy("jobs", null, "app", "jobs", "created_at", ZoneId.of("UTC"),
				new RowPurgeRetention(RowPurgeRetention.Unit.DAY, 90), null, filters, RowPurgeAction.DELETE,
				new RowPurgePolicy.Execution(1000, 100000, Duration.ofMinutes(10), Duration.ZERO, false,
						ForeignKeyPolicy.DENY, skipLocked, 0));
		RowPurgeTableMetadata metadata = new RowPurgeTableMetadata(table, RowPurgeTableMetadata.Kind.REGULAR,
				SqlServerRowPurgeSupport.STRATEGY, Set.of(), List.of(), List.of(), List.of());
		return new RowPurgePlanner().plan(policy, List.of(metadata), Instant.parse("2026-12-25T00:00:00Z"));
	}

	@Test
	void dialectsFrom2016Sp1CreateRowPurgeWithTheSessionApplicationLock() {
		assertInstanceOf(SqlServerRowPurgeSupport.class, DIALECT.createRowPurgeSupport());
		assertInstanceOf(SqlServerMaintenanceSessionSupport.class, DIALECT.createMaintenanceSessionSupport());
		assertInstanceOf(SqlServerRowPurgeSupport.class, DialectResolver.getInstance()
				.getDialect("Microsoft SQL Server", 13, 0, 4001).createRowPurgeSupport());
		assertNull(DialectResolver.getInstance().getDialect("Microsoft SQL Server", 13, 0, 1601).createRowPurgeSupport());
		assertNull(DialectResolver.getInstance().getDialect("Microsoft SQL Server", 12, 0, 2000).createRowPurgeSupport());
	}

	@Test
	void deletesTheTopRowsWithThePredicateOnTheDeletedRows() {
		RowPurgePlan plan = plan(DataType.TIMESTAMP, false,
				List.of(new RowPurgeFilter("status", RowPurgeFilter.Operator.IN, List.of("A", "B"))));
		assertFalse(plan.hasErrors(), plan.issues().toString());
		RowPurgeStatement statement = support.deleteStatement(plan);
		assertEquals("DELETE TOP (?) FROM [app].[jobs] WHERE [created_at] < ? AND [status] IN (?, ?)",
				statement.sql());
		assertEquals(List.of(RowPurgeStatement.Marker.LIMIT, RowPurgeStatement.Marker.CUTOFF, "A", "B"),
				statement.parameters());
		assertEquals("SELECT COUNT_BIG(*) FROM (SELECT TOP (?) 1 AS x FROM [app].[jobs] WHERE [created_at] < ? "
				+ "AND [status] IN (?, ?)) s", support.countStatement(plan, CountMode.BOUNDED).sql());
		assertEquals("SELECT COUNT_BIG(*) FROM [app].[jobs] WHERE [created_at] < ? AND [status] IN (?, ?)",
				support.countStatement(plan, CountMode.EXACT).sql());
	}

	@Test
	void skipLockedReadsPastLockedRowsWithLockingReadCommitted() {
		RowPurgePlan plan = plan(DataType.TIMESTAMP, true, List.of());
		assertFalse(plan.hasErrors(), plan.issues().toString());
		assertEquals("DELETE TOP (?) FROM [app].[jobs] WITH (READPAST, READCOMMITTEDLOCK) WHERE [created_at] < ?",
				support.deleteStatement(plan).sql());
	}

	@Test
	void castsTheCutoffOfDatetimeColumnsToTheirType() {
		assertEquals("DELETE TOP (?) FROM [app].[jobs] WHERE [created_at] < CAST(? AS datetime)",
				support.deleteStatement(plan(DataType.DATETIME, false, List.of())).sql());
	}

	@Test
	void skipLockedNeedsReadCommittedOrRepeatableRead() {
		RowPurgePlan skipping = plan(DataType.TIMESTAMP, true, List.of());
		for (String allowed : List.of("READ COMMITTED", "REPEATABLE READ")) {
			assertEquals(List.of(), support.executionIssues(settings(allowed, "true"), skipping));
		}
		for (String refused : List.of("SNAPSHOT", "SERIALIZABLE", "READ UNCOMMITTED")) {
			List<RowPurgePlanIssue> issues = support.executionIssues(settings(refused, "false"), skipping);
			assertEquals(RowPurgePlanIssue.Code.UNSAFE_EXECUTION_SETTING, issues.getFirst().code(), refused);
			assertTrue(issues.getFirst().isError());
		}
		assertTrue(support.executionIssues(Map.of(SqlServerRowPurgeSupport.READ_ERROR, "denied"), skipping).getFirst()
				.isError());
		// without skipLocked any isolation level works
		assertEquals(List.of(),
				support.executionIssues(settings("SNAPSHOT", "false"), plan(DataType.TIMESTAMP, false, List.of())));
	}

	private static Map<String, String> settings(String isolation, String rcsi) {
		return Map.of(SqlServerRowPurgeSupport.ISOLATION, isolation, SqlServerRowPurgeSupport.READ_COMMITTED_SNAPSHOT,
				rcsi);
	}

	@Test
	void temporalMemoryOptimizedExternalAndFileTablesAreUnsupported() {
		List<RowPurgePlanIssue> issues = new ArrayList<>();
		assertEquals(RowPurgeTableMetadata.Kind.REGULAR, support.kind(0, false, false, false, false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.PARTITIONED, support.kind(0, false, false, false, true, issues));
		assertTrue(issues.isEmpty());
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, support.kind(2, false, false, false, false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, support.kind(1, false, false, false, false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, support.kind(0, true, false, false, false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, support.kind(0, false, true, false, false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, support.kind(0, false, false, true, false, issues));
		assertEquals(5, issues.size());
	}

	@Test
	void classifiesDeadlocksLockTimeoutsQueryTimeoutsAndReferences() {
		assertEquals(FailureKind.DEADLOCK, support.classify(new SQLException("deadlock victim", "40001", 1205)));
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException("lock timeout", "S0000", 1222)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLException("timed out", "HYT00", 0)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLTimeoutException("timeout")));
		assertEquals(FailureKind.CONSTRAINT, support.classify(new SQLException("REFERENCE constraint", "23000", 547)));
		assertEquals(FailureKind.CONNECTION, support.classify(new SQLException("closed", "08S01", 0)));
		assertEquals(FailureKind.OTHER, support.classify(new SQLException("denied", "S0005", 229)));
	}
}
