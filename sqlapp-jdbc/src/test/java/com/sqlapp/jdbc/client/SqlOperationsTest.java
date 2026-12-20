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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Handwritten SQL operations: actual H2 execution and observed JDBC boundaries.
 */
class SqlOperationsTest {
	private static final String INSERT = "INSERT INTO T (NAME) VALUES (/*name*/'x')";
	private TestDatabase database;
	private SqlappJdbcClient jdbc;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
		database.execute(
				"CREATE TABLE T (ID BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, NAME VARCHAR(40) UNIQUE, PAYLOAD BLOB)");
		jdbc = SqlappJdbcClient.builder(database).build();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.failing.clear();
		database.shutdown();
		assertEquals(database.opened.get(), database.closed.get());
	}

	@Test
	void generatedKeysMatchInsertedRowsAndExplicitColumns() {
		final SqlUpdateResult result = jdbc.sql(INSERT).param("name", "a").updateAndReturnKeys();
		assertEquals(1, result.updateCount());
		assertEquals(1, result.generatedKeys().size());
		final Object key = result.generatedKeys().getFirst().get("ID");
		assertEquals(key, jdbc.sql("SELECT ID FROM T").query(Long.class).single());
		assertThrows(UnsupportedOperationException.class, () -> result.generatedKeys().clear());
		assertThrows(UnsupportedOperationException.class, () -> result.generatedKeys().getFirst().put("x", 1));
		final SqlUpdateResult explicit = jdbc.sql(INSERT).param("name", "b").updateAndReturnKeys("ID");
		assertEquals(1, explicit.generatedKeys().size());
		assertEquals(2, ((Number) explicit.generatedKeys().getFirst().get("ID")).longValue());
		assertEquals(2,
				jdbc.sql("INSERT INTO T (NAME) VALUES ('c'), ('d')").updateAndReturnKeys().generatedKeys().size());
	}

	@Test
	void generatedKeysUseTransactionAndKeepSqlOnFailure() {
		final SqlUpdateResult result = jdbc.sql(INSERT).param("name", "a").updateAndReturnKeys();
		assertTrue(database.events.contains("commit"));
		final WriteException failure = assertThrows(WriteException.class,
				() -> jdbc.sql(INSERT).param("name", "a").updateAndReturnKeys());
		assertEquals("INSERT INTO T (NAME) VALUES (?)", failure.getSql());
		assertInstanceOf(SQLException.class, failure.getCause());
		assertEquals(1, result.updateCount());
		assertThrows(IllegalArgumentException.class, () -> jdbc.sql(INSERT).updateAndReturnKeys(""));
		assertThrows(IllegalArgumentException.class, () -> jdbc.sql(INSERT).updateAndReturnKeys("ID", "ID"));
		assertThrows(IllegalStateException.class, () -> jdbc.sql(INSERT).fetchSize(1).updateAndReturnKeys());
	}

	@Test
	void noGeneratedKeysIsAnEmptyList() {
		assertTrue(jdbc.sql("UPDATE T SET NAME = 'x'").updateAndReturnKeys().generatedKeys().isEmpty());
	}

	@Test
	void batchRespectsChunkSizeAndReusesStatements() {
		database.preparedSql.clear();
		final long[] counts = jdbc.sql(INSERT).batchUpdate(List.of(Map.of("name", "a"), Map.of("name", "b"),
				Map.of("name", "c"), Map.of("name", "d"), Map.of("name", "e")), 2);
		assertArrayEquals(new long[] { 1, 1, 1, 1, 1 }, counts);
		assertEquals(3, database.preparedSql.stream().filter(sql -> sql.startsWith("INSERT INTO T")).count());
		assertEquals(1, database.events.stream().filter("commit"::equals).count());
		assertEquals(List.of("a", "b", "c", "d", "e"),
				jdbc.sql("SELECT NAME FROM T ORDER BY ID").query(String.class).list());
	}

	@Test
	void dynamicBatchShapesPreserveInputOrderAndCommonParameters() {
		final String sql = "INSERT INTO T (NAME) VALUES (/*if special*/UPPER(/*name*/'x')/*end*/ /*if !special*/ /*name*/'x' /*end*/)";
		assertArrayEquals(new long[] { 1, 1, 1 }, jdbc.sql(sql).param("special", false).param("name", "default")
				.batchUpdate(List.of(Map.of("name", "a"), Map.of("special", true, "name", "b"), Map.of())));
		assertEquals(List.of("a", "B", "default"),
				jdbc.sql("SELECT NAME FROM T ORDER BY ID").query(String.class).list());
	}

	@Test
	void batchFailureReportsCountsAndRollsBackEarlierChunks() {
		final SqlBatchException failure = assertThrows(SqlBatchException.class, () -> jdbc.sql(INSERT)
				.batchUpdate(List.of(Map.of("name", "a"), Map.of("name", "b"), Map.of("name", "a")), 2));
		assertEquals(List.of(1L, 1L, (long) Statement.EXECUTE_FAILED), failure.getUpdateCounts());
		assertInstanceOf(java.sql.BatchUpdateException.class, failure.getCause());
		assertTrue(failure.getSql().contains("VALUES (?)"));
		assertEquals(0, jdbc.sql("SELECT COUNT(*) FROM T").query(Long.class).single());
		assertTrue(database.events.contains("rollback"));
	}

	@Test
	void missingParameterInLaterChunkRollsBackEarlierWrites() {
		assertThrows(SqlTemplateException.class,
				() -> jdbc.sql(INSERT).batchUpdate(List.of(Map.of("name", "a"), Map.of()), 1));
		assertEquals(0, jdbc.sql("SELECT COUNT(*) FROM T").query(Long.class).single());
	}

	@Test
	void batchEmptyAndInvalidInputsDoNotAcquireConnections() {
		final int opened = database.opened.get();
		assertArrayEquals(new long[0], jdbc.sql(INSERT).batchUpdate(List.of()));
		assertThrows(IllegalArgumentException.class, () -> jdbc.sql(INSERT).batchUpdate(List.of(), 0));
		assertThrows(NullPointerException.class,
				() -> jdbc.sql(INSERT).batchUpdate(Arrays.asList((Map<String, ?>) null)));
		assertThrows(IllegalArgumentException.class,
				() -> jdbc.sql(INSERT).batchUpdate(List.of(Map.of("name", new ByteArrayInputStream(new byte[0])))));
		assertThrows(IllegalStateException.class, () -> jdbc.sql(INSERT).fetchSize(10).batchUpdate(List.of()));
		assertEquals(opened, database.opened.get());
	}

	@Test
	void supplierStreamsStayOpenUntilBatchExecutionAndAreClosed() {
		final List<Boolean> closed = new ArrayList<>();
		final AtomicInteger created = new AtomicInteger();
		jdbc.sql("INSERT INTO T (NAME, PAYLOAD) VALUES (/*name*/'x', /*payload;type=BLOB*/null)")
				.paramSupplier("payload", () -> {
					final int index = created.getAndIncrement();
					closed.add(false);
					return new ByteArrayInputStream(new byte[] { 42 }) {
						@Override
						public synchronized int read(final byte[] b, final int off, final int len) {
							assertFalse(closed.get(index));
							return super.read(b, off, len);
						}

						@Override
						public void close() {
							closed.set(index, true);
						}
					};
				}).batchUpdate(List.of(Map.of("name", "a"), Map.of("name", "b")));
		assertEquals(List.of(true, true), closed);
		assertArrayEquals(new byte[] { 42 },
				(byte[]) jdbc.sql("SELECT PAYLOAD FROM T WHERE NAME='a'").query().single().get("PAYLOAD"));
	}

	@Test
	void borrowedConnectionNeverCommitsAndRequiresTransaction() throws Exception {
		try (Connection connection = database.rawConnection()) {
			final SqlappJdbcClient borrowed = SqlappJdbcClient.builder(connection).build();
			assertThrows(WriteException.class, () -> borrowed.sql(INSERT).param("name", "a").updateAndReturnKeys());
			assertThrows(WriteException.class, () -> borrowed.sql(INSERT).batchUpdate(List.of(Map.of("name", "a"))));
			connection.setAutoCommit(false);
			borrowed.sql(INSERT).param("name", "a").updateAndReturnKeys();
			borrowed.sql(INSERT).batchUpdate(List.of(Map.of("name", "b")));
			assertEquals(0, jdbc.sql("SELECT COUNT(*) FROM T").query(Long.class).single());
			connection.rollback();
			assertFalse(connection.isClosed());
		}
	}

	@Test
	void enclosingTransactionRollsBackGeneratedKeysAndBatch() {
		assertThrows(IllegalStateException.class, () -> jdbc.useTransaction(tx -> {
			tx.sql(INSERT).param("name", "a").updateAndReturnKeys();
			tx.sql(INSERT).batchUpdate(List.of(Map.of("name", "b")));
			throw new IllegalStateException("abort");
		}));
		assertEquals(0, jdbc.sql("SELECT COUNT(*) FROM T").query(Long.class).single());
	}

	@Test
	void mapResultsKeepLabelsOrderNullAndDetachedLobs() {
		databaseExecute("INSERT INTO T (NAME, PAYLOAD) VALUES ('a', X'0102')");
		final Map<String, Object> row = jdbc.sql(
				"SELECT NAME AS \"displayName\", CAST(NULL AS INT) AS \"missing\", PAYLOAD, CAST('hello' AS CLOB) AS C FROM T")
				.query().single();
		assertEquals(List.of("displayName", "missing", "PAYLOAD", "C"), new ArrayList<>(row.keySet()));
		assertEquals("a", row.get("displayName"));
		assertTrue(row.containsKey("missing"));
		assertNull(row.get("missing"));
		assertArrayEquals(new byte[] { 1, 2 }, (byte[]) row.get("PAYLOAD"));
		assertEquals("hello", row.get("C"));
		assertThrows(UnsupportedOperationException.class, () -> row.put("x", 1));
	}

	private void databaseExecute(final String sql) {
		try {
			database.execute(sql);
		} catch (final SQLException e) {
			throw new AssertionError(e);
		}
	}

	@Test
	void mapQueriesSupportReuseOptionalStreamCountAndAliases() {
		final var query = jdbc.sql("SELECT 1 AS \"number\", ARRAY[1, 2] AS A").query();
		assertEquals(1, query.single().get("number"));
		assertEquals(1, query.list().size());
		assertTrue(query.optional().isPresent());
		assertEquals(1, query.count());
		assertArrayEquals(new Object[] { 1, 2 }, (Object[]) query.single().get("A"));
		try (var stream = query.stream()) {
			assertEquals(1, stream.count());
		}
		assertThrows(ResultMappingException.class, () -> jdbc.sql("SELECT 1 AS X, 2 AS x").query().list());
		assertThrows(ResultMappingException.class, () -> jdbc.sql("SELECT ID AS X, ID AS x FROM T").query().list());
		assertThrows(IllegalStateException.class, () -> jdbc.sql("SELECT 1").mapColumn("a", "b").query());
	}

	@Test
	void extractorAggregatesJoinRowsAndRunsForEmptyResults() {
		final Map<Integer, List<String>> groups = jdbc
				.sql("SELECT * FROM (VALUES (1, 'a'), (1, 'b'), (2, 'c')) AS V(ID, NAME) ORDER BY ID, NAME")
				.fetchSize(2).extract(rs -> {
					final Map<Integer, List<String>> values = new LinkedHashMap<>();
					while (rs.next()) {
						values.computeIfAbsent(rs.getInt(1), key -> new ArrayList<>()).add(rs.getString(2));
					}
					return values;
				});
		assertEquals(Map.of(1, List.of("a", "b"), 2, List.of("c")), groups);
		assertEquals("empty", jdbc.sql("SELECT * FROM T").extract(rs -> rs.next() ? "present" : "empty"));
	}

	@Test
	void extractorClosesResourcesAfterEarlyReturnAndFailures() throws Exception {
		final AtomicReference<ResultSet> observed = new AtomicReference<>();
		assertEquals(Integer.valueOf(1), jdbc.sql("SELECT X FROM SYSTEM_RANGE(1, 3)").extract(rs -> {
			observed.set(rs);
			assertTrue(rs.next());
			return rs.getInt(1);
		}));
		assertTrue(observed.get().isClosed());
		final SqlappJdbcException failure = assertThrows(SqlappJdbcException.class,
				() -> jdbc.sql("SELECT 1").extract(rs -> {
					observed.set(rs);
					throw new SQLException("callback failed");
				}));
		assertEquals("SELECT 1", failure.getSql());
		assertTrue(observed.get().isClosed());
		assertThrows(IllegalStateException.class, () -> jdbc.sql("SELECT 1").extract(rs -> {
			observed.set(rs);
			throw new IllegalStateException("callback failed");
		}));
		assertTrue(observed.get().isClosed());
		assertThrows(IllegalStateException.class, () -> jdbc.sql("SELECT 1").excludeProperty("x").extract(rs -> null));
		assertThrows(IllegalStateException.class,
				() -> jdbc.sql("SELECT 1").streamingMode(StreamingMode.MYSQL_ROW_BY_ROW).extract(rs -> null));
	}

	@Test
	void driverWithoutBatchSupportFallsBackToIndividualUpdates() throws Exception {
		try (Connection connection = database.rawConnection()) {
			connection.setAutoCommit(false);
			final AtomicInteger batches = new AtomicInteger();
			final Connection wrapped = wrapConnection(connection, false, batches, null);
			final SqlappJdbcClient client = SqlappJdbcClient.builder(wrapped).build();
			assertArrayEquals(new long[] { 1, 1 },
					client.sql(INSERT).batchUpdate(List.of(Map.of("name", "a"), Map.of("name", "b"))));
			assertEquals(0, batches.get());
			connection.rollback();
		}
	}

	@Test
	void unknownCountsArePreservedAndFailedOrIncompleteCountsAreRejected() throws Exception {
		for (final int[] counts : List.of(new int[] { -2, -2 }, new int[] { 1, -3 }, new int[] { 1 })) {
			try (Connection connection = database.rawConnection()) {
				connection.setAutoCommit(false);
				final AtomicInteger batches = new AtomicInteger();
				final SqlappJdbcClient client = SqlappJdbcClient
						.builder(wrapConnection(connection, true, batches, counts)).build();
				if (counts[0] == -2) {
					assertArrayEquals(new long[] { -2, -2 },
							client.sql(INSERT).batchUpdate(List.of(Map.of("name", "a"), Map.of("name", "b"))));
				} else {
					final SqlBatchException failure = assertThrows(SqlBatchException.class,
							() -> client.sql(INSERT).batchUpdate(List.of(Map.of("name", "a"), Map.of("name", "b"))));
					assertEquals(Arrays.stream(counts).mapToObj(i -> (long) i).toList(), failure.getUpdateCounts());
				}
				assertEquals(1, batches.get());
				connection.rollback();
			}
		}
	}

	@Test
	void generatedKeyReadFailureRollsBackAndReleasesOwnedConnection() throws Exception {
		final Connection connection = database.getConnection();
		final Connection wrapped = proxy(Connection.class, connection, (method, args) -> {
			if (method.equals("prepareStatement") && args.length == 2) {
				final PreparedStatement statement = connection.prepareStatement((String) args[0], (int) args[1]);
				return proxy(PreparedStatement.class, statement, (name, values) -> {
					if (name.equals("getGeneratedKeys")) {
						throw new SQLException("injected key read failure");
					}
					return DELEGATE;
				});
			}
			return DELEGATE;
		});
		final ConnectionProvider provider = () -> new ConnectionProvider.ConnectionLease() {
			@Override
			public Connection connection() {
				return wrapped;
			}

			@Override
			public boolean ownsTransaction() {
				return true;
			}

			@Override
			public void release() throws SQLException {
				wrapped.close();
			}
		};
		final SqlappJdbcClient client = SqlappJdbcClient.builder(provider).build();
		final WriteException failure = assertThrows(WriteException.class,
				() -> client.sql(INSERT).param("name", "a").updateAndReturnKeys());
		assertEquals("injected key read failure", failure.getCause().getMessage());
		assertTrue(failure.getSql().contains("INSERT"));
		assertTrue(connection.isClosed());
		assertEquals(0, jdbc.sql("SELECT COUNT(*) FROM T").query(Long.class).single());
	}

	@Test
	void hsqlSupportsBatchKeysMapsAndExtraction() throws Exception {
		final TestDatabase hsql = TestDatabase.hsql();
		try {
			hsql.execute("CREATE TABLE T (ID BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, NAME VARCHAR(40))");
			final SqlappJdbcClient client = SqlappJdbcClient.builder(hsql).build();
			assertEquals(1, client.sql(INSERT).param("name", "a").updateAndReturnKeys("ID").generatedKeys().size());
			assertArrayEquals(new long[] { 1, 1 },
					client.sql(INSERT).batchUpdate(List.of(Map.of("name", "b"), Map.of("name", "c"))));
			assertEquals(3, client.sql("SELECT * FROM T").query().list().size());
			assertEquals(Long.valueOf(3), client.sql("SELECT COUNT(*) FROM T").extract(rs -> {
				rs.next();
				return rs.getLong(1);
			}));
		} finally {
			hsql.shutdown();
			assertEquals(hsql.opened.get(), hsql.closed.get());
		}
	}

	private static Connection wrapConnection(final Connection connection, final boolean batching,
			final AtomicInteger batches, final int[] counts) {
		return proxy(Connection.class, connection, (method, args) -> {
			if (method.equals("getMetaData")) {
				return proxy(DatabaseMetaData.class, connection.getMetaData(),
						(name, values) -> name.equals("supportsBatchUpdates") ? batching : DELEGATE);
			}
			if (method.equals("prepareStatement")) {
				return proxy(PreparedStatement.class, connection.prepareStatement((String) args[0]), (name, values) -> {
					if (name.equals("executeBatch")) {
						batches.incrementAndGet();
						if (counts != null) {
							return counts;
						}
					}
					return DELEGATE;
				});
			}
			return DELEGATE;
		});
	}

	private static final Object DELEGATE = new Object();

	@FunctionalInterface
	private interface Interceptor {
		Object apply(String method, Object[] args) throws Exception;
	}

	private static <T> T proxy(final Class<T> type, final T target, final Interceptor interceptor) {
		return type
				.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, (self, method, args) -> {
					final Object result = interceptor.apply(method.getName(), args);
					if (result != DELEGATE) {
						return result;
					}
					try {
						return method.invoke(target, args);
					} catch (final InvocationTargetException e) {
						throw e.getCause();
					}
				}));
	}
}
