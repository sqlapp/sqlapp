/* Copyright (C) 2026-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.db2.i.Db2IExternalTest.Fixture;
import dev.sqlapp.data.db.maintenance.MaintenanceRun;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.purge.*;
import dev.sqlapp.data.schemas.Table;

/** Plan/apply tests on owned, journaled SQL tables; no production objects are used. */
class Db2IRowPurgeExternalTest {

	@Test
	void approvedBatchesRespectCapsFiltersAndTheHalfOpenBoundary() throws Exception {
		try (var fixture = new Fixture()) {
			String name = fixture.name("P");
			prepare(fixture, name);
			var policy = policy(fixture, name, 5);
			var empty = plan(fixture, policy, CountMode.NONE);
			assertFalse(empty.hasErrors(), empty.issues().toString());
			var cutoff = (LocalDateTime) empty.cutoff().value();
			seed(fixture, name, cutoff);
			var bounded = plan(fixture, policy, CountMode.BOUNDED);
			assertFalse(bounded.hasErrors(), bounded.issues().toString());
			assertEquals(5L, bounded.estimate().estimatedRows());
			assertTrue(bounded.estimate().moreRowsExist());
			assertEquals(7L, plan(fixture, policy, CountMode.EXACT).estimate().estimatedRows());
			var approved = approval(fixture, bounded);
			var dryRun = apply(fixture, policy, false, approved);
			assertEquals(RowPurgeTableResult.Status.NOT_ALLOWED, dryRun.status());
			assertEquals(0, dryRun.deletedRows());
			assertEquals(11, count(fixture, name, ""));
			// The actual batch DELETE must also roll back before the applier is exercised.
			fixture.connection.setAutoCommit(false);
			try {
				var sql = fixture.dialect.createRowPurgeSupport().deleteStatement(bounded.plan());
				try (var statement = fixture.connection.prepareStatement(sql.sql())) {
					statement.setQueryTimeout(30);
					RowPurgeMaintenance.bind(statement, sql, bounded.cutoff(), 2);
					assertEquals(2, statement.executeUpdate());
				}
				fixture.connection.rollback();
			} finally {
				fixture.connection.rollback();
				fixture.connection.setAutoCommit(true);
			}
			assertEquals(11, count(fixture, name, ""));
			var first = apply(fixture, policy, true, approved);
			assertEquals(RowPurgeTableResult.Status.APPLIED, first.status(), first.message());
			assertEquals(5, first.deletedRows());
			assertEquals(3, first.completedBatches());
			assertEquals(RowPurgeTableResult.StopReason.MAX_ROWS_REACHED, first.stopReason());
			assertTrue(first.deferredByLimit());
			assertEquals(approved.policies().get(policy.id()).cutoff(), first.effectiveCutoff());
			assertEquals(6, count(fixture, name, ""));
			var second = apply(fixture, policy, true, approved);
			assertEquals(RowPurgeTableResult.Status.APPLIED, second.status(), second.message());
			assertEquals(2, second.deletedRows());
			assertEquals(4, count(fixture, name, ""));
			assertEquals(4, count(fixture, name, " WHERE ID IN (8,9,10,11)"));
			var finalPlan = plan(fixture, policy, CountMode.EXACT);
			assertEquals(RowPurgePolicyResult.Status.NO_CHANGE, finalPlan.status(), finalPlan.issues().toString());
			assertEquals(0L, finalPlan.estimate().estimatedRows());
		}
	}

	@Test
	void incomingForeignKeysAreInspectedInBulkAndRefusedByDefault() throws Exception {
		try (var fixture = new Fixture()) {
			String parent = fixture.name("P"), child = fixture.name("C");
			prepare(fixture, parent);
			fixture.create("TABLE", child, "CREATE TABLE " + fixture.qualified(child)
					+ " (ID INTEGER NOT NULL PRIMARY KEY, PARENT_ID INTEGER REFERENCES " + fixture.qualified(parent) + "(ID))");
			fixture.journal(child);
			fixture.sql("INSERT INTO " + fixture.qualified(parent) + " VALUES(1,TIMESTAMP('2020-01-01 00:00:00'),'CLOSED')");
			fixture.sql("INSERT INTO " + fixture.qualified(child) + " VALUES(1,1)");
			var tables = List.of(fixture.readTable(parent), fixture.readTable(child));
			var queries = new AtomicInteger();
			Connection counting = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {Connection.class},
					(proxy, method, args) -> {
						if (method.getName().equals("prepareStatement")) queries.incrementAndGet();
						try { return method.invoke(fixture.connection, args); }
						catch (InvocationTargetException e) { throw e.getCause(); }
					});
			var inspections = fixture.dialect.createRowPurgeSupport().inspect(counting, tables);
			assertEquals(4, queries.get(), "Four bulk queries for both tables");
			assertEquals(2, inspections.size());
			var policy = policy(fixture, parent, 5);
			var refused = plan(fixture, policy, CountMode.NONE);
			assertTrue(refused.hasErrors());
			assertTrue(refused.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.REFERENCED_BY_FOREIGN_KEY),
					refused.issues().toString());
			var result = apply(fixture, policy, true, null);
			assertEquals(RowPurgeTableResult.Status.NOT_APPLIED, result.status(), result.message());
			assertEquals(0, result.deletedRows());
			assertEquals(1, count(fixture, parent, ""));
			assertEquals(1, count(fixture, child, ""));
		}
	}

	@Test
	void changedPolicyAndMissingIndexDoNotDeleteApprovedRows() throws Exception {
		try (var fixture = new Fixture()) {
			String name = fixture.name("P");
			prepare(fixture, name);
			var policy = policy(fixture, name, 5);
			seed(fixture, name, (LocalDateTime) plan(fixture, policy, CountMode.NONE).cutoff().value());
			var approved = approval(fixture, plan(fixture, policy, CountMode.EXACT));
			var changed = apply(fixture, policy(fixture, name, 6), true, approved);
			assertEquals(RowPurgeTableResult.Status.NOT_APPLIED, changed.status(), changed.message());
			assertEquals(0, changed.deletedRows());
			assertEquals(11, count(fixture, name, ""));
			fixture.sql("DROP INDEX " + fixture.qualified(fixture.name("IX")));
			var missing = apply(fixture, policy, true, approved);
			assertEquals(RowPurgeTableResult.Status.NOT_APPLIED, missing.status(), missing.message());
			assertTrue(missing.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.MISSING_INDEX), missing.issues().toString());
			assertEquals(0, missing.deletedRows());
			assertEquals(11, count(fixture, name, ""));
		}
	}

	private static void prepare(Fixture fixture, String name) throws SQLException {
		fixture.prepareJournal();
		fixture.create("TABLE", name, "CREATE TABLE " + fixture.qualified(name)
				+ " (ID INTEGER NOT NULL PRIMARY KEY, CREATED_AT TIMESTAMP(6), STATUS VARCHAR(10) NOT NULL)");
		fixture.sql("CREATE INDEX " + fixture.qualified(fixture.name("IX")) + " ON " + fixture.qualified(name) + "(CREATED_AT)");
		fixture.journal(name);
		fixture.connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
	}

	private static RowPurgePolicy policy(Fixture fixture, String name, long limit) {
		return new RowPurgePolicy("purge-" + name, null, fixture.schema, name, "CREATED_AT", ZoneOffset.UTC,
				new RowPurgeRetention(RowPurgeRetention.Unit.DAY, 1), null,
				List.of(new RowPurgeFilter("STATUS", RowPurgeFilter.Operator.EQUALS, List.of("CLOSED"))), RowPurgeAction.DELETE,
				new RowPurgePolicy.Execution(2, limit, Duration.ofMinutes(2), Duration.ZERO, true, ForeignKeyPolicy.DENY, false, 0));
	}

	private static List<Table> load(Fixture fixture, Connection connection, RowPurgePolicy policy) {
		var reader = fixture.dialect.getCatalogReader().getSchemaReader().getTableReader();
		reader.setSchemaName(policy.schemaName());
		reader.setObjectName(policy.tableName());
		return reader.getAllFull(connection);
	}

	private static RowPurgePolicyResult plan(Fixture fixture, RowPurgePolicy policy, CountMode count) throws SQLException {
		return RowPurgeMaintenance.plan(fixture.connection, fixture.dialect, load(fixture, fixture.connection, policy),
				List.of(policy), Instant.now(), count).getFirst();
	}

	private static RowPurgeApprovedPlan approval(Fixture fixture, RowPurgePolicyResult plan) {
		assertFalse(plan.hasErrors(), plan.issues().toString());
		var entry = new RowPurgeApprovedPlan.Entry(plan.planId(), plan.table().id(), plan.table().uid(),
				plan.policyFingerprint(), plan.stateFingerprint(), plan.policy().action(), plan.cutoff());
		return new RowPurgeApprovedPlan(fixture.dialect.createMaintenanceSessionSupport().identify(fixture.connection),
				Map.of(plan.policy().id(), entry));
	}

	private static RowPurgeTableResult apply(Fixture fixture, RowPurgePolicy policy, boolean allowDelete,
			RowPurgeApprovedPlan approved) throws SQLException {
		var recorder = new Recording();
		var result = new RowPurgeApplier().apply(fixture.connection, fixture.dialect, List.of(policy),
				new RowPurgeApplyOptions(null, null, Duration.ofSeconds(30), null, allowDelete, approved),
				(connection, policies) -> load(fixture, connection, policies.getFirst()), recorder);
		assertEquals(1, recorder.starts);
		assertEquals(1, recorder.finishes);
		assertEquals(result.results(), recorder.tables);
		assertFalse(result.recordFailed());
		assertEquals(RowPurgeApplyResult.ConnectionState.OPEN, result.connectionState());
		assertTrue(fixture.connection.getAutoCommit(), "Apply must restore auto-commit");
		return result.results().getFirst();
	}

	private static void seed(Fixture fixture, String name, LocalDateTime cutoff) throws SQLException {
		try (var statement = fixture.connection.prepareStatement("INSERT INTO " + fixture.qualified(name) + " VALUES (?,?,?)")) {
			for (int id = 1; id <= 11; id++) {
				statement.setInt(1, id);
				statement.setTimestamp(2, id == 9 ? null : Timestamp.valueOf(id <= 8 ? cutoff.minusDays(1)
						: id == 10 ? cutoff : cutoff.plusDays(1)));
				statement.setString(3, id == 8 ? "OPEN" : "CLOSED");
				statement.addBatch();
			}
			statement.executeBatch();
		}
	}

	private static long count(Fixture fixture, String name, String suffix) throws SQLException {
		try (var statement = fixture.connection.createStatement();
				var rows = statement.executeQuery("SELECT COUNT(*) FROM " + fixture.qualified(name) + suffix)) {
			assertTrue(rows.next());
			return rows.getLong(1);
		}
	}

	private static class Recording implements RowPurgeRunRecorder {
		int starts, finishes;
		final List<RowPurgeTableResult> tables = new ArrayList<>();
		@Override public void start(MaintenanceRun run) { starts++; }
		@Override public void tableStarted(MaintenanceRun run, RowPurgePolicyResult plan, TableIdentity table,
				RowPurgeCutoff effectiveCutoff, RowPurgeCutoff approvedCutoff) { }
		@Override public void tableFinished(MaintenanceRun run, RowPurgeTableResult result) { tables.add(result); }
		@Override public void finish(RowPurgeApplyResult result) { finishes++; }
	}
}
