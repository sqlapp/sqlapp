package dev.sqlapp.data.db.dialect.oracle.purge;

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
 * SQL, run lock warning and failure classification of row purge on Oracle,
 * without a database.
 */
class OracleRowPurgeSupportTest {

	private static final Dialect DIALECT = DialectResolver.getInstance().getDialect("Oracle", 19, 0, 0);

	private final OracleRowPurgeSupport support = new OracleRowPurgeSupport(DIALECT);

	private static RowPurgePlan plan(DataType expiryType, boolean skipLocked, List<RowPurgeFilter> filters) {
		Table table = new Table("JOBS");
		table.setSchemaName("APP");
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("CREATED_AT").setDataType(expiryType));
		table.getColumns().add(new Column("STATUS").setDataType(DataType.VARCHAR));
		RowPurgePolicy policy = new RowPurgePolicy("jobs", null, "APP", "JOBS", "CREATED_AT", ZoneId.of("UTC"),
				new RowPurgeRetention(RowPurgeRetention.Unit.DAY, 90), null, filters, RowPurgeAction.DELETE,
				new RowPurgePolicy.Execution(1000, 100000, Duration.ofMinutes(10), Duration.ZERO, false,
						ForeignKeyPolicy.DENY, skipLocked, 0));
		RowPurgeTableMetadata metadata = new RowPurgeTableMetadata(table, RowPurgeTableMetadata.Kind.REGULAR,
				OracleRowPurgeSupport.STRATEGY, Set.of(), List.of(), List.of(), List.of());
		return new RowPurgePlanner().plan(policy, List.of(metadata), Instant.parse("2026-12-25T00:00:00Z"));
	}

	@Test
	void dialectsFrom18cCreateRowPurge() {
		assertInstanceOf(OracleRowPurgeSupport.class, DIALECT.createRowPurgeSupport());
		assertInstanceOf(OracleRowPurgeSupport.class,
				DialectResolver.getInstance().getDialect("Oracle", 18, 0, 0).createRowPurgeSupport());
		assertNull(DialectResolver.getInstance().getDialect("Oracle", 11, 2, 0).createRowPurgeSupport());
		assertNull(DialectResolver.getInstance().getDialect("Oracle", 12, 1, 0).createRowPurgeSupport());
	}

	@Test
	void deletesABatchWithRownumAndThePredicateOnTheDeletedRows() {
		RowPurgePlan plan = plan(DataType.TIMESTAMP, false,
				List.of(new RowPurgeFilter("STATUS", RowPurgeFilter.Operator.EQUALS, List.of("CLOSED"))));
		assertFalse(plan.hasErrors(), plan.issues().toString());
		RowPurgeStatement statement = support.deleteStatement(plan);
		assertEquals("DELETE FROM \"APP\".\"JOBS\" WHERE \"CREATED_AT\" < ? AND \"STATUS\" = ? AND ROWNUM <= ?",
				statement.sql());
		assertEquals(List.of(RowPurgeStatement.Marker.CUTOFF, "CLOSED", RowPurgeStatement.Marker.LIMIT),
				statement.parameters());
	}

	@Test
	void castsTheCutoffOfADateColumnToDateSoThatItsIndexStaysUsable() {
		RowPurgePlan plan = plan(DataType.DATETIME, false, List.of());
		assertFalse(plan.hasErrors(), plan.issues().toString());
		assertEquals("DELETE FROM \"APP\".\"JOBS\" WHERE \"CREATED_AT\" < CAST(? AS DATE) AND ROWNUM <= ?",
				support.deleteStatement(plan).sql());
		assertEquals("SELECT COUNT(*) FROM (SELECT 1 FROM \"APP\".\"JOBS\" WHERE \"CREATED_AT\" < CAST(? AS DATE) "
				+ "AND ROWNUM <= ?)", support.countStatement(plan, CountMode.BOUNDED).sql());
		assertEquals("SELECT COUNT(*) FROM \"APP\".\"JOBS\" WHERE \"CREATED_AT\" < CAST(? AS DATE)",
				support.countStatement(plan, CountMode.EXACT).sql());
	}

	@Test
	void skipLockedIsUnsupported() {
		RowPurgePlan plan = plan(DataType.TIMESTAMP, true, List.of());
		assertTrue(plan.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.UNSUPPORTED_OPTION));
	}

	@Test
	void warnsWhenTheRunLockIsInTheJvm() {
		RowPurgePlan plan = plan(DataType.TIMESTAMP, false, List.of());
		List<RowPurgePlanIssue> inJvm = support.executionIssues(Map.of(OracleRowPurgeSupport.RUN_LOCK, "IN_JVM"), plan);
		assertEquals(RowPurgePlanIssue.Code.IN_JVM_RUN_LOCK, inJvm.getFirst().code());
		assertFalse(inJvm.getFirst().isError());
		assertEquals(List.of(), support.executionIssues(Map.of(OracleRowPurgeSupport.RUN_LOCK, "DBMS_LOCK"), plan));
	}

	@Test
	void classifiesDeadlocksLockWaitsCancelsReferencesAndLostConnections() {
		assertEquals(FailureKind.DEADLOCK, support.classify(new SQLException("ORA-00060", "61000", 60)));
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException("ORA-30006", "61000", 30006)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLException("ORA-01013", "72000", 1013)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLTimeoutException("timeout")));
		assertEquals(FailureKind.CONSTRAINT, support.classify(new SQLException("ORA-02292", "23000", 2292)));
		assertEquals(FailureKind.CONNECTION, support.classify(new SQLException("ORA-03113", "08006", 3113)));
		assertEquals(FailureKind.OTHER, support.classify(new SQLException("ORA-01031", "42000", 1031)));
	}
}
