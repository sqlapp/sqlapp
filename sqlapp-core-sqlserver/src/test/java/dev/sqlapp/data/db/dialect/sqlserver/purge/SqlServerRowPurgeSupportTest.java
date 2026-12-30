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
import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.sqlserver.maintenance.SqlServerMaintenanceSessionSupport;
import dev.sqlapp.data.db.maintenance.purge.CountMode;
import dev.sqlapp.data.db.maintenance.purge.ForeignKeyPolicy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeAction;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeFilter;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlan;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanner;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeRetention;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeStatement;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport.FailureKind;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableMetadata;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

/**
 * SQL, isolation checks, table kinds and failure classification of row purge on
 * SQL Server, without a database.
 */
class SqlServerRowPurgeSupportTest {

	private static final Dialect DIALECT = DialectResolver.getInstance().getDialect("Microsoft SQL Server", 15, 0,
			2000);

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
		assertInstanceOf(SqlServerRowPurgeSupport.class,
				DialectResolver.getInstance().getDialect("Microsoft SQL Server", 13, 0, 4001).createRowPurgeSupport());
		assertNull(
				DialectResolver.getInstance().getDialect("Microsoft SQL Server", 13, 0, 1601).createRowPurgeSupport());
		assertNull(
				DialectResolver.getInstance().getDialect("Microsoft SQL Server", 12, 0, 2000).createRowPurgeSupport());
	}

	@Test
	void deletesTheTopRowsWithThePredicateOnTheDeletedRows() {
		RowPurgePlan plan = plan(DataType.TIMESTAMP, false,
				List.of(new RowPurgeFilter("status", RowPurgeFilter.Operator.IN, List.of("A", "B"))));
		assertFalse(plan.hasErrors(), plan.issues().toString());
		RowPurgeStatement statement = support.deleteStatement(plan);
		assertEquals("DELETE TOP (?) FROM [app].[jobs] WHERE [created_at] < ? AND [status] IN (?, ?)", statement.sql());
		assertEquals(List.of(RowPurgeStatement.Marker.LIMIT, RowPurgeStatement.Marker.CUTOFF, "A", "B"),
				statement.parameters());
		assertEquals("SELECT COUNT_BIG(*) FROM (SELECT TOP (?) 1 AS x FROM [app].[jobs] WHERE [created_at] < ? "
				+ "AND [status] IN (?, ?)) s", support.countStatement(plan, CountMode.BOUNDED).sql());
		assertEquals("SELECT COUNT_BIG(*) FROM [app].[jobs] WHERE [created_at] < ? AND [status] IN (?, ?)",
				support.countStatement(plan, CountMode.EXACT).sql());
	}

	@Test
	void skipLockedIsUnsupportedAsReadpastSkipsOnlyTheLocksOfTheReadIndex() {
		RowPurgePlan plan = plan(DataType.TIMESTAMP, true, List.of());
		assertTrue(plan.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.UNSUPPORTED_OPTION),
				plan.issues().toString());
	}

	@Test
	void castsTheCutoffOfDatetimeColumnsToTheirType() {
		assertEquals("DELETE TOP (?) FROM [app].[jobs] WHERE [created_at] < CAST(? AS datetime)",
				support.deleteStatement(plan(DataType.DATETIME, false, List.of())).sql());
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
	void recommendsLargerBatchSizeAndWarnsForColumnstoreIndexes() {
		List<RowPurgePlanIssue> rowstoreIssues = new ArrayList<>();
		assertEquals(SqlServerRowPurgeSupport.ROWSTORE_BATCH_SIZE,
				support.recommendedBatchSize(false, false, rowstoreIssues));
		assertTrue(rowstoreIssues.isEmpty());

		List<RowPurgePlanIssue> cciIssues = new ArrayList<>();
		assertEquals(SqlServerRowPurgeSupport.COLUMNSTORE_BATCH_SIZE,
				support.recommendedBatchSize(true, false, cciIssues));
		assertEquals(1, cciIssues.size());
		assertEquals(RowPurgePlanIssue.Code.COLUMN_STORE_TABLE, cciIssues.getFirst().code());
		assertFalse(cciIssues.getFirst().isError());

		List<RowPurgePlanIssue> ncciIssues = new ArrayList<>();
		assertEquals(SqlServerRowPurgeSupport.ROWSTORE_BATCH_SIZE,
				support.recommendedBatchSize(false, true, ncciIssues));
		assertEquals(1, ncciIssues.size());
		assertEquals(RowPurgePlanIssue.Code.COLUMN_STORE_TABLE, ncciIssues.getFirst().code());
		assertFalse(ncciIssues.getFirst().isError());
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
