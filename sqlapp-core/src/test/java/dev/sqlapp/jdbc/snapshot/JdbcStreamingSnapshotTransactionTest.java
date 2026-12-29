/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.snapshot;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.migration.MigrationSnapshotDefinition;

class JdbcStreamingSnapshotTransactionTest {
	@Test
	void beginsTransactionBeforeTheTargetReadAndCommitsOnce() throws Exception {
		try (var f = new Fixture()) {
			var result = f.execute(MigrationSnapshotExecutionGuard.NO_OP);
			assertEquals(new MigrationSnapshotExecutionResult(1, 1, 0), result);
			assertEquals(1, f.commits.get());
			assertTrue(f.target.getAutoCommit());
			assertEquals(2, f.count());
		}
	}

	@Test
	void guardFailureRollsBackAndRestoresAutoCommit() throws Exception {
		try (var f = new Fixture()) {
			var failure = new SQLException("guard stopped commit");
			assertSame(failure, assertThrows(SQLException.class, () -> f.execute(() -> { throw failure; })));
			assertEquals(0, f.commits.get());
			assertTrue(f.target.getAutoCommit());
			assertEquals(1, f.count());
		}
	}

	@Test
	void callerTransactionIsNotCommittedOrReconfigured() throws Exception {
		try (var f = new Fixture()) {
			f.target.setAutoCommit(false);
			f.execute(MigrationSnapshotExecutionGuard.NO_OP);
			assertEquals(0, f.commits.get());
			assertFalse(f.target.getAutoCommit());
			assertEquals(2, f.count());
			f.target.rollback();
			assertEquals(1, f.count());
		}
	}

	private static final class Fixture implements AutoCloseable {
		final Connection source = DriverManager.getConnection("jdbc:hsqldb:mem:snap_src_" + java.util.UUID.randomUUID(), "SA", "");
		final Connection target = DriverManager.getConnection("jdbc:hsqldb:mem:snap_dst_" + java.util.UUID.randomUUID(), "SA", "");
		final AtomicInteger commits = new AtomicInteger();
		final Connection guarded;
		final Table sourceTable = new Table("INPUT").setSchemaName("PUBLIC");
		final Table targetTable = new Table("HISTORY").setSchemaName("PUBLIC");

		Fixture() throws Exception {
			try (var s = source.createStatement()) {
				s.execute("CREATE TABLE INPUT (ID INTEGER, NAME VARCHAR(20))");
				s.execute("INSERT INTO INPUT VALUES (1, 'new')");
			}
			try (var s = target.createStatement()) {
				s.execute("CREATE TABLE HISTORY (ID INTEGER, NAME VARCHAR(20), VALID_FROM TIMESTAMP, VALID_TO TIMESTAMP)");
				s.execute("INSERT INTO HISTORY VALUES (1, 'old', TIMESTAMP '2026-01-01 00:00:00', NULL)");
			}
			for (var table : List.of(sourceTable, targetTable)) {
				table.getColumns().add(new Column("ID").setDataType(DataType.INT));
				table.getColumns().add(new Column("NAME").setDataType(DataType.VARCHAR).setLength(20));
			}
			targetTable.getColumns().add(new Column("VALID_FROM").setDataType(DataType.TIMESTAMP));
			targetTable.getColumns().add(new Column("VALID_TO").setDataType(DataType.TIMESTAMP));
			guarded = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Connection.class },
					(proxy, method, args) -> {
						if (method.getName().equals("commit")) commits.incrementAndGet();
						try {
							Object result = method.invoke(target, args);
							if (method.getName().equals("createStatement")) return guarded((Statement) result);
							return result;
						} catch (InvocationTargetException e) { throw e.getCause(); }
					});
		}

		Statement guarded(Statement statement) {
			return (Statement) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Statement.class },
					(proxy, method, args) -> {
						// Simulate drivers that invalidate a read when a later begin changes mode.
						if (method.getName().equals("executeQuery") && target.getAutoCommit())
							throw new SQLException("Target read must open inside its transaction");
						try { return method.invoke(statement, args); }
						catch (InvocationTargetException e) { throw e.getCause(); }
					});
		}

		MigrationSnapshotExecutionResult execute(MigrationSnapshotExecutionGuard guard) throws SQLException {
			var definition = new MigrationSnapshotDefinition("transaction", "HISTORY", List.of("ID"),
					List.of("NAME"), "VALID_FROM", "VALID_TO", null, true);
			return JdbcStreamingMigrationSnapshotExecutor.execute(source, guarded, sourceTable, targetTable,
					definition, Instant.parse("2026-02-01T00:00:00Z"), 10000, 10000, guard);
		}

		int count() throws SQLException {
			try (var s = target.createStatement(); var r = s.executeQuery("SELECT COUNT(*) FROM HISTORY")) {
				r.next(); return r.getInt(1);
			}
		}

		@Override public void close() throws SQLException {
			try { target.close(); } finally { source.close(); }
		}
	}
}
