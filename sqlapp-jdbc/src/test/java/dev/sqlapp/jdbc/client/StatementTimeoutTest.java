/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

class StatementTimeoutTest {
	@DbTable("item")
	public record Item(int id, String name) {
	}

	private TestDatabase database;
	@TempDir
	Path directory;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
		database.execute("CREATE TABLE \"item\" (\"id\" INT PRIMARY KEY, \"name\" VARCHAR(40))");
	}

	@AfterEach
	void tearDown() throws Exception {
		database.shutdown();
		assertEquals(database.opened.get(), database.closed.get());
	}

	private static Table item() {
		final Table table = new Table("item");
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		table.getColumns().add(new Column("name").setDataType(DataType.VARCHAR).setLength(40));
		table.setPrimaryKey("pk_item", table.getColumns().get("id"));
		return table;
	}

	private SqlappJdbcClient client(final ConnectionProvider provider) {
		return SqlappJdbcClient.builder(provider).schema(item()).register(Item.class).queryTimeout(12).build();
	}

	private void timed(final Runnable work) {
		database.statementTimeouts.clear();
		work.run();
		assertFalse(database.statementTimeouts.isEmpty());
		assertTrue(database.statementTimeouts.stream().allMatch(value -> value == 12),
				database.statementTimeouts::toString);
	}

	@Test
	void everyFacadeExecutionUsesTheClientLimit() throws Exception {
		final SqlappJdbcClient jdbc = client(ConnectionProvider.of(database));
		timed(() -> jdbc.insert(new Item(1, "one")));
		timed(() -> jdbc.find(Item.class, 1));
		timed(() -> jdbc.update(new Item(1, "changed")));
		timed(() -> jdbc.merge(new Item(1, "merged")));
		timed(() -> jdbc.batchInsert(List.of(new Item(2, "two"), new Item(3, "three")),
				WriteOptions.defaults().batchSize(1)));
		timed(() -> jdbc.insertTree(new Item(4, "tree")));
		timed(() -> jdbc.execute(Item.class, session -> {
			session.select(Item.class);
			while (session.next(Item.class)) {
				final Item row = session.getEntity(Item.class);
				session.update(row, new Item(row.id(), "session"));
			}
		}));
		timed(() -> jdbc.sql("SELECT 1").query(Integer.class).single());
		timed(() -> jdbc.sql("SELECT 1").query(Integer.class).count());
		timed(() -> {
			try (var stream = jdbc.sql("SELECT 1").query(Integer.class).stream()) {
				assertEquals(1, stream.count());
			}
		});
		timed(() -> jdbc.call("{call ABS(/*value*/0)}").param("value", -1).execute());
		timed(() -> jdbc.bulkInto(Item.class).from(List.of(new Item(5, "bulk"))).insert());
		final Path file = Files.writeString(directory.resolve("items.csv"), "id,name\n6,file\n");
		timed(() -> jdbc.importFile(file).into(Item.class).insert());
		timed(() -> jdbc.inTransaction(tx -> {
			tx.insert(new Item(7, "transaction"));
			return null;
		}));
	}

	@Test
	void statementOverridesCannotLengthenTheClientLimit() {
		final SqlappJdbcClient jdbc = client(ConnectionProvider.of(database));
		for (final int requested : List.of(3, 30, 0)) {
			database.statementTimeouts.clear();
			jdbc.sql("SELECT 1").queryTimeout(requested).query(Integer.class).single();
			assertEquals(List.of(requested == 3 ? 3 : 12), database.statementTimeouts);
		}
		assertThrows(IllegalArgumentException.class, () -> SqlappJdbcClient.builder(database).queryTimeout(-1));
	}

	private ConnectionProvider deadlines(final AtomicInteger seconds) {
		return deadlines(seconds::get);
	}

	private ConnectionProvider deadlines(final Supplier<Integer> seconds) {
		return () -> new ConnectionProvider.ConnectionLease() {
			private final Connection connection = database.getConnection();

			@Override
			public Connection connection() {
				return connection;
			}

			@Override
			public boolean ownsTransaction() {
				return true;
			}

			@Override
			public Integer remainingTimeoutSeconds() {
				return seconds.get();
			}

			@Override
			public void release() throws SQLException {
				connection.close();
			}
		};
	}

	@Test
	void deadlineIsReevaluatedForEachBatchAndExpiredBeforeStatementCreation() {
		final AtomicInteger seconds = new AtomicInteger(8);
		final SqlappJdbcClient jdbc = client(deadlines(seconds));
		database.afterStatementExecution = () -> seconds.set(2);
		jdbc.sql("INSERT INTO \"item\" VALUES (/*id*/0, 'batch')")
				.batchUpdate(List.of(Map.of("id", 1), Map.of("id", 2)), 1);
		assertEquals(List.of(8, 2), database.statementTimeouts);
		seconds.set(0);
		database.preparedSql.clear();
		assertThrows(SqlappJdbcException.class, () -> jdbc.sql("SELECT 1").query(Integer.class).single());
		assertTrue(database.preparedSql.isEmpty(), "expired before preparing SQL");
	}

	@Test
	void expirationBetweenBatchesRollsBackWithoutExecutingTheNextBatch() {
		final AtomicInteger seconds = new AtomicInteger(8);
		final SqlappJdbcClient jdbc = client(deadlines(seconds));
		database.afterStatementExecution = () -> seconds.set(0);
		assertThrows(WriteException.class, () -> jdbc.batchInsert(List.of(new Item(1, "one"), new Item(2, "two")),
				WriteOptions.defaults().batchSize(1)));
		assertEquals(List.of(8), database.statementTimeouts);
		database.afterStatementExecution = () -> {
		};
		assertEquals(0L, SqlappJdbcClient.builder(database).build().sql("SELECT COUNT(*) FROM \"item\"")
				.query(Long.class).single());
	}

	@Test
	void timedStagingSkipsNativeTransferAndRetainsItsTransaction() throws Exception {
		final StagingH2 dialect = new StagingH2();
		dialect.direct = true;
		final SqlappJdbcClient jdbc = SqlappJdbcClient.builder(database).schema(item()).register(Item.class)
				.dialect(dialect).queryTimeout(12).build();
		final Path file = Files.writeString(directory.resolve("stage.csv"), "id,name\n1,staged\n");
		final ImportResult result = jdbc.importFile(file).into(Item.class).staging(StagingMode.REQUIRED).merge();
		assertEquals(ImportRoute.STAGING, result.getRoute());
		assertFalse(result.isDirectLoad());
		assertTrue(result.getDiagnostics().stream().anyMatch(value -> value.contains("timeout")));
		assertEquals("staged", jdbc.find(Item.class, 1).orElseThrow().name());
		assertTrue(database.statementTimeouts.stream().allMatch(value -> value == 12));
	}

	@Test
	void unlimitedLeaseIsNotWrapped() throws Exception {
		for (final Integer limit : new Integer[] { null, 0 }) {
			final ConnectionProvider.ConnectionLease delegate = deadlines(() -> null).acquire();
			final ConnectionProvider.ConnectionLease lease = StatementTimeout.provider(() -> delegate, limit)
					.acquire();
			try {
				assertSame(delegate, lease, "limit " + limit);
				assertFalse(StatementTimeout.isLimited(lease.connection()));
			} finally {
				lease.release();
			}
		}
		database.statementTimeouts.clear();
		SqlappJdbcClient.builder(database).build().sql("SELECT 1").query(Integer.class).single();
		assertFalse(database.statementTimeouts.isEmpty());
		assertTrue(database.statementTimeouts.stream().allMatch(value -> value == 0),
				database.statementTimeouts::toString);
	}

	@Test
	void wrappedConnectionAndStatementEqualThemselves() throws Exception {
		final ConnectionProvider.ConnectionLease lease = StatementTimeout.provider(deadlines(() -> 5), null)
				.acquire();
		try {
			final Connection connection = lease.connection();
			assertTrue(StatementTimeout.isLimited(connection));
			assertEquals(connection, connection);
			assertTrue(new HashSet<>(List.of(connection)).contains(connection));
			assertEquals(System.identityHashCode(connection), connection.hashCode());
			try (Statement statement = connection.createStatement()) {
				assertEquals(statement, statement);
				assertTrue(new HashSet<>(List.of(statement)).contains(statement));
				assertEquals(connection, statement.getConnection());
			}
		} finally {
			lease.release();
		}
	}

	@Test
	void failingDeadlineLookupReleasesTheUnlimitedLease() {
		final ConnectionProvider provider = StatementTimeout.provider(deadlines(() -> {
			throw new IllegalStateException("transaction timed out");
		}), null);
		assertThrows(IllegalStateException.class, provider::acquire);
	}
}
