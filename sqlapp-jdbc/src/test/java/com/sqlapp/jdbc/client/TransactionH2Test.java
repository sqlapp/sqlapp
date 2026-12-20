/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sqlapp.jdbc.client.TreeFixture.DetailNote;
import com.sqlapp.jdbc.client.TreeFixture.Order;
import com.sqlapp.jdbc.client.TreeFixture.OrderDetail;
import com.sqlapp.jdbc.client.WriteEntities.Employee;

/** SQL updates and transactions over several operations, on H2. */
class TransactionH2Test {

	private static final String RENAME = """
			UPDATE "employee" SET "name" = /*name*/'x'
			WHERE 1 = 1
			/*if code != null*/
			  AND "code" = /*code*/'A'
			/*end*/
			""";

	private TestDatabase database;
	private SqlappJdbcClient jdbc;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
		final var dialect = SqlappJdbcClient.builder(database).build().dialect();
		WriteFixture.create(database, dialect, WriteFixture.catalog());
		WriteFixture.create(database, dialect, TreeFixture.catalog());
		jdbc = client(SqlappJdbcClient.builder(database));
		jdbc.batchInsert(List.of(employee("A"), employee("B")));
		database.events.clear();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.failing.clear();
		database.shutdown();
	}

	private static SqlappJdbcClient client(final SqlappJdbcClient.Builder builder) {
		return builder.schema(WriteFixture.catalog()).schema(TreeFixture.catalog())
				.register(Employee.class, Order.class, OrderDetail.class, DetailNote.class).build();
	}

	private static Employee employee(final String code) {
		return new Employee(null, code, "name " + code, null, null);
	}

	private static SqlStatement rename(final SqlappJdbcClient client, final String code, final String name) {
		return client.sql(RENAME).param("code", code).param("name", name);
	}

	private List<String> names(final SqlappJdbcClient client) {
		return client.sql("SELECT \"name\" FROM \"employee\" ORDER BY \"code\"").query(String.class).list();
	}

	private long count(final SqlappJdbcClient client, final String table) {
		return client.sql("SELECT COUNT(*) FROM \"" + table + "\"").query(Long.class).single();
	}

	// ---- update() --------------------------------------------------------------

	@Test
	void updateCommitsAndReturnsTheAffectedRows() {
		assertEquals(1, rename(jdbc, "A", "one").update());
		assertEquals(List.of("setAutoCommit(false)", "commit", "setAutoCommit(true)", "close"), database.events);
		assertEquals(2, rename(jdbc, null, "all").update());
		assertEquals(List.of("all", "all"), names(jdbc));
		assertEquals(0, rename(jdbc, "absent", "x").update(), "zero rows is a normal result");
	}

	@Test
	void updateRunsInsertDeleteAndDdl() {
		assertEquals(0, jdbc.sql("CREATE TABLE T (ID INT)").update());
		assertEquals(2, jdbc.sql("INSERT INTO T SELECT X FROM SYSTEM_RANGE(1, 2)").update());
		assertEquals(1, jdbc.sql("DELETE FROM T WHERE ID = /*id*/0").param("id", 1).update());
		assertEquals(1, jdbc.sql("SELECT ID FROM T").query(Integer.class).count());
	}

	@Test
	void failedUpdateRollsBackAndNamesItsSource() {
		final WriteException e = assertThrows(WriteException.class,
				() -> jdbc.sql("UPDATE \"employee\" SET \"code\" = 'same'").update());
		assertEquals(WriteException.Reason.EXECUTION_FAILED, e.getReason());
		assertInstanceOf(SQLException.class, e.getCause());
		assertEquals("text", e.getSourceIdentity());
		assertTrue(e.getMessage().contains("SQLState=23505"), e.getMessage());
		assertNull(e.getResult());
		assertEquals(TransactionOutcome.ROLLED_BACK, e.getTransactionOutcome());
		assertEquals(List.of("setAutoCommit(false)", "rollback", "setAutoCommit(true)", "close"), database.events);
	}

	@Test
	void updateRejectsMissingParametersAndReadOptions() {
		assertThrows(SqlTemplateException.class, () -> jdbc.sql(RENAME).param("name", "x").update());
		assertEquals(database.opened.get(), database.closed.get());
		assertThrows(IllegalStateException.class, () -> rename(jdbc, "A", "x").fetchSize(1).update());
		assertThrows(IllegalStateException.class, () -> rename(jdbc, "A", "x").mapColumn("a", "b").update());
		assertEquals(List.of("name A", "name B"), names(jdbc));
	}

	@Test
	void updateOnABorrowedConnectionStaysPending() throws Exception {
		try (Connection connection = database.getConnection()) {
			final SqlappJdbcClient borrowed = client(SqlappJdbcClient.builder(connection));
			final WriteException e = assertThrows(WriteException.class, () -> rename(borrowed, "A", "x").update());
			assertEquals(WriteException.Reason.TRANSACTION_REQUIRED, e.getReason());
			assertEquals(TransactionOutcome.NOT_REQUIRED, e.getTransactionOutcome());
			connection.setAutoCommit(false);
			database.events.clear();
			assertEquals(1, rename(borrowed, "A", "pending").update());
			assertEquals(1L, borrowed.<Long>inTransaction(tx -> rename(tx, "B", "joined").update()));
			assertEquals(List.of(), database.events, "the caller ends the transaction");
			assertEquals(List.of("pending", "joined"), names(borrowed));
			connection.rollback();
		}
		assertEquals(List.of("name A", "name B"), names(jdbc));
	}

	// ---- inTransaction ---------------------------------------------------------

	@Test
	void operationsShareOneConnectionAndCommitOnce() {
		final int opened = database.opened.get();
		final long id = jdbc.inTransaction(tx -> {
			final Employee inserted = employee("C");
			assertEquals(TransactionOutcome.PENDING, tx.insert(inserted).getTransactionOutcome());
			rename(tx, "C", "changed").update();
			tx.insertTree(new Order("alice", new OrderDetail("pen", 1)));
			assertEquals(List.of("name A", "name B", "changed"), names(tx));
			try (var rows = tx.sql("SELECT \"code\" FROM \"employee\"").query(String.class).stream()) {
				assertEquals(3, rows.count());
			}
			assertEquals(2, names(jdbc).size(), "the outer client uses its own connection");
			return inserted.getId();
		});
		assertTrue(id > 0);
		assertEquals(opened + 2, database.opened.get());
		assertEquals(1, database.events.stream().filter("commit"::equals).count());
		assertFalse(database.events.contains("rollback"), database.events::toString);
		assertEquals(List.of("name A", "name B", "changed"), names(jdbc));
		assertEquals(1, count(jdbc, "order_detail"));
	}

	@Test
	void theCallbackExceptionPropagatesUnchangedAfterRollback() {
		final IllegalStateException failure = new IllegalStateException("business rule");
		assertSame(failure, assertThrows(IllegalStateException.class, () -> jdbc.useTransaction(tx -> {
			rename(tx, null, "x").update();
			throw failure;
		})));
		assertEquals(List.of("setAutoCommit(false)", "rollback", "setAutoCommit(true)", "close"), database.events);
		final AssertionError error = new AssertionError("error");
		assertSame(error, assertThrows(AssertionError.class, () -> jdbc.useTransaction(tx -> {
			rename(tx, null, "x").update();
			throw error;
		})));
		assertEquals(List.of("name A", "name B"), names(jdbc));
	}

	@Test
	void aCaughtWriteFailureStillRollsBack() {
		final AtomicReference<WriteException> caught = new AtomicReference<>();
		final WriteException e = assertThrows(WriteException.class, () -> jdbc.useTransaction(tx -> {
			rename(tx, "A", "x").update();
			caught.set(assertThrows(WriteException.class, () -> tx.insert(employee("B"))));
		}));
		assertSame(caught.get(), e.getCause());
		assertTrue(e.getMessage().contains(caught.get().originalFailureMessage()), e.getMessage());
		assertFalse(e.getMessage().contains("the caller must roll back"), e.getMessage());
		assertThrows(WriteException.class, () -> jdbc.useTransaction(tx -> {
			rename(tx, "A", "x").update();
			assertThrows(TreeWriteException.class, () -> tx.insertTree(new Order("a name that is longer than 20")));
		}));
		assertThrows(WriteException.class, () -> jdbc.useTransaction(tx -> {
			assertThrows(IllegalStateException.class, () -> tx.useTransaction(nested -> {
				rename(nested, "A", "x").update();
				throw new IllegalStateException("nested");
			}));
		}));
		assertEquals(List.of("name A", "name B"), names(jdbc));
	}

	@Test
	void aCaughtReadFailureDoesNotPreventTheCommit() {
		jdbc.useTransaction(tx -> {
			rename(tx, "A", "x").update();
			assertThrows(SqlappJdbcException.class, () -> tx.sql("SELECT absent").query(Long.class).list());
		});
		assertEquals(List.of("x", "name B"), names(jdbc));
	}

	@Test
	void nestedTransactionsJoin() {
		jdbc.useTransaction(tx -> tx.useTransaction(nested -> {
			rename(nested, "A", "x").update();
			assertEquals(List.of("x", "name B"), names(tx));
		}));
		assertEquals(1, database.events.stream().filter("commit"::equals).count());
		assertEquals(List.of("x", "name B"), names(jdbc));
	}

	@Test
	void theIsolationLevelIsSetBeforeAndRestoredAfterTheTransaction() {
		final int level = jdbc.inTransaction(IsolationLevel.SERIALIZABLE, tx -> {
			rename(tx, "A", "x").update();
			tx.useTransaction(IsolationLevel.REPEATABLE_READ, nested -> rename(nested, "B", "y").update());
			return tx.sql("SELECT 1")
					.query((row, number) -> row.getStatement().getConnection().getTransactionIsolation()).single();
		});
		assertEquals(Connection.TRANSACTION_SERIALIZABLE, level);
		assertEquals(List.of("setTransactionIsolation(8)", "setAutoCommit(false)", "commit", "setAutoCommit(true)",
				"setTransactionIsolation(2)", "close"), database.events);
		assertEquals(List.of("x", "y"), names(jdbc));
		database.events.clear();
		assertThrows(IllegalStateException.class, () -> jdbc.useTransaction(IsolationLevel.REPEATABLE_READ, tx -> {
			throw new IllegalStateException("business rule");
		}));
		assertEquals(List.of("setTransactionIsolation(4)", "setAutoCommit(false)", "rollback", "setAutoCommit(true)",
				"setTransactionIsolation(2)", "close"), database.events);
		database.events.clear();
		jdbc.useTransaction(IsolationLevel.READ_COMMITTED, tx -> {
		});
		assertEquals(List.of("setAutoCommit(false)", "commit", "setAutoCommit(true)", "close"), database.events,
				"the connection already has this level");
	}

	@Test
	void aJoinedTransactionMustHaveTheIsolationLevel() throws Exception {
		final WriteException nested = assertThrows(WriteException.class,
				() -> jdbc.useTransaction(tx -> tx.useTransaction(IsolationLevel.SERIALIZABLE, inner -> {
					throw new AssertionError("must not run");
				})));
		assertEquals(WriteException.Reason.TRANSACTION_REQUIRED, nested.getReason());
		assertEquals(TransactionOutcome.NOT_REQUIRED, nested.getTransactionOutcome());
		assertFalse(nested.getMessage().contains("the caller must roll back"));
		assertTrue(nested.getMessage().contains("READ_COMMITTED"), nested.getMessage());
		try (Connection connection = database.getConnection()) {
			final SqlappJdbcClient borrowed = client(SqlappJdbcClient.builder(connection));
			connection.setAutoCommit(false);
			final WriteException rejected = assertThrows(WriteException.class,
					() -> borrowed.useTransaction(IsolationLevel.SERIALIZABLE, tx -> {
						throw new AssertionError("must not run");
					}));
			assertEquals(WriteException.Reason.TRANSACTION_REQUIRED, rejected.getReason());
			assertEquals(TransactionOutcome.NOT_REQUIRED, rejected.getTransactionOutcome());
			assertFalse(rejected.getMessage().contains("the caller must roll back"));
			connection.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
			database.events.clear();
			borrowed.useTransaction(IsolationLevel.SERIALIZABLE, tx -> rename(tx, "A", "x").update());
			assertEquals(List.of(), database.events, "the caller's connection is not changed");
			connection.rollback();
		}
	}

	@Test
	void aVendorLevelIsNotSerializable() {
		assertTrue(IsolationLevel.REPEATABLE_READ.isSatisfiedBy(4096));
		assertFalse(IsolationLevel.SERIALIZABLE.isSatisfiedBy(4096));
		assertFalse(IsolationLevel.READ_UNCOMMITTED.isSatisfiedBy(Connection.TRANSACTION_NONE));
	}

	@Test
	void aRefusedIsolationLevelDoesNotRunTheCallback() {
		database.failing.add("setTransactionIsolation");
		final WriteException e = assertThrows(WriteException.class,
				() -> jdbc.useTransaction(IsolationLevel.SERIALIZABLE, tx -> {
					throw new AssertionError("must not run");
				}));
		assertEquals(WriteException.Reason.UNSUPPORTED, e.getReason());
		assertEquals(TransactionOutcome.NOT_REQUIRED, e.getTransactionOutcome());
		// Not started, so not rolled back; the level cannot be restored either.
		assertEquals(List.of("setTransactionIsolation(8)", "setTransactionIsolation(2)", "abort", "close"),
				database.events);
	}

	@Test
	void theClientOfATransactionIsConfinedToItsCallbackAndThread() {
		final SqlappJdbcClient escaped = jdbc.inTransaction(tx -> {
			final CompletionException e = assertThrows(CompletionException.class,
					() -> CompletableFuture.runAsync(() -> names(tx)).join());
			assertInstanceOf(IllegalStateException.class, e.getCause());
			return tx;
		});
		assertThrows(IllegalStateException.class, () -> names(escaped));
		assertThrows(WriteException.class, () -> rename(escaped, "A", "x").update());
	}

	@Test
	void unconfirmedEndsDiscardTheConnection() {
		database.failing.add("commit");
		final WriteException commit = assertThrows(WriteException.class,
				() -> jdbc.useTransaction(tx -> rename(tx, "A", "x").update()));
		assertEquals(WriteException.Reason.COMMIT_FAILED, commit.getReason());
		assertEquals(TransactionOutcome.UNKNOWN, commit.getTransactionOutcome());
		assertEquals(List.of("setAutoCommit(false)", "commit", "abort", "close"), database.events);
		database.failing.clear();
		database.events.clear();

		database.failing.add("rollback");
		final IllegalStateException failure = new IllegalStateException("business rule");
		assertSame(failure, assertThrows(IllegalStateException.class, () -> jdbc.useTransaction(tx -> {
			rename(tx, "A", "x").update();
			throw failure;
		})));
		assertEquals(1, failure.getSuppressed().length);
		final WriteException rollback = assertInstanceOf(WriteException.class, failure.getSuppressed()[0]);
		assertEquals(WriteException.Reason.ROLLBACK_FAILED, rollback.getReason());
		assertEquals(TransactionOutcome.UNKNOWN, rollback.getTransactionOutcome());
		assertInstanceOf(SQLException.class, rollback.getCause());
		assertEquals(List.of("setAutoCommit(false)", "rollback", "abort", "close"), database.events);
		database.failing.clear();
		database.events.clear();

		database.failing.add("close");
		final WriteException cleanup = assertThrows(WriteException.class,
				() -> jdbc.useTransaction(tx -> rename(tx, "A", "kept").update()));
		assertEquals(WriteException.Reason.CLEANUP_FAILED, cleanup.getReason());
		assertEquals(TransactionOutcome.COMMITTED, cleanup.getTransactionOutcome());
		database.failing.clear();
		assertEquals(List.of("kept", "name B"), names(jdbc));
	}

	@Test
	void allSqlWriteEntrypointsReportRollbackFailure() {
		final List<java.util.function.Consumer<SqlappJdbcClient>> operations = List.of(
				c -> c.sql("UPDATE missing_table SET value = 1").update(),
				c -> c.sql("UPDATE missing_table SET value = 1").updateAndReturnKeys(),
				c -> c.sql("UPDATE missing_table SET value = 1").batchUpdate(List.of(java.util.Map.of())),
				c -> c.call("{call missing_procedure()}").execute(),
				c -> c.useTransaction(tx -> tx.sql("UPDATE missing_table SET value = 1").update()));
		database.failing.add("rollback");
		for (final var operation : operations) {
			final WriteException failure = assertThrows(WriteException.class, () -> operation.accept(jdbc));
			assertEquals(WriteException.Reason.EXECUTION_FAILED, failure.getReason());
			assertEquals(TransactionOutcome.UNKNOWN, failure.getTransactionOutcome());
			assertEquals(WriteException.Reason.ROLLBACK_FAILED,
					assertInstanceOf(WriteException.class, failure.getSuppressed()[0]).getReason());
		}
	}

	@Test
	void caughtFailuresAndPartialResultsReceiveTheEnclosingOutcome() {
		final AtomicReference<WriteException> sql = new AtomicReference<>();
		final AtomicReference<WriteException> entity = new AtomicReference<>();
		final WriteException outer = assertThrows(WriteException.class, () -> jdbc.useTransaction(tx -> {
			sql.set(assertThrows(WriteException.class, () -> tx.sql("UPDATE missing_table SET value = 1").update()));
			entity.set(assertThrows(WriteException.class, () -> tx.insert(employee("A"))));
			assertEquals(TransactionOutcome.PENDING, sql.get().getTransactionOutcome());
			assertEquals(TransactionOutcome.PENDING, entity.get().getResult().getTransactionOutcome());
		}));
		assertEquals(TransactionOutcome.ROLLED_BACK, outer.getTransactionOutcome());
		assertEquals(TransactionOutcome.ROLLED_BACK, sql.get().getTransactionOutcome());
		assertEquals(TransactionOutcome.ROLLED_BACK, entity.get().getTransactionOutcome());
		assertEquals(TransactionOutcome.ROLLED_BACK, entity.get().getResult().getTransactionOutcome());
	}

	@Test
	void propagatedInnerFailureKeepsItsIdentityAndFinalOutcome() {
		final AtomicReference<WriteException> inner = new AtomicReference<>();
		database.failing.add("rollback");
		final WriteException outer = assertThrows(WriteException.class, () -> jdbc.useTransaction(tx -> {
			inner.set(assertThrows(WriteException.class, () -> tx.insert(employee("A"))));
			throw inner.get();
		}));
		assertSame(inner.get(), outer);
		assertEquals(TransactionOutcome.UNKNOWN, outer.getTransactionOutcome());
		assertEquals(TransactionOutcome.UNKNOWN, outer.getResult().getTransactionOutcome());
	}

	@Test
	void borrowedFailureAndCleanupKeepThePendingOutcome() throws Exception {
		try (Connection connection = database.getConnection()) {
			connection.setAutoCommit(false);
			final SqlappJdbcClient borrowed = SqlappJdbcClient.builder(() -> new ConnectionProvider.ConnectionLease() {
				public Connection connection() {
					return connection;
				}

				public boolean ownsTransaction() {
					return false;
				}

				public void release() throws SQLException {
					throw new SQLException("release");
				}
			}).build();
			final WriteException failed = assertThrows(WriteException.class,
					() -> borrowed.sql("UPDATE missing_table SET value = 1").update());
			assertEquals(TransactionOutcome.PENDING, failed.getTransactionOutcome());
			final WriteException cleanup = assertThrows(WriteException.class,
					() -> rename(borrowed, "A", "pending").update());
			assertEquals(WriteException.Reason.CLEANUP_FAILED, cleanup.getReason());
			assertEquals(TransactionOutcome.PENDING, cleanup.getTransactionOutcome());
			connection.rollback();
		}
	}
}
