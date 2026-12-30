package dev.sqlapp.data.db.dialect.db2.purge;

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
 * SQL, table kinds, run lock warning and failure classification of row purge on
 * Db2 LUW, without a database.
 */
class Db2RowPurgeSupportTest {

	private static final Dialect DIALECT = DialectResolver.getInstance().getDialect("db2", 11, 5, null);

	private final Db2RowPurgeSupport support = new Db2RowPurgeSupport(DIALECT);

	private static RowPurgePlan plan(boolean skipLocked, List<RowPurgeFilter> filters) {
		Table table = new Table("JOBS");
		table.setSchemaName("APP");
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("CREATED_AT").setDataType(DataType.TIMESTAMP));
		table.getColumns().add(new Column("STATUS").setDataType(DataType.VARCHAR));
		RowPurgePolicy policy = new RowPurgePolicy("jobs", null, "APP", "JOBS", "CREATED_AT", ZoneId.of("UTC"),
				new RowPurgeRetention(RowPurgeRetention.Unit.DAY, 90), null, filters, RowPurgeAction.DELETE,
				new RowPurgePolicy.Execution(1000, 100000, Duration.ofMinutes(10), Duration.ZERO, false,
						ForeignKeyPolicy.DENY, skipLocked, 0));
		RowPurgeTableMetadata metadata = new RowPurgeTableMetadata(table, RowPurgeTableMetadata.Kind.REGULAR,
				Db2RowPurgeSupport.STRATEGY, Set.of(), List.of(), List.of(), List.of());
		return new RowPurgePlanner().plan(policy, List.of(metadata), Instant.parse("2026-12-25T00:00:00Z"));
	}

	@Test
	void dialectsFrom115CreateRowPurge() {
		assertInstanceOf(Db2RowPurgeSupport.class, DIALECT.createRowPurgeSupport());
		assertInstanceOf(Db2RowPurgeSupport.class,
				DialectResolver.getInstance().getDialect("db2", 12, 1, null).createRowPurgeSupport());
		assertNull(DialectResolver.getInstance().getDialect("db2", 11, 1, null).createRowPurgeSupport());
	}

	@Test
	void deletesABatchWithAFetchClauseAndThePredicateOnTheDeletedRows() {
		RowPurgePlan plan = plan(false,
				List.of(new RowPurgeFilter("STATUS", RowPurgeFilter.Operator.EQUALS, List.of("CLOSED"))));
		assertFalse(plan.hasErrors(), plan.issues().toString());
		RowPurgeStatement statement = support.deleteStatement(plan);
		assertEquals("DELETE FROM \"APP\".\"JOBS\" WHERE \"CREATED_AT\" < ? AND \"STATUS\" = ? "
				+ "FETCH FIRST CAST(? AS INTEGER) ROWS ONLY", statement.sql());
		assertEquals(List.of(RowPurgeStatement.Marker.CUTOFF, "CLOSED", RowPurgeStatement.Marker.LIMIT),
				statement.parameters());
		assertEquals("SELECT COUNT(*) FROM (SELECT 1 FROM \"APP\".\"JOBS\" WHERE \"CREATED_AT\" < ? AND \"STATUS\" = ? "
				+ "FETCH FIRST CAST(? AS INTEGER) ROWS ONLY) s", support.countStatement(plan, CountMode.BOUNDED).sql());
		assertEquals("SELECT COUNT(*) FROM \"APP\".\"JOBS\" WHERE \"CREATED_AT\" < ? AND \"STATUS\" = ?",
				support.countStatement(plan, CountMode.EXACT).sql());
	}

	@Test
	void skipLockedIsUnsupported() {
		RowPurgePlan plan = plan(true, List.of());
		assertTrue(plan.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.UNSUPPORTED_OPTION));
	}

	@Test
	void onlyRegularTablesWithoutSystemTimeArePurged() {
		List<RowPurgePlanIssue> issues = new ArrayList<>();
		assertEquals(RowPurgeTableMetadata.Kind.REGULAR, support.kind("T", "N", false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.PARTITIONED, support.kind("T", "N", true, issues));
		// application-period temporal tables keep their rows in the table itself
		assertEquals(RowPurgeTableMetadata.Kind.REGULAR, support.kind("T", "A", false, issues));
		assertTrue(issues.isEmpty());
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, support.kind("T", "S", false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, support.kind("T", "B", true, issues));
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, support.kind("V", null, false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, support.kind("S", "N", false, issues));
		assertEquals(4, issues.size());
	}

	@Test
	void recommendsLargerBatchSizeAndWarnsForColumnOrganizedTables() {
		List<RowPurgePlanIssue> rowIssues = new ArrayList<>();
		assertEquals(Db2RowPurgeSupport.ROW_ORGANIZED_BATCH_SIZE, support.recommendedBatchSize("R", rowIssues));
		assertTrue(rowIssues.isEmpty());

		List<RowPurgePlanIssue> columnIssues = new ArrayList<>();
		assertEquals(Db2RowPurgeSupport.COLUMN_ORGANIZED_BATCH_SIZE, support.recommendedBatchSize("C", columnIssues));
		assertEquals(1, columnIssues.size());
		assertEquals(RowPurgePlanIssue.Code.COLUMN_STORE_TABLE, columnIssues.getFirst().code());
		assertFalse(columnIssues.getFirst().isError());
	}

	@Test
	void warnsWhenTheRunLockIsInTheJvm() {
		RowPurgePlan plan = plan(false, List.of());
		List<RowPurgePlanIssue> inJvm = support.executionIssues(Map.of(Db2RowPurgeSupport.RUN_LOCK, "IN_JVM"), plan);
		assertEquals(RowPurgePlanIssue.Code.IN_JVM_RUN_LOCK, inJvm.getFirst().code());
		assertFalse(inJvm.getFirst().isError());
		assertEquals(List.of(), support.executionIssues(Map.of(Db2RowPurgeSupport.RUN_LOCK, "DBMS_LOCK"), plan));
	}

	@Test
	void reasonCodeTellsLockTimeoutsFromDeadlocks() {
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException(
				"DB2 SQL Error: SQLCODE=-911, SQLSTATE=40001, SQLERRMC=68, DRIVER=4.33.31", "40001", -911)));
		assertEquals(FailureKind.DEADLOCK, support.classify(new SQLException(
				"DB2 SQL Error: SQLCODE=-911, SQLSTATE=40001, SQLERRMC=2, DRIVER=4.33.31", "40001", -911)));
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException(
				"The current transaction has been rolled back because of a deadlock or timeout.  Reason code \"68\".",
				"40001", -911)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLException("interrupted", "57014", -952)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLTimeoutException("timeout")));
		assertEquals(FailureKind.CONSTRAINT, support.classify(new SQLException("restricted", "23504", -532)));
		assertEquals(FailureKind.CONNECTION, support.classify(new SQLException("link", "08001", -4499)));
		assertEquals(FailureKind.OTHER, support.classify(new SQLException("denied", "42501", -551)));
	}

	@Test
	void namesTheTablesOfACatalogQueryWithoutRowValueLists() {
		assertEquals("((TABSCHEMA = ? AND TABNAME = ?) OR (TABSCHEMA = ? AND TABNAME = ?))",
				Db2RowPurgeSupport.names("TABSCHEMA", "TABNAME", 2));
	}
}
