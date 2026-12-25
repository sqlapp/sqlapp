/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.OptionalLong;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.jdbc.client.WriteEntities.Employee;
import dev.sqlapp.jdbc.client.WriteEntities.OrderLine;

class InsertNotExistsH2Test {
	TestDatabase database;
	SqlappJdbcClient jdbc;
	Catalog catalog;

	TestDatabase open() throws Exception {
		return TestDatabase.h2();
	}

	@BeforeEach
	void setUp() throws Exception {
		database = open();
		catalog = WriteFixture.catalog();
		jdbc = SqlappJdbcClient.builder(database).schema(catalog).register(Employee.class, OrderLine.class).build();
		WriteFixture.create(database, jdbc.dialect(), catalog);
		database.preparedSql.clear();
		database.events.clear();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.failing.clear();
		database.shutdown();
	}

	@Test
	void compositeKeyInsertsOnceAndNeverUpdatesExistingRow() {
		final var first = jdbc.insertNotExists(new OrderLine(1, 2, "original", 3));
		final var skipped = jdbc.insertNotExists(new OrderLine(1, 2, "changed", 9));
		assertEquals(WriteOperation.INSERT_NOT_EXISTS, first.getOperation());
		assertEquals(1, first.getKnownAffectedCount());
		assertEquals(0, skipped.getKnownAffectedCount());
		assertEquals(List.of("order_id", "line_no"), skipped.getMatchKey());
		assertEquals(TransactionOutcome.COMMITTED, skipped.getTransactionOutcome());
		assertEquals(2, database.preparedSql.size());
		assertTrue(database.preparedSql.stream().allMatch(sql -> sql.contains("NOT EXISTS")));
		assertEquals("original",
				jdbc.find(OrderLine.class, java.util.Map.of("orderId", 1, "lineNo", 2)).orElseThrow().item());
	}

	@Test
	void batchKeepsPerInputCountsForDuplicateKeys() {
		final var result = jdbc.batchInsertNotExists(
				List.of(new OrderLine(1, 1, "a", 1), new OrderLine(1, 1, "b", 2), new OrderLine(1, 2, "c", 3)),
				WriteOptions.defaults().batchSize(2));
		assertEquals(List.of(OptionalLong.of(1), OptionalLong.of(0), OptionalLong.of(1)),
				result.getEntries().stream().map(e -> e.affectedCount()).toList());
		assertEquals(2, result.getStatementExecutions());
		assertEquals(2, result.getKnownAffectedCount());
	}

	@Test
	void naturalKeyDefaultsAndGeneratedIdentityAreNotWrittenBack() {
		final var options = WriteOptions.defaults().matchKey("code").useDatabaseDefault("note");
		final var input = new Employee(null, "A", "first", null, null);
		final var inserted = jdbc.insertNotExists(input, options);
		final var ignored = new Employee(null, "A", "second", null, "ignored");
		final var skipped = jdbc.insertNotExists(ignored, options);
		assertEquals(1, inserted.getKnownAffectedCount());
		assertEquals(0, skipped.getKnownAffectedCount());
		assertNull(input.getId());
		assertNull(ignored.getId());
		assertTrue(inserted.generatedValuesOf(input).isEmpty());
		final var stored = jdbc.sql("SELECT * FROM \"employee\"").query(Employee.class).single();
		assertNotNull(stored.getId());
		assertEquals("first", stored.getName());
		assertEquals("n/a", stored.getNote());
	}

	@Test
	void invalidKeysAndOmittedKeysAreRejectedBeforeWriting() {
		assertThrows(WriteException.class, () -> jdbc.insertNotExists(new Employee(null, "A", null, null, null)));
		assertThrows(WriteException.class,
				() -> jdbc.insertNotExists(new OrderLine(1, 1, "x", 1), WriteOptions.defaults().matchKey("item")));
		assertThrows(WriteException.class, () -> jdbc.insertNotExists(new OrderLine(1, 1, "x", 1),
				WriteOptions.defaults().useDatabaseDefault("orderId")));
		assertTrue(database.preparedSql.isEmpty());
	}

	@Test
	void versionedEntitiesAreRefusedWithoutChangingTheirState() {
		final var versioned = SqlappJdbcClient.builder(database).schema(catalog)
				.register(EntityMapping.of(Employee.class).version("deptId")).build();
		final var input = new Employee(null, "A", "name", null, null);
		final var failure = assertThrows(WriteException.class,
				() -> versioned.insertNotExists(input, WriteOptions.defaults().matchKey("code")));
		assertEquals(WriteException.Reason.UNSUPPORTED, failure.getReason());
		assertNull(input.getId());
		assertNull(input.getDeptId());
		assertTrue(database.preparedSql.isEmpty());
	}

	@Test
	void dynamicDefaultsAndExplicitIdentityStillUseInsertSemantics() {
		final var options = WriteOptions.defaults().matchKey("code").preserveGeneratedValues().defaultWhenNull("note");
		final var result = jdbc.batchInsertNotExists(List.of(new Employee(100L, "A", "a", null, null),
				new Employee(101L, "B", "b", null, "explicit"), new Employee(102L, "A", "skipped", null, null)),
				options);
		assertEquals(2, result.getKnownAffectedCount());
		final var stored = jdbc.sql("SELECT * FROM \"employee\" ORDER BY \"id\"").query(Employee.class).list();
		assertEquals(List.of(100L, 101L), stored.stream().map(Employee::getId).toList());
		assertEquals(List.of("n/a", "explicit"), stored.stream().map(Employee::getNote).toList());
	}

	@Test
	void expectOneRollsBackEarlierInsertWhenLaterInputIsSkipped() {
		final var result = assertThrows(WriteException.class,
				() -> jdbc.batchInsertNotExists(List.of(new OrderLine(1, 1, "a", 1), new OrderLine(1, 1, "b", 2)),
						WriteOptions.defaults().expectOne()));
		assertEquals(TransactionOutcome.ROLLED_BACK, result.getResult().getTransactionOutcome());
		assertEquals(0, jdbc.sql("SELECT * FROM \"order_line\"").query(OrderLine.class).count());
	}

	@Test
	void unrelatedUniqueConflictIsNotIgnoredAndRollsBack() {
		jdbc.insert(new Employee(null, "A", "existing", null, null));
		final var result = assertThrows(WriteException.class,
				() -> jdbc.insertNotExists(new Employee(999L, "A", "new", null, null),
						WriteOptions.defaults().preserveGeneratedValues()));
		assertEquals(WriteException.Reason.EXECUTION_FAILED, result.getReason());
		assertEquals(TransactionOutcome.ROLLED_BACK, result.getResult().getTransactionOutcome());
		assertEquals(1, jdbc.sql("SELECT * FROM \"employee\"").query(Employee.class).count());
	}

	@Test
	void borrowedTransactionStaysPendingAndIsNotCommitted() throws Exception {
		try (var connection = database.getConnection()) {
			connection.setAutoCommit(false);
			final var borrowed = SqlappJdbcClient.builder(connection).schema(catalog).register(OrderLine.class).build();
			database.events.clear();
			assertEquals(TransactionOutcome.PENDING,
					borrowed.insertNotExists(new OrderLine(1, 1, "x", 1)).getTransactionOutcome());
			assertTrue(database.events.isEmpty());
			connection.rollback();
		}
		assertEquals(0, jdbc.sql("SELECT * FROM \"order_line\"").query(OrderLine.class).count());
	}
}
