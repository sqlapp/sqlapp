package dev.sqlapp.data.db.dialect.saphana.purge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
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
import dev.sqlapp.data.schemas.Deferrability;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;

/**
 * SQL, table kinds and failure classification of row purge on SAP HANA, without
 * a database.
 */
class SapHanaRowPurgeSupportTest {

	private static final Dialect DIALECT = DialectResolver.getInstance().getDialect("HDB", 2, 0, null);

	private final SapHanaRowPurgeSupport support = new SapHanaRowPurgeSupport(DIALECT);

	private static Table table(String... keys) {
		Table table = new Table("JOBS");
		table.setSchemaName("APP");
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("TENANT").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("CREATED_AT").setDataType(DataType.TIMESTAMP));
		table.getColumns().add(new Column("STATUS").setDataType(DataType.VARCHAR));
		if (keys.length > 0) {
			UniqueConstraint pk = new UniqueConstraint("PK_JOBS", true,
					java.util.Arrays.stream(keys).map(k -> table.getColumns().get(k)).toArray(Column[]::new));
			// as inspect marks the keys of SAP HANA
			pk.setEnforced(Boolean.TRUE).setValidated(Boolean.TRUE);
			pk.setDeferrability(Deferrability.NotDeferrable);
			table.getConstraints().add(pk);
		}
		return table;
	}

	private static RowPurgePlan plan(Table table, boolean skipLocked, List<RowPurgeFilter> filters) {
		RowPurgePolicy policy = new RowPurgePolicy("jobs", null, "APP", "JOBS", "CREATED_AT", ZoneId.of("UTC"),
				new RowPurgeRetention(RowPurgeRetention.Unit.DAY, 90), null, filters, RowPurgeAction.DELETE,
				new RowPurgePolicy.Execution(1000, 100000, Duration.ofMinutes(10), Duration.ZERO, false,
						ForeignKeyPolicy.DENY, skipLocked, 0));
		RowPurgeTableMetadata metadata = new RowPurgeTableMetadata(table, RowPurgeTableMetadata.Kind.REGULAR,
				SapHanaRowPurgeSupport.STRATEGY, Set.of(), List.of(), List.of(), List.of());
		return new RowPurgePlanner().plan(policy, List.of(metadata), Instant.parse("2026-12-25T00:00:00Z"));
	}

	@Test
	void dialectCreatesRowPurge() {
		assertInstanceOf(SapHanaRowPurgeSupport.class, DIALECT.createRowPurgeSupport());
	}

	@Test
	void deletesTheLimitedKeysAndChecksThePredicateAgainOnTheDeletedRows() {
		RowPurgePlan plan = plan(table("ID"), false,
				List.of(new RowPurgeFilter("STATUS", RowPurgeFilter.Operator.EQUALS, List.of("CLOSED"))));
		assertFalse(plan.hasErrors(), plan.issues().toString());
		RowPurgeStatement statement = support.deleteStatement(plan);
		assertEquals(
				"DELETE FROM \"APP\".\"JOBS\" WHERE \"ID\" IN (SELECT \"ID\" FROM \"APP\".\"JOBS\" WHERE "
						+ "\"CREATED_AT\" < ? AND \"STATUS\" = ? LIMIT ?) AND \"CREATED_AT\" < ? AND \"STATUS\" = ?",
				statement.sql());
		assertEquals(List.of(RowPurgeStatement.Marker.CUTOFF, "CLOSED", RowPurgeStatement.Marker.LIMIT,
				RowPurgeStatement.Marker.CUTOFF, "CLOSED"), statement.parameters());
		assertEquals("SELECT COUNT(*) FROM (SELECT 1 FROM \"APP\".\"JOBS\" WHERE \"CREATED_AT\" < ? AND \"STATUS\" = ? "
				+ "LIMIT ?) s", support.countStatement(plan, CountMode.BOUNDED).sql());
	}

	@Test
	void compositeKeysAreComparedAsARow() {
		RowPurgePlan plan = plan(table("TENANT", "ID"), false, List.of());
		assertFalse(plan.hasErrors(), plan.issues().toString());
		assertEquals(
				"DELETE FROM \"APP\".\"JOBS\" WHERE (\"TENANT\", \"ID\") IN (SELECT \"TENANT\", \"ID\" FROM "
						+ "\"APP\".\"JOBS\" WHERE \"CREATED_AT\" < ? LIMIT ?) AND \"CREATED_AT\" < ?",
				support.deleteStatement(plan).sql());
	}

	@Test
	void aTableWithoutAUniqueKeyIsRejected() {
		RowPurgePlan plan = plan(table(), false, List.of());
		assertTrue(plan.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.NO_UNIQUE_KEY),
				plan.issues().toString());
	}

	@Test
	void skipLockedIsUnsupportedAndTheRunLockIsAlwaysInTheJvm() {
		RowPurgePlan plan = plan(table("ID"), true, List.of());
		assertTrue(plan.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.UNSUPPORTED_OPTION));
		List<RowPurgePlanIssue> issues = support.executionIssues(Map.of(), plan);
		assertEquals(RowPurgePlanIssue.Code.IN_JVM_RUN_LOCK, issues.getFirst().code());
		assertFalse(issues.getFirst().isError());
	}

	@Test
	void onlyPlainRowAndColumnTablesArePurged() {
		List<RowPurgePlanIssue> issues = new ArrayList<>();
		assertEquals(RowPurgeTableMetadata.Kind.REGULAR,
				support.kind("COLUMN", "FALSE", null, "FALSE", "FALSE", false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.PARTITIONED,
				support.kind("COLUMN", "FALSE", null, "FALSE", "FALSE", true, issues));
		assertEquals(RowPurgeTableMetadata.Kind.REGULAR,
				support.kind("ROW", "FALSE", null, "FALSE", "FALSE", false, issues));
		assertTrue(issues.isEmpty());
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED,
				support.kind("VIRTUAL", "FALSE", null, "FALSE", "FALSE", false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED,
				support.kind("COLUMN", "TRUE", null, "FALSE", "FALSE", false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED,
				support.kind("COLUMN", "FALSE", "SYSTEM", "FALSE", "FALSE", false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED,
				support.kind("COLUMN", "FALSE", null, "TRUE", "FALSE", false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED,
				support.kind("COLUMN", "FALSE", null, "FALSE", "TRUE", false, issues));
		assertEquals(5, issues.size());
	}

	@Test
	void recommendsLargerBatchSizeAndWarnsForColumnTables() {
		List<RowPurgePlanIssue> rowIssues = new ArrayList<>();
		assertEquals(SapHanaRowPurgeSupport.ROW_TABLE_BATCH_SIZE, support.recommendedBatchSize("ROW", rowIssues));
		assertTrue(rowIssues.isEmpty());

		List<RowPurgePlanIssue> columnIssues = new ArrayList<>();
		assertEquals(SapHanaRowPurgeSupport.COLUMN_TABLE_BATCH_SIZE,
				support.recommendedBatchSize("COLUMN", columnIssues));
		assertEquals(1, columnIssues.size());
		assertEquals(RowPurgePlanIssue.Code.COLUMN_STORE_TABLE, columnIssues.getFirst().code());
		assertFalse(columnIssues.getFirst().isError());
	}

	@Test
	void classifiesDeadlocksLockWaitsTimeoutsAndConstraints() {
		assertEquals(FailureKind.DEADLOCK, support.classify(new SQLException("deadlock", "HY000", 133)));
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException("lock wait", "HY000", 131)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLException("cancelled", "HY000", 139)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLTimeoutException("timeout")));
		assertEquals(FailureKind.CONSTRAINT, support.classify(new SQLException("fk", "23000", 461)));
		// a delete restricted by a foreign key, as SAP HANA 2.0 reports it with SQLSTATE HY000
		assertEquals(FailureKind.CONSTRAINT, support.classify(new SQLException("fk", "HY000", 462)));
		assertEquals(FailureKind.CONNECTION, support.classify(new SQLException("lost", "HY000", -10807)));
		assertEquals(FailureKind.OTHER, support.classify(new SQLException("denied", "HY000", 258)));
	}
}
