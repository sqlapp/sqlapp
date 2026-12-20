/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.BatchUpdateException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.client.TreeFixture.DetailNote;
import com.sqlapp.jdbc.client.TreeFixture.Order;
import com.sqlapp.jdbc.client.TreeFixture.OrderDetail;
import com.sqlapp.jdbc.client.WriteEntities.Employee;

class ReviewRegressionH2Test {
	@DbTable("doc")
	public static class Doc {
		public Integer id;
		public String name;
		@DbVersion
		public Integer version;

		public Doc() {
		}

		Doc(final int id, final Integer version) {
			this.id = id;
			this.name = "doc";
			this.version = version;
		}
	}

	@TempDir
	Path directory;
	private TestDatabase database;
	private SqlappJdbcClient jdbc;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
		final var dialect = SqlappJdbcClient.builder(database).build().dialect();
		WriteFixture.create(database, dialect, WriteFixture.catalog());
		WriteFixture.create(database, dialect, TreeFixture.catalog());
		database.execute("CREATE TABLE \"doc\" (\"id\" INT PRIMARY KEY, \"name\" VARCHAR(20), \"version\" INT)");
		final Table table = new Table("doc");
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("name").setDataType(DataType.VARCHAR).setLength(20));
		table.getColumns().add(new Column("version").setDataType(DataType.INT));
		table.setPrimaryKey("pk_doc", table.getColumns().get("id"));
		jdbc = SqlappJdbcClient.builder(database).schema(WriteFixture.catalog()).schema(TreeFixture.catalog())
				.schema(table).register(Employee.class, Doc.class, Order.class, OrderDetail.class, DetailNote.class)
				.build();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.failing.clear();
		database.shutdown();
	}

	private static Employee employee(final String code) {
		return new Employee(null, code, "name", null, null);
	}

	@Test
	void independentCommittedCleanupFailuresKeepTheirOutcomeAndRows() {
		for (final boolean entity : List.of(true, false)) {
			final String code = entity ? "ENTITY" : "SQL";
			final AtomicReference<WriteException> independent = new AtomicReference<>();
			final WriteException propagated = assertThrows(WriteException.class, () -> jdbc.useTransaction(tx -> {
				tx.insert(employee("INNER"));
				try {
					database.failing.add("close");
					independent.set(assertThrows(WriteException.class, () -> {
						if (entity)
							jdbc.insert(employee(code));
						else
							jdbc.sql("INSERT INTO \"employee\" (\"code\") VALUES (/*code*/'x')").param("code", code)
									.update();
					}));
				} finally {
					database.failing.clear();
				}
				throw independent.get();
			}));
			assertSame(independent.get(), propagated);
			assertEquals(TransactionOutcome.COMMITTED, propagated.getTransactionOutcome());
			if (entity)
				assertEquals(TransactionOutcome.COMMITTED, propagated.getResult().getTransactionOutcome());
			assertEquals(1, jdbc.sql("SELECT * FROM \"employee\" WHERE \"code\" = /*code*/'x'").param("code", code)
					.query().count());
			assertEquals(0, jdbc.sql("SELECT * FROM \"employee\" WHERE \"code\" = 'INNER'").query().count());
		}
	}

	@Test
	void independentUnknownAndBorrowedPendingFailuresAreNotFinalizedByAnotherScope() throws Exception {
		final WriteException unknown = assertThrows(WriteException.class, () -> jdbc.useTransaction(tx -> {
			try {
				database.failing.add("commit");
				jdbc.sql("INSERT INTO \"employee\" (\"code\") VALUES ('OUT')").update();
			} finally {
				database.failing.clear();
			}
		}));
		assertEquals(TransactionOutcome.UNKNOWN, unknown.getTransactionOutcome());
		try (Connection connection = database.getConnection()) {
			connection.setAutoCommit(false);
			final SqlappJdbcClient borrowed = SqlappJdbcClient.builder(connection).build();
			final WriteException pending = assertThrows(WriteException.class, () -> jdbc.useTransaction(
					tx -> tx.useTransaction(nested -> borrowed.sql("UPDATE missing SET x=1").update())));
			assertEquals(TransactionOutcome.PENDING, pending.getTransactionOutcome());
			connection.rollback();
		}
	}

	@Test
	void importBulkAndTreeFailuresFinalizeOnlyTheirEnclosingTransaction() throws Exception {
		jdbc.insert(employee("A"));
		final Path path = directory.resolve("duplicate.csv");
		Files.writeString(path, "code,name\nA,duplicate\n");
		for (final boolean rollbackFails : List.of(false, true)) {
			final AtomicReference<ImportException> file = new AtomicReference<>();
			final AtomicReference<ImportException> bulk = new AtomicReference<>();
			final AtomicReference<TreeWriteException> tree = new AtomicReference<>();
			final WriteException outer = assertThrows(WriteException.class, () -> jdbc.useTransaction(tx -> {
				file.set(assertThrows(ImportException.class, () -> tx.importFile(path).into(Employee.class).insert()));
				bulk.set(assertThrows(ImportException.class,
						() -> tx.bulkInto(Employee.class).from(List.of(employee("A"))).insert()));
				tree.set(assertThrows(TreeWriteException.class, () -> tx.insertTree(new Order("x".repeat(40)))));
				assertEquals(TransactionOutcome.PENDING, file.get().getResult().getTransactionOutcome());
				assertEquals(TransactionOutcome.PENDING, bulk.get().getResult().getTransactionOutcome());
				assertEquals(TransactionOutcome.PENDING, tree.get().getResult().getTransactionOutcome());
				if (rollbackFails)
					database.failing.add("rollback");
			}));
			database.failing.clear();
			final TransactionOutcome expected = rollbackFails ? TransactionOutcome.UNKNOWN
					: TransactionOutcome.ROLLED_BACK;
			assertEquals(expected, outer.getTransactionOutcome());
			assertEquals(expected, file.get().getResult().getTransactionOutcome());
			assertEquals(expected, bulk.get().getResult().getTransactionOutcome());
			assertEquals(expected, tree.get().getResult().getTransactionOutcome());
			for (final var failure : List.of(file.get(), bulk.get(), tree.get()))
				assertFalse(failure.getMessage().contains("the caller must roll back"), failure::getMessage);
		}
	}

	@Test
	void nullableVersionColumnsRejectNullInputButExplicitVersionsRemainUpdatable() throws Exception {
		final Path path = directory.resolve("version.csv");
		Files.writeString(path, "id,name,version\n1,doc,\n");
		final ImportValidationException file = assertThrows(ImportValidationException.class,
				() -> jdbc.importFile(path).into(Doc.class).insert());
		assertEquals(ImportError.Code.NULL_VALUE, file.getReport().getErrors().getFirst().code());
		final BulkInputException bulk = assertThrows(BulkInputException.class,
				() -> jdbc.bulkInto(Doc.class).from(List.of(new Doc(2, null))).insert());
		assertEquals(ImportError.Code.NULL_VALUE, bulk.getErrors().getFirst().code());
		assertTrue(jdbc.find(Doc.class, 1).isEmpty());
		assertTrue(jdbc.find(Doc.class, 2).isEmpty());
		Files.writeString(path, "id,name,version\n1,doc,0\n");
		jdbc.importFile(path).into(Doc.class).insert();
		jdbc.bulkInto(Doc.class).from(List.of(new Doc(2, 0))).insert();
		for (final int id : List.of(1, 2)) {
			final Doc row = jdbc.find(Doc.class, id).orElseThrow();
			jdbc.update(row);
			assertEquals(1, row.version);
		}
	}

	@Test
	void nullBatchCountsRetainTheDriverCauseAndPreviouslyReportedCounts() {
		jdbc.insert(employee("A"));
		final BatchUpdateException driver = new BatchUpdateException("driver failure", "23000", 1, (int[]) null);
		final AtomicInteger executions = new AtomicInteger();
		final ConnectionProvider provider = () -> {
			final Connection connection = database.getConnection();
			final Connection proxy = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { Connection.class }, (object, method, args) -> {
						final Object result;
						try {
							result = method.invoke(connection, args);
						} catch (final InvocationTargetException e) {
							throw e.getCause();
						}
						if (!(result instanceof PreparedStatement statement))
							return result;
						return Proxy.newProxyInstance(getClass().getClassLoader(),
								new Class<?>[] { PreparedStatement.class }, (o, m, a) -> {
									if (m.getName().equals("executeBatch") && executions.incrementAndGet() == 2)
										throw driver;
									try {
										return m.invoke(statement, a);
									} catch (final InvocationTargetException e) {
										throw e.getCause();
									}
								});
					});
			return new ConnectionProvider.ConnectionLease() {
				public Connection connection() {
					return proxy;
				}

				public boolean ownsTransaction() {
					return true;
				}

				public void release() throws SQLException {
					proxy.close();
				}
			};
		};
		final SqlBatchException failure = assertThrows(SqlBatchException.class,
				() -> SqlappJdbcClient.builder(provider).build().sql("UPDATE \"employee\" SET \"name\"=/*name*/'x'")
						.batchUpdate(List.of(Map.of("name", "first"), Map.of("name", "second")), 1));
		assertSame(driver, failure.getCause());
		assertEquals(List.of(1L), failure.getUpdateCounts());
		assertEquals(TransactionOutcome.ROLLED_BACK, failure.getTransactionOutcome());
		assertNotNull(failure.getSql());
		assertEquals("name", jdbc.sql("SELECT \"name\" FROM \"employee\"").query(String.class).single());
	}
}
