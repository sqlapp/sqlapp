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

package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.sqlapp.jdbc.client.TreeFixture.DetailNote;
import dev.sqlapp.jdbc.client.TreeFixture.Order;
import dev.sqlapp.jdbc.client.TreeFixture.OrderDetail;
import dev.sqlapp.jdbc.client.WriteEntities.Employee;

/**
 * Writes are refused, before any SQL, on a connection whose driver ignores
 * setAutoCommit(false), as the Databricks driver does: every statement would
 * commit on its own and no transaction outcome would be true.
 */
class AutoCommitIgnoredH2Test {

	private TestDatabase database;
	private SqlappJdbcClient jdbc;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
		final var dialect = SqlappJdbcClient.builder(database).build().dialect();
		WriteFixture.create(database, dialect, WriteFixture.catalog());
		WriteFixture.create(database, dialect, TreeFixture.catalog());
		jdbc = SqlappJdbcClient.builder(database).schema(WriteFixture.catalog()).schema(TreeFixture.catalog())
				.register(Employee.class, Order.class, OrderDetail.class, DetailNote.class).build();
		database.ignoresAutoCommitOff = true;
		database.preparedSql.clear();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.shutdown();
	}

	private static Employee employee(final String code) {
		return new Employee(null, code, "name " + code, null, null);
	}

	private void assertRefused(final WriteException e) {
		assertRefused(e.getReason(), e.getMessage());
	}

	private void assertRefused(final TreeWriteException e) {
		assertRefused(e.getReason(), e.getMessage());
	}

	private void assertRefused(final WriteException.Reason reason, final String message) {
		assertEquals(WriteException.Reason.UNSUPPORTED, reason, message);
		assertTrue(message.contains("auto-commit"), message);
		assertEquals(List.of(), database.preparedSql, "no SQL ran");
	}

	private long count(final String table) throws Exception {
		database.ignoresAutoCommitOff = false;
		return jdbc.sql("SELECT COUNT(*) FROM \"" + table + "\"").query(Long.class).single();
	}

	@Test
	void entityWritesAreRefused() throws Exception {
		final WriteException e = assertThrows(WriteException.class,
				() -> jdbc.batchInsert(List.of(employee("A"), employee("B"))));
		assertRefused(e);
		assertEquals(TransactionOutcome.NOT_REQUIRED, e.getResult().getTransactionOutcome(),
				"no transaction was started, so none was rolled back");
		assertTrue(database.events.stream().noneMatch("rollback"::equals), database.events.toString());
		assertEquals(0, count("employee"));
	}

	@Test
	void treeWritesAreRefused() throws Exception {
		final TreeWriteException e = assertThrows(TreeWriteException.class,
				() -> jdbc.insertTree(new Order("alice", new OrderDetail("pen", 1))));
		assertRefused(e);
		assertEquals(0, count("orders"));
	}

	@Test
	void transactionsAndSqlUpdatesAreRefused() throws Exception {
		assertRefused(assertThrows(WriteException.class,
				() -> jdbc.useTransaction(tx -> tx.insert(employee("A")))));
		assertRefused(assertThrows(WriteException.class,
				() -> jdbc.sql("DELETE FROM \"employee\"").update()));
		assertEquals(0, count("employee"));
	}

	@Test
	void readsStillWork() throws Exception {
		assertEquals(0L, jdbc.sql("SELECT COUNT(*) FROM \"employee\"").query(Long.class).single());
	}

	@Test
	void allowNonAtomicWritesPermitsEntityAndSqlWritesWithAutoCommittedOutcome() throws Exception {
		final var optIn = SqlappJdbcClient.builder(database).schema(WriteFixture.catalog()).schema(TreeFixture.catalog())
				.register(Employee.class, Order.class, OrderDetail.class, DetailNote.class)
				.allowNonAtomicWrites(true).build();
		final WriteResult<Employee> inserted = optIn.batchInsert(List.of(employee("A"), employee("B")));
		assertEquals(TransactionOutcome.AUTO_COMMITTED, inserted.getTransactionOutcome());
		assertEquals(2, inserted.getEntries().size());
		assertTrue(database.events.stream().noneMatch("commit"::equals), database.events.toString());
		assertTrue(database.events.stream().noneMatch("rollback"::equals), database.events.toString());

		final long deleted = optIn.sql("DELETE FROM \"employee\" WHERE \"code\" = /*code*/''").param("code", "A")
				.update();
		assertEquals(1L, deleted);

		// Explicit transaction callbacks and multi-table tree writes remain refused.
		database.preparedSql.clear();
		assertRefused(assertThrows(WriteException.class,
				() -> optIn.useTransaction(tx -> tx.insert(employee("C")))));
		assertRefused(assertThrows(TreeWriteException.class,
				() -> optIn.insertTree(new Order("alice", new OrderDetail("pen", 1)))));

		// A failed write reports AUTO_COMMITTED (never ROLLED_BACK) and does not call rollback.
		final WriteException duplicate = assertThrows(WriteException.class,
				() -> optIn.insert(employee("B")));
		assertEquals(WriteException.Reason.EXECUTION_FAILED, duplicate.getReason());
		assertEquals(TransactionOutcome.AUTO_COMMITTED, duplicate.getResult().getTransactionOutcome());
		assertTrue(database.events.stream().noneMatch("rollback"::equals), database.events.toString());
		assertEquals(1L, count("employee"));
	}
}
