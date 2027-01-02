/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.client.WriteEntities.Employee;
import dev.sqlapp.jdbc.client.WriteEntities.OrderLine;

class BulkInputH2Test {
	@TempDir
	Path directory;
	TestDatabase database;
	SqlappJdbcClient jdbc;
	Catalog catalog;

	@DbTable("binary_data")
	public record BinaryData(Integer id, byte[] payload, BigDecimal amount) {
	}

	TestDatabase open() throws Exception {
		return TestDatabase.h2();
	}

	ImportRoute insertRoute() {
		return ImportRoute.BULK_INSERT;
	}

	@BeforeEach
	void setUp() throws Exception {
		database = open();
		catalog = WriteFixture.catalog();
		final var binary = new Table("binary_data");
		binary.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		binary.getColumns().add(new Column("payload").setDataType(DataType.VARBINARY).setLength(10));
		binary.getColumns().add(new Column("amount").setDataType(DataType.DECIMAL).setLength(5).setScale(2));
		binary.setPrimaryKey("pk_binary_data", binary.getColumns().get("id"));
		catalog.getSchemas().get(0).getTables().add(binary);
		jdbc = builder().build();
		WriteFixture.create(database, jdbc.dialect(), catalog);
		database.events.clear();
	}

	SqlappJdbcClient.Builder builder() {
		return SqlappJdbcClient.builder(database).schema(catalog).register(Employee.class, OrderLine.class,
				BinaryData.class);
	}

	@AfterEach
	void tearDown() throws Exception {
		database.failing.clear();
		database.shutdown();
	}

	long count() {
		return jdbc.sql("SELECT * FROM \"order_line\"").query(OrderLine.class).count();
	}

	@Test
	void iterableUsesOneIteratorAndBuilderCannotBeReplayed() {
		final var iterations = new AtomicInteger();
		final Iterable<OrderLine> input = () -> {
			assertEquals(1, iterations.incrementAndGet());
			return IntStream.range(0, 2500).mapToObj(i -> new OrderLine(i, 1, "x", 1)).iterator();
		};
		final var operation = jdbc.bulkInto(OrderLine.class).from(input);
		final var result = operation.insert();
		assertEquals(2500, result.getReadRows());
		assertEquals(2500, result.getAffectedRows().orElseThrow());
		assertEquals(insertRoute(), result.getRoute());
		assertEquals(TransactionOutcome.COMMITTED, result.getTransactionOutcome());
		assertEquals(2500, count());
		assertThrows(IllegalStateException.class, operation::insert);
		assertThrows(IllegalStateException.class, () -> operation.columns("item"));
	}

	@Test
	void streamClosesOnceBeforeCommitAndEmptyInputWorks() {
		final var closed = new AtomicInteger();
		final var input = Stream.of(new OrderLine(1, 1, "x", 1)).onClose(() -> {
			assertFalse(database.events.contains("commit"));
			closed.incrementAndGet();
		});
		jdbc.bulkInto(OrderLine.class).from(input).insert();
		assertEquals(1, closed.get());
		assertEquals(0, jdbc.bulkInto(OrderLine.class).from(Stream.empty()).insert().getReadRows());
	}

	@Test
	void lateSourceFailureRollsBackAfterAFlushedBatchAndClosesOnce() {
		final var consumed = new AtomicInteger();
		final var closed = new AtomicInteger();
		final var active = new java.util.concurrent.atomic.AtomicReference<java.sql.Connection>();
		final var observed = new java.util.concurrent.atomic.AtomicLong(-1);
		final ConnectionProvider delegate = ConnectionProvider.of(database);
		final ConnectionProvider provider = () -> {
			final var lease = delegate.acquire();
			active.set(lease.connection());
			return lease;
		};
		final var tracked = SqlappJdbcClient.builder(provider).schema(catalog).register(OrderLine.class).build();
		final var input = IntStream.range(0, 1500).mapToObj(i -> {
			consumed.incrementAndGet();
			if (i == 1200) {
				try (var statement = active.get().createStatement();
						var result = statement.executeQuery("SELECT COUNT(*) FROM \"order_line\"")) {
					result.next();
					observed.set(result.getLong(1));
				} catch (final java.sql.SQLException e) {
					throw new IllegalStateException(e);
				}
				throw new IllegalStateException("source failure");
			}
			return new OrderLine(i, 1, "x", 1);
		}).onClose(closed::incrementAndGet);
		final var failure = assertThrows(BulkInputException.class,
				() -> tracked.bulkInto(OrderLine.class).from(input).insert());
		assertEquals(ImportException.Reason.SOURCE, failure.getReason());
		assertEquals(TransactionOutcome.ROLLED_BACK, failure.getResult().getTransactionOutcome());
		assertEquals(1200, failure.getResult().getReadRows());
		assertEquals(1201, consumed.get());
		assertEquals(1000, observed.get(), "a complete batch had executed before the source failed");
		assertEquals(1, closed.get());
		assertEquals(0, count());
	}

	@Test
	void lateInvalidRecordHasStructuredEvidenceAndRollsBack() {
		final var input = IntStream.range(0, 1500)
				.mapToObj(i -> new OrderLine(i, 1, i == 1200 ? "x".repeat(30) : "ok", 1));
		final var failure = assertThrows(BulkInputException.class,
				() -> jdbc.bulkInto(OrderLine.class).from(input).insert());
		assertEquals(ImportException.Reason.VALIDATION, failure.getReason());
		assertEquals(1201, failure.getErrors().get(0).line());
		assertEquals(ImportError.Code.TOO_LONG, failure.getErrors().get(0).code());
		assertNull(failure.getErrors().get(0).value());
		assertEquals(TransactionOutcome.ROLLED_BACK, failure.getResult().getTransactionOutcome());
		assertEquals(0, count());
	}

	@Test
	void closeFailurePreventsCommit() {
		final var closed = new AtomicInteger();
		final var input = Stream.of(new OrderLine(1, 1, "x", 1)).onClose(() -> {
			closed.incrementAndGet();
			throw new IllegalStateException("close failure");
		});
		final var failure = assertThrows(BulkInputException.class,
				() -> jdbc.bulkInto(OrderLine.class).from(input).insert());
		assertEquals(ImportException.Reason.SOURCE, failure.getReason());
		assertEquals(TransactionOutcome.ROLLED_BACK, failure.getResult().getTransactionOutcome());
		assertEquals(1, closed.get());
		assertEquals(0, count());
	}

	@Test
	void streamIsClosedOnConfigurationFailureAndParallelStreamIsRefused() {
		final var closed = new AtomicInteger();
		assertThrows(ImportException.class, () -> jdbc.bulkInto(Employee.class)
				.from(Stream.<Employee>empty().onClose(closed::incrementAndGet)).columns("name").insert());
		assertThrows(IllegalArgumentException.class, () -> jdbc.bulkInto(OrderLine.class)
				.from(Stream.<OrderLine>empty().parallel().onClose(closed::incrementAndGet)).insert());
		assertEquals(2, closed.get());
	}

	@Test
	void iterableAndIteratorOwnershipIsExplicitAndClosesIdenticalObjectOnlyOnce() {
		class Input implements Iterable<OrderLine>, Iterator<OrderLine>, AutoCloseable {
			int closed;
			boolean available = true;

			public Iterator<OrderLine> iterator() {
				return this;
			}

			public boolean hasNext() {
				return available;
			}

			public OrderLine next() {
				available = false;
				return new OrderLine(1, 1, "x", 1);
			}

			public void close() {
				closed++;
			}
		}
		final var input = new Input();
		jdbc.bulkInto(OrderLine.class).from(input).closeSource().insert();
		assertEquals(1, input.closed);
	}

	@Test
	void defaultsMatchFileImportAndGeneratedValuesAreNotWrittenBack() throws Exception {
		final var input = new Employee(null, "A", "a", null, null);
		final var javaResult = jdbc.bulkInto(Employee.class).from(List.of(input)).columns("code", "name").insert();
		assertNull(input.getId());
		final Path file = directory.resolve("employee.csv");
		Files.writeString(file, "code,name\nB,b\n");
		final var fileResult = jdbc.importFile(file).into(Employee.class).insert();
		assertEquals(fileResult.getRoute(), javaResult.getRoute());
		assertEquals(fileResult.getWrittenColumns(), javaResult.getWrittenColumns());
		assertEquals(fileResult.getMissingColumns(), javaResult.getMissingColumns());
		assertEquals(List.of("n/a", "n/a"), jdbc.sql("SELECT * FROM \"employee\" ORDER BY \"code\"")
				.query(Employee.class).list().stream().map(Employee::getNote).toList());
	}

	@Test
	void mergeAndUpdatePreservePrimaryKeysAndOmittedColumns() {
		jdbc.insert(new Employee(null, "A", "old", 9, "keep"));
		final Long id = jdbc.sql("SELECT * FROM \"employee\"").query(Employee.class).single().getId();
		jdbc.bulkInto(Employee.class).from(List.of(new Employee(999L, "A", "new", null, null)))
				.columns("id", "code", "name").keepIdentity().matchKey("code").merge();
		jdbc.bulkInto(Employee.class).from(List.of(new Employee(null, "A", "updated", null, null)))
				.columns("code", "name").matchKey("code").update();
		final var stored = jdbc.sql("SELECT * FROM \"employee\"").query(Employee.class).single();
		assertEquals(id, stored.getId());
		assertEquals("updated", stored.getName());
		assertEquals("keep", stored.getNote());
		assertEquals(9, stored.getDeptId());
	}

	@Test
	void binaryIsTypedAndDecimalValidationIsStrict() {
		jdbc.bulkInto(BinaryData.class)
				.from(List.of(new BinaryData(1, new byte[] { 0, (byte) 255 }, new BigDecimal("12.34")),
						new BinaryData(2, new byte[0], null)))
				.insert();
		final var stored = jdbc.sql("SELECT * FROM \"binary_data\" ORDER BY \"id\"").query(BinaryData.class).list();
		assertArrayEquals(new byte[] { 0, (byte) 255 }, stored.get(0).payload());
		assertArrayEquals(new byte[0], stored.get(1).payload());
		assertThrows(BulkInputException.class, () -> jdbc.bulkInto(BinaryData.class)
				.from(List.of(new BinaryData(3, null, new BigDecimal("0.001")))).insert());
	}

	@Test
	void duplicateKeysAndTrackingLimitsFailRatherThanEvict() {
		final var duplicate = assertThrows(BulkInputException.class, () -> jdbc.bulkInto(OrderLine.class)
				.from(List.of(new OrderLine(1, 1, "a", 1), new OrderLine(1, 1, "b", 2))).merge());
		assertEquals(ImportError.Code.DUPLICATE_KEY, duplicate.getErrors().get(0).code());
		final var limited = assertThrows(BulkInputException.class, () -> jdbc.bulkInto(OrderLine.class)
				.from(List.of(new OrderLine(1, 1, "a", 1), new OrderLine(2, 1, "b", 2))).maxTrackedKeys(1).merge());
		assertTrue(limited.getMessage().contains("maxTrackedKeys"));
		assertEquals(0, count());
	}

	@Test
	void borrowedTransactionsRemainPendingOnSuccessAndFailure() throws Exception {
		try (var connection = database.getConnection()) {
			connection.setAutoCommit(false);
			final var borrowed = SqlappJdbcClient.builder(connection).schema(catalog).register(OrderLine.class).build();
			database.events.clear();
			assertEquals(TransactionOutcome.PENDING, borrowed.bulkInto(OrderLine.class)
					.from(List.of(new OrderLine(1, 1, "a", 1))).insert().getTransactionOutcome());
			final var failure = assertThrows(BulkInputException.class, () -> borrowed.bulkInto(OrderLine.class)
					.from(Stream.of(new OrderLine(2, 1, "x".repeat(30), 1))).insert());
			assertEquals(TransactionOutcome.PENDING, failure.getResult().getTransactionOutcome());
			assertTrue(database.events.isEmpty());
			connection.rollback();
		}
		assertEquals(0, count());
	}

	@Test
	void borrowedAutoCommitIsRefusedAndSourceStillCloses() throws Exception {
		final var closed = new AtomicInteger();
		try (var connection = database.getConnection()) {
			final var borrowed = SqlappJdbcClient.builder(connection).schema(catalog).register(OrderLine.class).build();
			final var failure = assertThrows(ImportException.class, () -> borrowed.bulkInto(OrderLine.class)
					.from(Stream.<OrderLine>empty().onClose(closed::incrementAndGet)).insert());
			assertEquals(ImportException.Reason.TRANSACTION_REQUIRED, failure.getReason());
		}
		assertEquals(1, closed.get());
	}

	@Test
	void failedCommitIsUnknownAndSourceIsNotReplayed() {
		final var closed = new AtomicInteger();
		database.failing.add("commit");
		final var failure = assertThrows(ImportException.class, () -> jdbc.bulkInto(OrderLine.class)
				.from(Stream.of(new OrderLine(1, 1, "x", 1)).onClose(closed::incrementAndGet)).insert());
		assertEquals(ImportException.Reason.COMMIT_FAILED, failure.getReason());
		assertEquals(TransactionOutcome.UNKNOWN, failure.getResult().getTransactionOutcome());
		assertEquals(1, closed.get());
	}

	@Test
	void borrowedIterableBodyIsOnlyClosedWithOptInAndBothCloseFailuresSurvive() {
		class Input implements Iterable<OrderLine>, AutoCloseable {
			int bodyClosed;
			int iteratorClosed;
			boolean fail;

			public Iterator<OrderLine> iterator() {
				class Cursor implements Iterator<OrderLine>, AutoCloseable {
					public boolean hasNext() {
						return false;
					}

					public OrderLine next() {
						throw new java.util.NoSuchElementException();
					}

					public void close() {
						iteratorClosed++;
						if (fail)
							throw new IllegalStateException("iterator close");
					}
				}
				return new Cursor();
			}

			public void close() {
				bodyClosed++;
				if (fail)
					throw new IllegalStateException("body close");
			}
		}
		final var borrowed = new Input();
		jdbc.bulkInto(OrderLine.class).from(borrowed).insert();
		assertEquals(0, borrowed.bodyClosed);
		assertEquals(1, borrowed.iteratorClosed);
		final var owned = new Input();
		jdbc.bulkInto(OrderLine.class).from(owned).closeSource().insert();
		assertEquals(1, owned.bodyClosed);
		assertEquals(1, owned.iteratorClosed);
		final var broken = new Input();
		broken.fail = true;
		final var failure = assertThrows(BulkInputException.class,
				() -> jdbc.bulkInto(OrderLine.class).from(broken).closeSource().insert());
		assertEquals(1, broken.bodyClosed);
		assertEquals(1, broken.iteratorClosed);
		boolean bodyFailureRetained = false;
		for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
			if (java.util.Arrays.stream(cause.getSuppressed()).anyMatch(e -> "body close".equals(e.getMessage())))
				bodyFailureRetained = true;
		}
		assertTrue(bodyFailureRetained);
	}

	@Test
	void reusingCallerBinaryBufferDoesNotChangeEarlierRows() {
		final byte[] buffer = new byte[1];
		final var source = IntStream.range(0, 20).mapToObj(i -> {
			buffer[0] = (byte) i;
			return new BinaryData(i, buffer, null);
		});
		jdbc.bulkInto(BinaryData.class).from(source).insert();
		final var result = jdbc.sql("SELECT * FROM \"binary_data\" ORDER BY \"id\"").query(BinaryData.class).list();
		for (int i = 0; i < result.size(); i++)
			assertArrayEquals(new byte[] { (byte) i }, result.get(i).payload());
	}

	@Test
	void repeatedNullAndValidValuesDoNotRetainEarlierRowState() {
		jdbc.bulkInto(BinaryData.class)
				.from(List.of(new BinaryData(1, new byte[] { 1 }, new BigDecimal("1.00")),
						new BinaryData(2, null, null), new BinaryData(3, new byte[0], new BigDecimal("0.00"))))
				.insert();
		final var result = jdbc.sql("SELECT * FROM \"binary_data\" ORDER BY \"id\"").query(BinaryData.class).list();
		assertNull(result.get(1).payload());
		assertNull(result.get(1).amount());
		assertArrayEquals(new byte[0], result.get(2).payload());
	}

	@Test
	void getterFailureIsReportedAsSourceFailureAndClosesInput() {
		final var closed = new AtomicInteger();
		final Employee broken = new Employee(null, "A", null, null, null) {
			@Override
			public String getName() {
				throw new IllegalStateException("getter failed");
			}
		};
		final var failure = assertThrows(BulkInputException.class, () -> jdbc.bulkInto(Employee.class)
				.from(Stream.of(broken).onClose(closed::incrementAndGet)).columns("code", "name").insert());
		assertEquals(ImportException.Reason.SOURCE, failure.getReason());
		assertEquals(1, closed.get());
		assertEquals(1, failure.getResult().getReadRows());
	}

	@Test
	void failedRollbackStaysUnknownWithoutRestoringAutoCommit() {
		database.failing.add("rollback");
		final var failure = assertThrows(BulkInputException.class,
				() -> jdbc.bulkInto(OrderLine.class).from(Stream.of(new OrderLine(1, 1, "x".repeat(30), 1))).insert());
		assertEquals(TransactionOutcome.UNKNOWN, failure.getResult().getTransactionOutcome());
		assertFalse(database.events.contains("setAutoCommit(true)"));
	}

	@Test
	void transactionPrerequisitesAreRecheckedOnTheActualExecutionLease() {
		final var leases = new AtomicInteger();
		final var closed = new AtomicInteger();
		final ConnectionProvider provider = () -> {
			final var connection = database.rawConnection();
			connection.setAutoCommit(leases.incrementAndGet() != 1);
			return new ConnectionProvider.ConnectionLease() {
				public java.sql.Connection connection() {
					return connection;
				}

				public boolean ownsTransaction() {
					return false;
				}

				public void release() throws java.sql.SQLException {
					connection.close();
				}
			};
		};
		final var configured = SqlappJdbcClient.builder(provider).schema(catalog).register(OrderLine.class).build();
		final var failure = assertThrows(ImportException.class, () -> configured.bulkInto(OrderLine.class)
				.from(Stream.of(new OrderLine(1, 1, "x", 1)).onClose(closed::incrementAndGet)).insert());
		assertEquals(ImportException.Reason.TRANSACTION_REQUIRED, failure.getReason());
		assertEquals(TransactionOutcome.NOT_REQUIRED, failure.getResult().getTransactionOutcome());
		assertEquals(1, closed.get());
		assertEquals(0, count());
	}

	@Test
	void secondarySourceCloseFailureDoesNotReplaceTheJdbcFailure() {
		jdbc.insert(new OrderLine(1, 1, "existing", 1));
		final var input = Stream.of(new OrderLine(1, 1, "duplicate", 1)).onClose(() -> {
			throw new IllegalStateException("secondary source close");
		});
		final var failure = assertThrows(BulkInputException.class,
				() -> jdbc.bulkInto(OrderLine.class).from(input).insert());
		assertEquals(ImportException.Reason.EXECUTION_FAILED, failure.getReason());
		assertEquals(TransactionOutcome.ROLLED_BACK, failure.getResult().getTransactionOutcome());
		assertEquals(1, count());
	}
}
