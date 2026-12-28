/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.purge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.cockroach.CockroachDB;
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
 * SQL, table kinds and failure classification of row purge on CockroachDB,
 * without a database. The behavior on a cluster is checked by
 * {@code CockroachRowPurgeTest} in {@code sqlapp-core-dialect-test}.
 */
class CockroachRowPurgeSupportTest {

	private static final CockroachDB DIALECT = new CockroachDB();

	private final CockroachRowPurgeSupport support = new CockroachRowPurgeSupport(DIALECT);

	private static Table table() {
		Table table = new Table("jobs");
		table.setSchemaName("public");
		table.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("created_at").setDataType(DataType.TIMESTAMP));
		table.getColumns().add(new Column("status").setDataType(DataType.VARCHAR));
		return table;
	}

	private static RowPurgePlan plan(boolean skipLocked, List<RowPurgeFilter> filters) {
		RowPurgePolicy policy = new RowPurgePolicy("jobs", null, "public", "jobs", "created_at", ZoneId.of("UTC"),
				new RowPurgeRetention(RowPurgeRetention.Unit.DAY, 90), null, filters, RowPurgeAction.DELETE,
				new RowPurgePolicy.Execution(1000, 100000, Duration.ofMinutes(10), Duration.ZERO, false,
						ForeignKeyPolicy.DENY, skipLocked, 0));
		RowPurgeTableMetadata metadata = new RowPurgeTableMetadata(table(), RowPurgeTableMetadata.Kind.REGULAR,
				CockroachRowPurgeSupport.LIMIT_STRATEGY, Set.of(), List.of(), List.of(), List.of());
		return new RowPurgePlanner().plan(policy, List.of(metadata), Instant.parse("2026-12-25T00:00:00Z"));
	}

	@Test
	void dialectCreatesRowPurgeWithAnInJvmRunLockAndNoPartitionMaintenance() {
		assertInstanceOf(CockroachRowPurgeSupport.class, DIALECT.createRowPurgeSupport());
		assertInstanceOf(CockroachMaintenanceSessionSupport.class, DIALECT.createMaintenanceSessionSupport());
		assertTrue(support.isInJvmRunLock());
		assertNull(DIALECT.createPartitionApplySupport());
	}

	@Test
	void deletesWithARowLimitAndNeedsNoKey() {
		RowPurgePlan plan = plan(false,
				List.of(new RowPurgeFilter("status", RowPurgeFilter.Operator.EQUALS, List.of("CLOSED"))));
		assertFalse(plan.hasErrors(), plan.issues().toString());
		assertEquals(List.of(), plan.target().rowIdentityColumns());
		RowPurgeStatement statement = support.deleteStatement(plan);
		assertEquals("DELETE FROM \"public\".\"jobs\" WHERE \"created_at\" < ? AND \"status\" = ? LIMIT ?",
				statement.sql());
		assertEquals(List.of(RowPurgeStatement.Marker.CUTOFF, "CLOSED", RowPurgeStatement.Marker.LIMIT),
				statement.parameters());
	}

	@Test
	void skipLockedIsUnsupported() {
		RowPurgePlan plan = plan(true, List.of());
		assertTrue(plan.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.UNSUPPORTED_OPTION),
				plan.issues().toString());
	}

	@Test
	void onlyRegularTablesArePurged() {
		List<RowPurgePlanIssue> issues = new ArrayList<>();
		assertEquals(RowPurgeTableMetadata.Kind.REGULAR, support.kind("r", false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, support.kind("v", false, issues));
		assertEquals(CockroachRowPurgeSupport.LIMIT_STRATEGY,
				support.strategy(RowPurgeTableMetadata.Kind.REGULAR, false));
		assertNull(support.strategy(RowPurgeTableMetadata.Kind.UNSUPPORTED, false));
	}

	@Test
	void hashShardedAndNotReadyIndexesAreHandled() {
		String condition = support.rangeIndexCondition();
		assertTrue(condition.startsWith("a.amname = 'prefix'"), condition);
		assertFalse(condition.contains("indisready"), condition);
		assertTrue(condition.contains("crdb\\_internal\\_%\\_shard\\_%"), condition);
	}

	@Test
	void timeoutsAreWholePositiveMilliseconds() {
		assertEquals(1500, CockroachMaintenanceSessionSupport.millis(Duration.ofMillis(1500)));
		assertEquals(2, CockroachMaintenanceSessionSupport.millis(Duration.ofNanos(1_000_001)));
		assertThrows(IllegalArgumentException.class, () -> CockroachMaintenanceSessionSupport.millis(Duration.ZERO));
	}

	@Test
	void classifiesLockWaitsTimeoutsAndRetries() {
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException("lock timeout", "55P03")));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLException("cancel", "57014")));
		assertEquals(FailureKind.DEADLOCK, support.classify(new SQLException("restart", "40001")));
		assertEquals(FailureKind.CONSTRAINT, support.classify(new SQLException("fk", "23503")));
	}
}
