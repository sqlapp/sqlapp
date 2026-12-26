package dev.sqlapp.data.db.dialect.mysql.purge;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
 * SQL, settings checks and failure classification of row purge on MySQL,
 * without a database.
 */
class MySqlRowPurgeSupportTest {

	private static final Dialect DIALECT = DialectResolver.getInstance().getDialect("mysql", 8, 0, 36);

	private final MySqlRowPurgeSupport support = new MySqlRowPurgeSupport(DIALECT);

	static Table table(DataType expiryType) {
		Table table = new Table("jobs");
		table.setSchemaName("app");
		table.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("created_at").setDataType(expiryType));
		table.getColumns().add(new Column("status").setDataType(DataType.VARCHAR));
		return table;
	}

	static RowPurgePlan plan(Table table, boolean skipLocked, List<RowPurgeFilter> filters,
			dev.sqlapp.data.db.maintenance.purge.RowPurgeBatchStrategy strategy) {
		RowPurgePolicy policy = new RowPurgePolicy("jobs", null, "app", "jobs", "created_at", ZoneId.of("UTC"),
				new RowPurgeRetention(RowPurgeRetention.Unit.DAY, 90), null, filters, RowPurgeAction.DELETE,
				new RowPurgePolicy.Execution(1000, 100000, Duration.ofMinutes(10), Duration.ZERO, false,
						ForeignKeyPolicy.DENY, skipLocked, 0));
		RowPurgeTableMetadata metadata = new RowPurgeTableMetadata(table, RowPurgeTableMetadata.Kind.REGULAR, strategy,
				Set.of(), List.of(), List.of(), List.of());
		return new RowPurgePlanner().plan(policy, List.of(metadata), Instant.parse("2026-12-25T00:00:00Z"));
	}

	private static RowPurgePlan plan(List<RowPurgeFilter> filters) {
		return plan(table(DataType.TIMESTAMP), false, filters, MySqlRowPurgeSupport.STRATEGY);
	}

	@Test
	void dialectsFrom80CreateRowPurgeAndTheSessionWithInnodbLockWait() {
		assertInstanceOf(MySqlRowPurgeSupport.class, DIALECT.createRowPurgeSupport());
		assertInstanceOf(MySqlRowPurgeSessionSupport.class, DIALECT.createMaintenanceSessionSupport());
		assertInstanceOf(MySqlRowPurgeSupport.class,
				DialectResolver.getInstance().getDialect("mysql", 8, 4, 0).createRowPurgeSupport());
		assertNull(DialectResolver.getInstance().getDialect("mysql", 5, 7, 0).createRowPurgeSupport());
	}

	@Test
	void deletesABatchWithThePredicateOnTheDeletedRowsAndNoOrder() {
		RowPurgePlan plan = plan(List.of(new RowPurgeFilter("status", RowPurgeFilter.Operator.IN, List.of("A", "B"))));
		assertTrue(!plan.hasErrors(), plan.issues().toString());
		RowPurgeStatement statement = support.deleteStatement(plan);
		assertEquals("DELETE FROM `app`.`jobs` WHERE `created_at` < ? AND `status` IN (?, ?) LIMIT ?", statement.sql());
		assertEquals(List.of(RowPurgeStatement.Marker.CUTOFF, "A", "B", RowPurgeStatement.Marker.LIMIT),
				statement.parameters());
	}

	@Test
	void countsBoundedWithALimitAndExactWithout() {
		RowPurgePlan plan = plan(List.of());
		RowPurgeStatement bounded = support.countStatement(plan, CountMode.BOUNDED);
		assertEquals("SELECT COUNT(*) FROM (SELECT 1 FROM `app`.`jobs` WHERE `created_at` < ? LIMIT ?) s",
				bounded.sql());
		assertEquals(List.of(RowPurgeStatement.Marker.CUTOFF, RowPurgeStatement.Marker.LIMIT), bounded.parameters());
		RowPurgeStatement exact = support.countStatement(plan, CountMode.EXACT);
		assertEquals("SELECT COUNT(*) FROM `app`.`jobs` WHERE `created_at` < ?", exact.sql());
		assertEquals(List.of(RowPurgeStatement.Marker.CUTOFF), exact.parameters());
	}

	@Test
	void skipLockedIsUnsupported() {
		RowPurgePlan plan = plan(table(DataType.TIMESTAMP), true, List.of(), MySqlRowPurgeSupport.STRATEGY);
		assertTrue(plan.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.UNSUPPORTED_OPTION),
				plan.issues().toString());
	}

	@Test
	void timestampColumnsAreUnsupportedAndDatetimeIsSupported() {
		// MySQL TIMESTAMP is read as TIMESTAMPVERSION; DATETIME as TIMESTAMP
		RowPurgePlan timestamp = plan(table(DataType.TIMESTAMPVERSION), false, List.of(),
				MySqlRowPurgeSupport.STRATEGY);
		assertTrue(
				timestamp.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.UNSUPPORTED_COLUMN_TYPE),
				timestamp.issues().toString());
		assertTrue(!plan(List.of()).hasErrors());
	}

	@Test
	void statementFormatOfALoggingSessionIsUnsafe() {
		RowPurgePlan plan = plan(List.of());
		List<RowPurgePlanIssue> unsafe = support.executionIssues(settings("1", "1", "STATEMENT"), plan);
		assertEquals(1, unsafe.size());
		assertEquals(RowPurgePlanIssue.Code.UNSAFE_EXECUTION_SETTING, unsafe.getFirst().code());
		assertTrue(unsafe.getFirst().isError());
		assertEquals(List.of(), support.executionIssues(settings("1", "1", "ROW"), plan));
		assertEquals(List.of(), support.executionIssues(settings("1", "1", "MIXED"), plan));
		// a session that does not write the binary log replicates nothing
		assertEquals(List.of(), support.executionIssues(settings("0", "1", "STATEMENT"), plan));
		assertEquals(List.of(), support.executionIssues(settings("1", "0", "STATEMENT"), plan));
		List<RowPurgePlanIssue> unknown = support.executionIssues(Map.of(MySqlRowPurgeSupport.READ_ERROR, "denied"),
				plan);
		assertTrue(unknown.getFirst().isError());
	}

	private static Map<String, String> settings(String logBin, String sqlLogBin, String format) {
		return Map.of(MySqlRowPurgeSupport.LOG_BIN, logBin, MySqlRowPurgeSupport.SQL_LOG_BIN, sqlLogBin,
				MySqlRowPurgeSupport.BINLOG_FORMAT, format);
	}

	@Test
	void onlyInnodbBaseTablesAreSupportedAndPartitioningIsRead() {
		List<RowPurgePlanIssue> issues = new ArrayList<>();
		assertEquals(RowPurgeTableMetadata.Kind.REGULAR, support.kind("BASE TABLE", "InnoDB", "", issues));
		assertEquals(RowPurgeTableMetadata.Kind.PARTITIONED,
				support.kind("BASE TABLE", "InnoDB", "partitioned", issues));
		assertTrue(issues.isEmpty());
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, support.kind("BASE TABLE", "MyISAM", "", issues));
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, support.kind("VIEW", null, null, issues));
		assertEquals(2, issues.size());
		assertTrue(issues.stream().allMatch(RowPurgePlanIssue::isError));
	}

	@Test
	void classifiesLockWaitsDeadlocksTimeoutsAndReferences() {
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException("wait", "HY000", 1205)));
		assertEquals(FailureKind.DEADLOCK, support.classify(new SQLException("deadlock", "40001", 1213)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLException("killed", "70100", 1317)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLTimeoutException("timeout")));
		assertEquals(FailureKind.CONSTRAINT, support.classify(new SQLException("referenced", "23000", 1451)));
		assertEquals(FailureKind.CONNECTION, support.classify(new SQLException("link", "08S01", 0)));
		assertEquals(FailureKind.OTHER, support.classify(new SQLException("denied", "42000", 1142)));
	}

	@Test
	void lockWaitSecondsAreRoundedUp() {
		assertEquals(1, MySqlRowPurgeSessionSupport.seconds(Duration.ofMillis(1)));
		assertEquals(3, MySqlRowPurgeSessionSupport.seconds(Duration.ofSeconds(3)));
		assertEquals(4, MySqlRowPurgeSessionSupport.seconds(Duration.ofMillis(3001)));
	}
}
