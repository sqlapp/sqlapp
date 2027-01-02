/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import dev.sqlapp.jdbc.client.WriteEntities.Employee;

class BulkInputStagingTest extends BulkInputH2Test {
	final StagingH2 staging = new StagingH2();

	@Override
	SqlappJdbcClient.Builder builder() {
		return super.builder().dialect(staging);
	}

	@Test
	void sourceClosesBeforeStagedApply() {
		final var closed = new AtomicBoolean();
		staging.beforeApply = () -> assertTrue(closed.get());
		final var result = jdbc.bulkInto(Employee.class)
				.from(Stream.of(new Employee(null, "A", "a", null, null)).onClose(() -> closed.set(true)))
				.columns("code", "name").matchKey("code").merge();
		assertEquals(ImportRoute.STAGING, result.getRoute());
		assertTrue(result.isKeyCollationChecked());
		assertFalse(result.isStagingTableRemaining());
	}

	@Override
	ImportRoute insertRoute() {
		return ImportRoute.JDBC_BATCH;
	}

	@Test
	void sourceFailureInStagingNeverAppliesPartialData() {
		final var applied = new AtomicBoolean();
		staging.beforeApply = () -> applied.set(true);
		final var input = IntStream.range(0, 1500).mapToObj(i -> {
			if (i == 1200)
				throw new IllegalStateException("source failure");
			return new Employee(null, "K" + i, "name", null, null);
		});
		final var failure = assertThrows(BulkInputException.class,
				() -> jdbc.bulkInto(Employee.class).from(input).columns("code", "name").matchKey("code").merge());
		assertEquals(TransactionOutcome.NOT_REQUIRED, failure.getResult().getTransactionOutcome());
		assertFalse(applied.get());
		assertFalse(failure.getResult().isStagingTableRemaining());
		assertEquals(0, jdbc.sql("SELECT * FROM \"employee\"").query(Employee.class).count());
	}

	@Test
	void sourceCloseFailureInStagingNeverAppliesPartialData() {
		final var applied = new AtomicBoolean();
		staging.beforeApply = () -> applied.set(true);
		final var input = Stream.of(new Employee(null, "A", "a", null, null)).onClose(() -> {
			throw new IllegalStateException("close failure");
		});
		final var failure = assertThrows(BulkInputException.class,
				() -> jdbc.bulkInto(Employee.class).from(input).columns("code", "name").matchKey("code").merge());
		assertFalse(applied.get());
		assertEquals(TransactionOutcome.NOT_REQUIRED, failure.getResult().getTransactionOutcome());
	}

	@Test
	void callerOwnedExistingStagingDoesNotCommit() throws Exception {
		staging.joins = false;
		database.execute("CREATE TABLE \"import_staging\" (\"code\" VARCHAR(10), \"name\" VARCHAR(30))");
		database.events.clear();
		jdbc.inTransaction(tx -> {
			final var result = tx.bulkInto(Employee.class).from(Stream.of(new Employee(null, "A", "a", null, null)))
					.columns("code", "name").matchKey("code").stagingTable("import_staging").merge();
			assertEquals(TransactionOutcome.PENDING, result.getTransactionOutcome());
			assertFalse(database.events.contains("commit"));
			return null;
		});
		assertEquals(1, database.events.stream().filter("commit"::equals).count());
	}
}
