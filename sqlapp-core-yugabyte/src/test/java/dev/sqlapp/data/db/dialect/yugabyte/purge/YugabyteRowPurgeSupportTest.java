/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.yugabyte.purge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import dev.sqlapp.data.db.dialect.yugabyte.Yugabyte11;
import dev.sqlapp.data.db.dialect.yugabyte.Yugabyte15;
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
import dev.sqlapp.data.schemas.Deferrability;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;

/**
 * SQL, table kinds and failure classification of row purge on YugabyteDB,
 * without a database. The behavior on a cluster is checked by
 * {@code YugabyteRowPurgeTest} in {@code sqlapp-core-dialect-test}.
 */
class YugabyteRowPurgeSupportTest {

	private static final Yugabyte15 DIALECT = new Yugabyte15();

	private final YugabyteRowPurgeSupport support = new YugabyteRowPurgeSupport(DIALECT);

	private static Table table(Deferrability deferrability, String... keys) {
		Table table = new Table("jobs");
		table.setSchemaName("app");
		table.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("tenant").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("created_at").setDataType(DataType.TIMESTAMP));
		table.getColumns().add(new Column("status").setDataType(DataType.VARCHAR));
		if (keys.length > 0) {
			UniqueConstraint pk = new UniqueConstraint("jobs_pkey", true,
					java.util.Arrays.stream(keys).map(k -> table.getColumns().get(k)).toArray(Column[]::new));
			// as the PostgreSQL reader leaves it: deferrability read, enforced not set
			pk.setDeferrability(deferrability);
			table.getConstraints().add(pk);
		}
		return table;
	}

	/** Marks the keys as inspect does, without a connection. */
	private static Table inspected(Table table) {
		for (UniqueConstraint constraint : table.getConstraints().getUniqueConstraints()) {
			if (constraint.getEnforced() == null) {
				constraint.setEnforced(Boolean.TRUE).setValidated(Boolean.TRUE);
			}
		}
		return table;
	}

	private static RowPurgePlan plan(Table table, boolean skipLocked, List<RowPurgeFilter> filters) {
		RowPurgePolicy policy = new RowPurgePolicy("jobs", null, "app", "jobs", "created_at", ZoneId.of("UTC"),
				new RowPurgeRetention(RowPurgeRetention.Unit.DAY, 90), null, filters, RowPurgeAction.DELETE,
				new RowPurgePolicy.Execution(1000, 100000, Duration.ofMinutes(10), Duration.ZERO, false,
						ForeignKeyPolicy.DENY, skipLocked, 0));
		RowPurgeTableMetadata metadata = new RowPurgeTableMetadata(table, RowPurgeTableMetadata.Kind.REGULAR,
				YugabyteRowPurgeSupport.KEY_STRATEGY, Set.of(), List.of(), List.of(), List.of());
		return new RowPurgePlanner().plan(policy, List.of(metadata), Instant.parse("2026-12-25T00:00:00Z"));
	}

	@Test
	void ysql15PurgesWithItsOwnSessionAndYsql11DoesNot() throws SQLException {
		assertInstanceOf(YugabyteRowPurgeSupport.class, DIALECT.createRowPurgeSupport());
		YugabyteMaintenanceSessionSupport session = assertInstanceOf(YugabyteMaintenanceSessionSupport.class,
				DIALECT.createMaintenanceSessionSupport());
		// row purge runs no DDL, so the setting for DDL in a transaction is not needed
		assertNull(session.applyProblem(null));
		assertNull(new Yugabyte11().createRowPurgeSupport());
	}

	@Test
	void locksAndDeletesTheRowsOfABatchByTheirKey() {
		RowPurgePlan plan = plan(inspected(table(Deferrability.NotDeferrable, "id")), false,
				List.of(new RowPurgeFilter("status", RowPurgeFilter.Operator.EQUALS, List.of("CLOSED"))));
		assertFalse(plan.hasErrors(), plan.issues().toString());
		assertEquals(YugabyteRowPurgeSupport.KEY_STRATEGY.id(), plan.target().batchStrategy());
		assertEquals(List.of("id"), plan.target().rowIdentityColumns());
		RowPurgeStatement statement = support.deleteStatement(plan);
		assertEquals("DELETE FROM \"app\".\"jobs\" AS d WHERE d.\"id\" IN (SELECT c.\"id\" FROM \"app\".\"jobs\" AS c "
				+ "WHERE c.\"created_at\" < ? AND c.\"status\" = ? LIMIT ? FOR UPDATE OF c) AND d.\"created_at\" < ? "
				+ "AND d.\"status\" = ?",
				statement.sql());
		assertEquals(List.of(RowPurgeStatement.Marker.CUTOFF, "CLOSED", RowPurgeStatement.Marker.LIMIT,
				RowPurgeStatement.Marker.CUTOFF, "CLOSED"), statement.parameters());
	}

	@Test
	void compositeKeysAreComparedAsARowAndSkipLockedIsSupported() {
		RowPurgePlan plan = plan(inspected(table(Deferrability.NotDeferrable, "tenant", "id")), true, List.of());
		assertFalse(plan.hasErrors(), plan.issues().toString());
		assertEquals("DELETE FROM \"app\".\"jobs\" AS d WHERE (d.\"tenant\", d.\"id\") IN (SELECT c.\"tenant\", "
				+ "c.\"id\" FROM \"app\".\"jobs\" AS c WHERE c.\"created_at\" < ? LIMIT ? FOR UPDATE OF c SKIP LOCKED) "
				+ "AND d.\"created_at\" < ?",
				support.deleteStatement(plan).sql());
	}

	@Test
	void aTableWithoutAKeyOrWithADeferrableKeyIsRejected() {
		for (Table table : List.of(inspected(table(Deferrability.NotDeferrable)),
				inspected(table(Deferrability.InitiallyImmediate, "id")))) {
			RowPurgePlan plan = plan(table, false, List.of());
			assertTrue(plan.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.NO_UNIQUE_KEY),
					plan.issues().toString());
		}
	}

	@Test
	void tablesWithInheritanceChildrenAreUnsupported() {
		List<RowPurgePlanIssue> issues = new ArrayList<>();
		assertEquals(RowPurgeTableMetadata.Kind.REGULAR, support.kind("r", false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.PARTITIONED, support.kind("p", true, issues));
		assertTrue(issues.isEmpty());
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, support.kind("r", true, issues));
		assertEquals(RowPurgePlanIssue.Code.UNSUPPORTED, issues.getFirst().code());
		assertEquals(YugabyteRowPurgeSupport.KEY_STRATEGY,
				support.strategy(RowPurgeTableMetadata.Kind.PARTITIONED, true));
		assertNull(support.strategy(RowPurgeTableMetadata.Kind.UNSUPPORTED, true));
	}

	@Test
	void onlyRangeLsmIndexesCount() {
		String condition = support.rangeIndexCondition();
		assertTrue(condition.startsWith("a.amname = 'lsm'"), condition);
		assertTrue(condition.contains("& 4"), condition);
	}

	@Test
	void classifiesLockWaits() {
		assertEquals(FailureKind.LOCK_TIMEOUT,
				support.classify(new SQLException("Timed out waiting for row lock", "XX000")));
		assertEquals(FailureKind.OTHER, support.classify(new SQLException("internal", "XX000")));
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException("lock", "55P03")));
		assertEquals(FailureKind.DEADLOCK, support.classify(new SQLException("conflict", "40001")));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLException("cancel", "57014")));
	}
}
