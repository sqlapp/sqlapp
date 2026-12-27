/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.purge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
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
 * SQL, table kinds, session settings and failure classification of row purge on
 * SAP ASE, without a database.
 */
class SybaseRowPurgeSupportTest {

	private static final Dialect DIALECT = DialectResolver.getInstance().getDialect("Adaptive Server Enterprise", 16,
			0, 0);

	private final SybaseRowPurgeSupport support = new SybaseRowPurgeSupport(DIALECT);

	private static RowPurgePlan plan(List<RowPurgeFilter> filters) {
		Table table = new Table("jobs");
		table.setSchemaName("dbo");
		table.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("created_at").setDataType(DataType.DATETIME));
		table.getColumns().add(new Column("status").setDataType(DataType.VARCHAR));
		table.getColumns().add(new Column("closed_on").setDataType(DataType.TIMESTAMP));
		RowPurgePolicy policy = new RowPurgePolicy("jobs", null, "dbo", "jobs", "created_at", ZoneId.of("UTC"),
				new RowPurgeRetention(RowPurgeRetention.Unit.DAY, 90), null, filters, RowPurgeAction.DELETE,
				new RowPurgePolicy.Execution(1000, 100000, Duration.ofMinutes(10), Duration.ZERO, false,
						ForeignKeyPolicy.DENY, false, 0));
		RowPurgeTableMetadata metadata = new RowPurgeTableMetadata(table, RowPurgeTableMetadata.Kind.REGULAR,
				SybaseRowPurgeSupport.STRATEGY, Set.of(), List.of(), List.of(), List.of());
		return new RowPurgePlanner().plan(policy, List.of(metadata), Instant.parse("2026-12-25T00:00:00Z"));
	}

	@Test
	void dialectsFrom15_7CreateRowPurgeWithARunLockInTheJvm() {
		assertInstanceOf(SybaseRowPurgeSupport.class, DIALECT.createRowPurgeSupport());
		assertInstanceOf(SybaseMaintenanceSessionSupport.class, DIALECT.createMaintenanceSessionSupport());
		assertTrue(DIALECT.createRowPurgeSupport().isInJvmRunLock());
		assertInstanceOf(SybaseRowPurgeSupport.class, DialectResolver.getInstance()
				.getDialect("Adaptive Server Enterprise", 15, 7, 0).createRowPurgeSupport());
		Dialect older = DialectResolver.getInstance().getDialect("Adaptive Server Enterprise", 15, 5, 0);
		assertNull(older.createRowPurgeSupport());
		assertNull(older.createMaintenanceSessionSupport());
	}

	@Test
	void limitsTheBatchWithSetRowcountAndPutsItBack() {
		RowPurgePlan plan = plan(List.of(new RowPurgeFilter("status", RowPurgeFilter.Operator.IN, List.of("A", "B"))));
		assertFalse(plan.hasErrors(), plan.issues().toString());
		RowPurgeStatement statement = support.deleteStatement(plan);
		assertEquals("declare @n int select @n = ? set rowcount @n delete from [dbo].[jobs] "
				+ "where [created_at] < ? AND [status] IN (?, ?) set rowcount 0", statement.sql());
		assertEquals(List.of(RowPurgeStatement.Marker.LIMIT, RowPurgeStatement.Marker.JDBC_CUTOFF, "A", "B"),
				statement.parameters());
	}

	@Test
	void countsEveryMatchingRowInBothModes() {
		RowPurgePlan plan = plan(List.of());
		String exact = "SELECT count_big(*) FROM [dbo].[jobs] WHERE [created_at] < ?";
		assertEquals(exact, support.countStatement(plan, CountMode.EXACT).sql());
		assertEquals(exact, support.countStatement(plan, CountMode.BOUNDED).sql());
		assertEquals(List.of(RowPurgeStatement.Marker.JDBC_CUTOFF),
				support.countStatement(plan, CountMode.BOUNDED).parameters());
	}

	/** jTDS binds no {@code java.time} value. */
	@Test
	void bindsTemporalFilterValuesAsJdbcValues() {
		RowPurgePlan plan = plan(List.of(new RowPurgeFilter("closed_on", RowPurgeFilter.Operator.EQUALS,
				List.of("2020-01-01 00:00:00"))));
		assertFalse(plan.hasErrors(), plan.issues().toString());
		assertEquals(List.of(RowPurgeStatement.Marker.LIMIT, RowPurgeStatement.Marker.JDBC_CUTOFF,
				Timestamp.valueOf(LocalDateTime.of(2020, 1, 1, 0, 0))), support.deleteStatement(plan).parameters());
	}

	@Test
	void aTableWithAnEnabledDeleteTriggerIsUnsupported() {
		List<RowPurgePlanIssue> issues = new ArrayList<>();
		assertEquals(RowPurgeTableMetadata.Kind.REGULAR, support.kind(1, List.of(), issues));
		assertEquals(RowPurgeTableMetadata.Kind.PARTITIONED, support.kind(3, List.of(), issues));
		assertTrue(issues.isEmpty());
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, support.kind(1, List.of("jobs_deleted"), issues));
		assertEquals(RowPurgePlanIssue.Code.UNSUPPORTED, issues.get(0).code());
		assertTrue(issues.get(0).message().contains("jobs_deleted"), issues.get(0).message());
	}

	@Test
	void namesTheTablesOfOneCatalogQuery() {
		assertEquals("((u.name = ? AND o.name = ?) OR (u.name = ? AND o.name = ?))",
				SybaseRowPurgeSupport.names("u", "o", 2));
	}

	@Test
	void classifiesDeadlocksLockTimeoutsQueryTimeoutsAndReferences() {
		assertEquals(FailureKind.DEADLOCK, support.classify(new SQLException("deadlock", "40001", 1205)));
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException(
				"Could not acquire a lock within the specified wait period", "S1000", 12205)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLException("timed out", "HYT00", 0)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLTimeoutException("timeout")));
		assertEquals(FailureKind.CONSTRAINT,
				support.classify(new SQLException("Dependent foreign key constraint violation", "23000", 547)));
		assertEquals(FailureKind.CONNECTION, support.classify(new SQLException("closed", "08S01", 0)));
		assertEquals(FailureKind.OTHER, support.classify(new SQLException("denied", "S1000", 229)));
	}

	@Test
	void setsTheLockWaitInWholeSecondsAndPutsTheServerDefaultBack() {
		assertEquals(0, SybaseMaintenanceSessionSupport.seconds(null, 1));
		assertEquals(0, SybaseMaintenanceSessionSupport.seconds(Duration.ZERO, 1));
		assertEquals(1, SybaseMaintenanceSessionSupport.seconds(Duration.ofMillis(200), 1));
		assertEquals(3, SybaseMaintenanceSessionSupport.seconds(Duration.ofMillis(2001), 0));
		assertEquals("set lock wait", SybaseMaintenanceSessionSupport.lockWait(-1));
		assertEquals("set lock wait", SybaseMaintenanceSessionSupport.lockWait(0));
		assertEquals("set lock wait 30", SybaseMaintenanceSessionSupport.lockWait(30));
		assertEquals(5, new SybaseMaintenanceSessionSupport().queryTimeoutSeconds(Duration.ofMillis(4500)));
	}
}
