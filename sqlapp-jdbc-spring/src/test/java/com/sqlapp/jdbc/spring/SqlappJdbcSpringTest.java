/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc-spring.
 *
 * sqlapp-jdbc-spring is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc-spring is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc-spring.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.spring;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.client.DbTable;
import com.sqlapp.jdbc.client.EntityMapping;
import com.sqlapp.jdbc.client.IsolationLevel;
import com.sqlapp.jdbc.client.ImportException;
import com.sqlapp.jdbc.client.SqlappJdbcClient;
import com.sqlapp.jdbc.client.SqlBatchException;
import com.sqlapp.jdbc.client.TransactionOutcome;
import com.sqlapp.jdbc.client.TreeWriteException;
import com.sqlapp.jdbc.client.WriteException;
import com.sqlapp.jdbc.client.WriteResult;

class SqlappJdbcSpringTest {

	public record Item(Integer id, String name) {
	}

	@DbTable("item")
	public record VersionedItem(int id, String name, Integer version) {
	}

	private DriverManagerDataSource dataSource;
	private JdbcTemplate template;
	private TransactionTemplate transaction;
	private SqlappJdbcClient jdbc;

	private static Table item() {
		final Table table = new Table("item");
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("name").setDataType(DataType.VARCHAR).setLength(20));
		table.setPrimaryKey("pk_item", table.getColumns().get("id"));
		return table;
	}

	@BeforeEach
	void setUp() {
		dataSource = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "SA", "");
		template = new JdbcTemplate(dataSource);
		template.execute("CREATE TABLE \"item\" (\"id\" INT PRIMARY KEY, \"name\" VARCHAR(20))");
		transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
		jdbc = SqlappJdbcSpring.builder(dataSource).schema(item()).register(Item.class).build();
	}

	@Test
	void handwrittenBatchAndKeysUseSpringTransactionAndMapReads() {
		template.execute("CREATE TABLE generated_item (id BIGINT GENERATED ALWAYS AS IDENTITY, name VARCHAR(20))");
		transaction.executeWithoutResult(status -> {
			final var result = jdbc.sql("INSERT INTO generated_item (name) VALUES (/*name*/'x')").param("name", "a")
					.updateAndReturnKeys("ID");
			assertEquals(1, result.updateCount());
			assertEquals(1, result.generatedKeys().size());
			final long[] counts = jdbc.sql("INSERT INTO generated_item (name) VALUES (/*name*/'x')")
					.batchUpdate(List.of(Map.of("name", "b"), Map.of("name", "c")));
			assertArrayEquals(new long[] { 1, 1 }, counts);
			assertEquals(3, jdbc.sql("SELECT * FROM generated_item").query().list().size());
			assertEquals(Long.valueOf(3), jdbc.sql("SELECT COUNT(*) FROM generated_item").extract(rs -> {
				rs.next();
				return rs.getLong(1);
			}));
			assertEquals(3, template.queryForObject("SELECT COUNT(*) FROM generated_item", Integer.class));
			status.setRollbackOnly();
		});
		assertEquals(0, template.queryForObject("SELECT COUNT(*) FROM generated_item", Integer.class));
	}

	@Test
	void sqlBatchTranslationRetainsPartialCountsAndSql() {
		final DuplicateKeyException failure = assertThrows(DuplicateKeyException.class,
				() -> transaction.executeWithoutResult(
						status -> jdbc.sql("INSERT INTO \"item\" (\"id\", \"name\") VALUES (/*id*/0, /*name*/'x')")
								.batchUpdate(List.of(Map.of("id", 1, "name", "a"), Map.of("id", 1, "name", "b")), 1)));
		final var original = assertInstanceOf(SqlBatchException.class, failure.getSuppressed()[0]);
		assertEquals(1L, original.getUpdateCounts().getFirst());
		assertTrue(original.getSql().contains("INSERT"));
		assertTrue(names().isEmpty());
	}

	@Test
	void sqlBatchAndGeneratedKeysRequireSpringTransaction() {
		assertEquals(WriteException.Reason.TRANSACTION_REQUIRED,
				assertThrows(WriteException.class,
						() -> jdbc.sql("UPDATE \"item\" SET \"name\" = 'x'").batchUpdate(List.of(Map.of())))
						.getReason());
		assertEquals(WriteException.Reason.TRANSACTION_REQUIRED, assertThrows(WriteException.class,
				() -> jdbc.sql("UPDATE \"item\" SET \"name\" = 'x'").updateAndReturnKeys()).getReason());
	}

	@Test
	void procedureCallbacksShareSpringTransactionAndTranslateSqlFailures() {
		final var count = new java.util.concurrent.atomic.AtomicInteger();
		transaction.executeWithoutResult(status -> {
			final var result = jdbc.call("{call ABS(-5)}").resultSet(Long.class, value -> {
				assertEquals(5L, value);
				count.incrementAndGet();
			}).execute();
			assertEquals(java.util.Set.of(0), result.processedResultSets());
		});
		assertEquals(1, count.get());
		final var failure = assertThrows(org.springframework.dao.DataAccessException.class,
				() -> transaction.executeWithoutResult(status -> {
					jdbc.insert(new Item(1, "pending"));
					jdbc.call("{call ABS(-5)}").resultSet(rs -> {
						assertTrue(rs.next());
						throw new java.sql.SQLException("callback failed", "42000");
					}).execute();
				}));
		final var original = assertInstanceOf(WriteException.class, failure.getSuppressed()[0]);
		assertTrue(original.getSql().contains("ABS"));
		assertTrue(names().isEmpty());
	}

	@Test
	void metadataReadsJoinSpringTransactionsAndKeepModelsReusable() {
		final var request = jdbc.metadata().schema("PUBLIC").table("item");
		transaction.executeWithoutResult(status -> {
			final var connection = DataSourceUtils.getConnection(dataSource);
			try {
				final var table = request.get();
				assertEquals("item", table.getName());
				assertTrue(DataSourceUtils.isConnectionTransactional(connection, dataSource));
				assertEquals(false, connection.isClosed());
				jdbc.insert(new Item(4, "metadata"));
				status.setRollbackOnly();
			} catch (final java.sql.SQLException e) {
				throw new AssertionError(e);
			} finally {
				DataSourceUtils.releaseConnection(connection, dataSource);
			}
		});
		assertTrue(names().isEmpty());
	}

	@Test
	void metadataSqlFailuresUseTheSpringExceptionTranslator() {
		final var dialect = new com.sqlapp.data.db.dialect.h2.H2(() -> null) {
			@Override
			public com.sqlapp.data.db.metadata.CatalogReader getCatalogReader() {
				return new com.sqlapp.data.db.dialect.h2.metadata.H2CatalogReader(this) {
					@Override
					public String getCurrentCatalogName(final java.sql.Connection connection)
							throws java.sql.SQLException {
						throw new java.sql.SQLException("metadata denied", "42000");
					}
				};
			}
		};
		final var client = SqlappJdbcSpring.builder(dataSource).dialect(dialect).build();
		final var failure = assertThrows(org.springframework.dao.DataAccessException.class,
				() -> client.metadata().schemas().get());
		final var original = assertInstanceOf(com.sqlapp.jdbc.client.MetadataException.class,
				failure.getSuppressed()[0]);
		assertEquals(com.sqlapp.jdbc.client.MetadataException.Reason.READ_FAILED, original.getReason());
	}

	private List<String> names() {
		return template.queryForList("SELECT \"name\" FROM \"item\" ORDER BY \"id\"", String.class);
	}

	@Test
	void writeRequiresAnActiveTransaction() {
		final WriteException e = assertThrows(WriteException.class, () -> jdbc.insert(new Item(1, "a")));
		assertEquals(WriteException.Reason.TRANSACTION_REQUIRED, e.getReason());
		assertTrue(e.getMessage().contains("@Transactional"), e.getMessage());
		transaction.setReadOnly(true);
		final WriteException readOnly = assertThrows(WriteException.class,
				() -> transaction.executeWithoutResult(status -> jdbc.insert(new Item(1, "a"))));
		assertEquals(WriteException.Reason.TRANSACTION_REQUIRED, readOnly.getReason());
		assertEquals(List.of(), names());
	}

	@Test
	void aTransactionOfAnotherDataSourceIsNotEnoughForAWrite() {
		final DriverManagerDataSource other = new DriverManagerDataSource(
				"jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "SA", "");
		final TransactionTemplate otherTransaction = new TransactionTemplate(new DataSourceTransactionManager(other));
		final WriteException direct = assertThrows(WriteException.class,
				() -> otherTransaction.executeWithoutResult(status -> jdbc.insert(new Item(1, "a"))));
		assertEquals(WriteException.Reason.TRANSACTION_REQUIRED, direct.getReason());
		final WriteException afterRead = assertThrows(WriteException.class,
				() -> otherTransaction.executeWithoutResult(status -> {
					// The read binds a connection that no transaction manager commits.
					template.queryForList("SELECT 1");
					jdbc.insert(new Item(1, "a"));
				}));
		assertEquals(WriteException.Reason.TRANSACTION_REQUIRED, afterRead.getReason());
		assertEquals(List.of(), names());
	}

	@Test
	void writesParticipateAndSpringCommits() {
		final WriteResult<Item> result = transaction.execute(status -> {
			final WriteResult<Item> inserted = jdbc.insert(new Item(1, "a"));
			jdbc.update(new Item(1, "b"));
			assertEquals(List.of("b"), template.queryForList("SELECT \"name\" FROM \"item\"", String.class),
					"same connection and transaction as JdbcTemplate");
			return inserted;
		});
		assertEquals(TransactionOutcome.PENDING, result.getTransactionOutcome());
		assertEquals(List.of("b"), names());
	}

	@Test
	void sqlUpdatesAndCallbacksJoinTheSpringTransaction() {
		final String rename = "UPDATE \"item\" SET \"name\" = /*name*/'x'";
		final WriteException e = assertThrows(WriteException.class, () -> jdbc.sql(rename).param("name", "b").update());
		assertEquals(WriteException.Reason.TRANSACTION_REQUIRED, e.getReason());
		assertThrows(WriteException.class, () -> jdbc.useTransaction(tx -> tx.insert(new Item(1, "a"))));
		transaction.executeWithoutResult(status -> jdbc.useTransaction(tx -> {
			tx.insert(new Item(1, "a"));
			assertEquals(1, tx.sql(rename).param("name", "b").update());
		}));
		assertEquals(List.of("b"), names());
		transaction.executeWithoutResult(status -> {
			jdbc.useTransaction(tx -> tx.sql(rename).param("name", "c").update());
			status.setRollbackOnly();
		});
		assertEquals(List.of("b"), names(), "Spring ends the transaction");
		assertThrows(DuplicateKeyException.class, () -> transaction
				.executeWithoutResult(status -> jdbc.sql("INSERT INTO \"item\" VALUES (1, 'again')").update()));
	}

	@Test
	void theIsolationLevelIsTheOneOfTheSpringTransaction() {
		final WriteException e = assertThrows(WriteException.class, () -> transaction.executeWithoutResult(
				status -> jdbc.useTransaction(IsolationLevel.SERIALIZABLE, tx -> tx.insert(new Item(1, "a")))));
		assertEquals(WriteException.Reason.TRANSACTION_REQUIRED, e.getReason());
		transaction.setIsolationLevel(TransactionDefinition.ISOLATION_SERIALIZABLE);
		transaction.executeWithoutResult(
				status -> jdbc.useTransaction(IsolationLevel.SERIALIZABLE, tx -> tx.insert(new Item(1, "a"))));
		assertEquals(List.of("a"), names());
	}

	@Test
	void versionConflictsBecomeSpringOptimisticLockingFailures() {
		final Table table = item();
		table.getColumns().add(new Column("version").setDataType(DataType.INT));
		template.execute("ALTER TABLE \"item\" ADD \"version\" INT");
		final SqlappJdbcClient versioned = SqlappJdbcSpring.builder(dataSource).schema(table)
				.register(EntityMapping.of(VersionedItem.class).version("version")).build();
		transaction.executeWithoutResult(status -> versioned.insert(new VersionedItem(1, "a", 1)));
		final OptimisticLockingFailureException single = assertThrows(OptimisticLockingFailureException.class,
				() -> transaction.executeWithoutResult(status -> versioned.update(new VersionedItem(1, "b", 0))));
		assertInstanceOf(WriteException.class, single.getCause());
		final OptimisticLockingFailureException tree = assertThrows(OptimisticLockingFailureException.class,
				() -> transaction.executeWithoutResult(status -> versioned.execute(VersionedItem.class, session -> {
					session.select(VersionedItem.class);
					while (session.next(VersionedItem.class)) {
						session.delete(session.getEntity(VersionedItem.class));
						template.update("UPDATE \"item\" SET \"version\" = 2");
					}
				})));
		assertInstanceOf(TreeWriteException.class, tree.getCause());
		assertEquals(List.of("a"), names());
	}

	@Test
	void springRollbackRulesApply() {
		assertThrows(IllegalStateException.class, () -> transaction.executeWithoutResult(status -> {
			jdbc.insert(new Item(1, "a"));
			throw new IllegalStateException("business failure");
		}));
		assertEquals(List.of(), names());
		final DuplicateKeyException duplicate = assertThrows(DuplicateKeyException.class,
				() -> transaction.executeWithoutResult(status -> {
					jdbc.insert(new Item(2, "b"));
					jdbc.insert(new Item(2, "duplicate"));
				}));
		final WriteException original = (WriteException) Arrays.stream(duplicate.getSuppressed())
				.filter(WriteException.class::isInstance).findFirst().orElseThrow();
		assertEquals(TransactionOutcome.PENDING, original.getResult().getTransactionOutcome());
		assertTrue(original.getSql().contains("INSERT"), original.getSql());
		assertNotNull(duplicate.getCause());
		assertEquals(List.of(), names(), "Spring rolled back the earlier insert");
	}

	@Test
	void streamIsConsumedAndClosedInsideTheTransaction() {
		template.update("INSERT INTO \"item\" VALUES (1, 'a'), (2, 'b'), (3, 'c')");
		transaction.executeWithoutResult(status -> {
			final var bound = DataSourceUtils.getConnection(dataSource);
			try (Stream<Item> items = jdbc.sql("SELECT \"id\", \"name\" FROM \"item\" ORDER BY \"id\"")
					.query(Item.class).stream()) {
				assertEquals(List.of(new Item(1, "a"), new Item(2, "b")), items.limit(2).toList());
			}
			assertSame(bound, DataSourceUtils.getConnection(dataSource));
			try {
				assertTrue(!bound.isClosed(), "the transaction's connection stays open after stream close");
			} catch (final java.sql.SQLException e) {
				throw new AssertionError(e);
			}
			DataSourceUtils.releaseConnection(bound, dataSource);
			DataSourceUtils.releaseConnection(bound, dataSource);
		});
	}

	@Test
	void readsWorkWithoutATransaction() {
		template.update("INSERT INTO \"item\" VALUES (1, 'a')");
		assertEquals(List.of(new Item(1, "a")),
				jdbc.sql("SELECT \"id\", \"name\" FROM \"item\"").query(Item.class).list());
		assertEquals(1L, jdbc.sql("SELECT \"id\" FROM \"item\"").query(Integer.class).count());
	}

	@Test
	void sqlFailuresOutsideWritesAreTranslated() {
		final RuntimeException e = assertThrows(RuntimeException.class,
				() -> jdbc.sql("SELECT nope FROM \"item\"").query(Integer.class).list());
		assertInstanceOf(org.springframework.dao.DataAccessException.class, e);
	}

	@Test
	void importsParquetWithCoreDependencies(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory)
			throws Exception {
		final Table source = item();
		source.getRows().add(row -> {
			row.put("id", 42);
			row.put("name", "hardwood");
		});
		final var path = directory.resolve("items.parquet");
		com.sqlapp.data.schemas.rowiterator.ParquetTableIO.write(path, source);
		transaction.executeWithoutResult(status -> jdbc.importFile(path).into(Item.class).insert());
		assertEquals(List.of("hardwood"), names());
	}
}
