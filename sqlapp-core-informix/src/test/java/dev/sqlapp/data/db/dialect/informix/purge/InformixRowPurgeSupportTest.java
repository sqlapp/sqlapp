/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.purge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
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
import dev.sqlapp.data.db.dialect.informix.DialectHolder;
import dev.sqlapp.data.db.dialect.informix.Informix;
import dev.sqlapp.data.db.dialect.informix.partition.InformixPartitionApplySupport;
import dev.sqlapp.data.db.maintenance.purge.ForeignKeyPolicy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeAction;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeBatchStrategy;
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
import dev.sqlapp.data.schemas.UniqueConstraint;

/**
 * SQL, table kinds and failure classification of row purge on Informix,
 * without a database. The behavior on a server is checked by
 * {@code InformixRowPurgeTest} in {@code sqlapp-core-dialect-test}.
 */
class InformixRowPurgeSupportTest {

	private static final Informix DIALECT = (Informix) DialectHolder.defaultDialect;

	private final InformixRowPurgeSupport support = new InformixRowPurgeSupport(DIALECT);

	private static Table table(String... keys) {
		Table table = new Table("jobs");
		table.setSchemaName("app");
		table.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("region").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("created_at").setDataType(DataType.TIMESTAMP).setNotNull(true));
		if (keys.length > 0) {
			UniqueConstraint pk = new UniqueConstraint("jobs_pk", true,
					java.util.Arrays.stream(keys).map(k -> table.getColumns().get(k)).toArray(Column[]::new));
			// as inspect leaves an Informix key
			pk.setEnforced(Boolean.TRUE).setValidated(Boolean.TRUE);
			pk.setDeferrability(dev.sqlapp.data.schemas.Deferrability.NotDeferrable);
			table.getConstraints().add(pk);
		}
		return table;
	}

	private static RowPurgePlan plan(Table table, RowPurgeBatchStrategy strategy, boolean skipLocked) {
		RowPurgePolicy policy = new RowPurgePolicy("jobs", null, "app", "jobs", "created_at", ZoneId.of("UTC"),
				new RowPurgeRetention(RowPurgeRetention.Unit.DAY, 90), null, List.of(), RowPurgeAction.DELETE,
				new RowPurgePolicy.Execution(1000, 100000, Duration.ofMinutes(10), Duration.ZERO, false,
						ForeignKeyPolicy.DENY, skipLocked, 0));
		RowPurgeTableMetadata.Kind kind = strategy == InformixRowPurgeSupport.KEY_STRATEGY
				? RowPurgeTableMetadata.Kind.PARTITIONED
				: RowPurgeTableMetadata.Kind.REGULAR;
		RowPurgeTableMetadata metadata = new RowPurgeTableMetadata(table, kind, strategy, Set.of(), List.of(),
				List.of(), List.of());
		return new RowPurgePlanner().plan(policy, List.of(metadata), Instant.parse("2026-12-25T00:00:00Z"));
	}

	@Test
	void dialectCreatesRowPurgeWithTheRunLockOfPartitionMaintenance() {
		assertInstanceOf(InformixRowPurgeSupport.class, DIALECT.createRowPurgeSupport());
		assertInstanceOf(InformixPartitionApplySupport.class, DIALECT.createMaintenanceSessionSupport());
		assertTrue(support.isInJvmRunLock());
	}

	@Test
	void aTableThatIsNotFragmentedIsDeletedByRowidWithoutAKey() {
		RowPurgePlan plan = plan(table(), InformixRowPurgeSupport.ROWID_STRATEGY, false);
		assertFalse(plan.hasErrors(), plan.issues().toString());
		RowPurgeStatement statement = support.deleteStatement(plan);
		assertEquals("DELETE FROM app.jobs WHERE rowid IN (SELECT x.r FROM (SELECT FIRST ? c.rowid AS r FROM app.jobs"
				+ " AS c WHERE c.created_at < ?) AS x) AND created_at < ?", unquoted(statement.sql()));
		assertEquals(List.of(RowPurgeStatement.Marker.LIMIT, RowPurgeStatement.Marker.CUTOFF,
				RowPurgeStatement.Marker.CUTOFF), statement.parameters());
	}

	@Test
	void aFragmentedTableIsDeletedByItsKey() {
		RowPurgePlan plan = plan(table("id"), InformixRowPurgeSupport.KEY_STRATEGY, false);
		assertFalse(plan.hasErrors(), plan.issues().toString());
		assertEquals("DELETE FROM app.jobs WHERE id IN (SELECT x.id FROM (SELECT FIRST ? c.id FROM app.jobs AS c"
				+ " WHERE c.created_at < ?) AS x) AND created_at < ?", unquoted(support.deleteStatement(plan).sql()));
		plan = plan(table("region", "id"), InformixRowPurgeSupport.KEY_STRATEGY, false);
		assertFalse(plan.hasErrors(), plan.issues().toString());
		assertEquals("DELETE FROM app.jobs WHERE EXISTS (SELECT 1 FROM (SELECT FIRST ? c.region, c.id FROM app.jobs"
				+ " AS c WHERE c.created_at < ?) AS x WHERE x.region = jobs.region AND x.id = jobs.id)"
				+ " AND created_at < ?", unquoted(support.deleteStatement(plan).sql()));
	}

	@Test
	void theBoundedCountPutsItsLimitFirst() {
		RowPurgeStatement count = support.countStatement(plan(table(), InformixRowPurgeSupport.ROWID_STRATEGY, false),
				dev.sqlapp.data.db.maintenance.purge.CountMode.BOUNDED);
		assertEquals("SELECT COUNT(*) FROM (SELECT FIRST ? 1 AS o FROM app.jobs WHERE created_at < ?) AS s",
				unquoted(count.sql()));
		assertEquals(RowPurgeStatement.Marker.LIMIT, count.parameters().get(0));
	}

	@Test
	void skipLockedIsUnsupported() {
		RowPurgePlan plan = plan(table(), InformixRowPurgeSupport.ROWID_STRATEGY, true);
		assertTrue(plan.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.UNSUPPORTED_OPTION),
				plan.issues().toString());
	}

	@Test
	void rawTablesAndOtherObjectsAreUnsupported() {
		List<RowPurgePlanIssue> issues = new ArrayList<>();
		assertEquals(RowPurgeTableMetadata.Kind.REGULAR, InformixRowPurgeSupport.kind("T", 0, false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.PARTITIONED, InformixRowPurgeSupport.kind("T", 0, true, issues));
		assertTrue(issues.isEmpty(), issues.toString());
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED,
				InformixRowPurgeSupport.kind("T", InformixRowPurgeSupport.RAW_TABLE_FLAG, false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, InformixRowPurgeSupport.kind("V", 0, false, issues));
		assertEquals(2, issues.size());
	}

	@Test
	void classifiesInformixErrors() {
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException("position", "IX000", -243)));
		assertEquals(FailureKind.DEADLOCK, support.classify(new SQLException("deadlock", "IX000", -143)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLException("timeout", "IX000", -80505)));
		assertEquals(FailureKind.CONSTRAINT, support.classify(new SQLException("referenced", "23000", -692)));
		assertEquals(FailureKind.CONNECTION, support.classify(new SQLException("network", "IX000", -908)));
	}

	/** The dialect quotes only when it must; the expected SQL is written without quotes. */
	private static String unquoted(String sql) {
		return sql.replace("\"", "");
	}
}
