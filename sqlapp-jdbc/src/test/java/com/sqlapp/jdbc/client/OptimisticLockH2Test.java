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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.sql.OptimisticLockException;

/** Optimistic locking with {@link DbVersion}, on H2. */
class OptimisticLockH2Test {

	@DbTable("product")
	public static class Product {
		public Integer id;
		public String name;
		public Integer price;
		@DbVersion
		public Long version;
		@DbChildren
		public List<Part> parts = new ArrayList<>();

		public Product() {
		}

		Product(final int id, final String name) {
			this.id = id;
			this.name = name;
		}
	}

	@DbTable("part")
	public static class Part {
		public Integer partId;
		public Integer productId;
		public String label;
		@DbVersion
		public int rowVersion;

		public Part() {
		}

		Part(final int partId, final String label) {
			this.partId = partId;
			this.label = label;
		}
	}

	@DbTable("product")
	public record ProductRecord(int id, String name, Integer price, @DbVersion Long version) {
	}

	private TestDatabase database;
	private SqlappJdbcClient jdbc;

	TestDatabase database() throws Exception {
		return TestDatabase.h2();
	}

	static Catalog catalog() {
		final Table product = new Table("product");
		product.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		product.getColumns().add(new Column("name").setDataType(DataType.VARCHAR).setLength(20));
		product.getColumns().add(new Column("price").setDataType(DataType.INT));
		product.getColumns().add(new Column("version").setDataType(DataType.BIGINT));
		product.setPrimaryKey("pk_product", product.getColumns().get("id"));
		final Table part = new Table("part");
		part.getColumns().add(new Column("part_id").setDataType(DataType.INT).setNotNull(true));
		part.getColumns().add(new Column("product_id").setDataType(DataType.INT).setNotNull(true));
		part.getColumns().add(new Column("label").setDataType(DataType.VARCHAR).setLength(20));
		part.getColumns().add(new Column("row_version").setDataType(DataType.INT).setNotNull(true));
		part.setPrimaryKey("pk_part", part.getColumns().get("part_id"));
		final Catalog catalog = new Catalog();
		final Schema schema = new Schema();
		schema.getTables().add(product);
		schema.getTables().add(part);
		catalog.getSchemas().add(schema);
		part.getConstraints().addForeignKeyConstraint("fk_part_product", part.getColumns().get("product_id"),
				product.getColumns().get("id"));
		return catalog;
	}

	private static SqlappJdbcClient client(final SqlappJdbcClient.Builder builder) {
		return builder.schema(catalog()).register(Product.class, Part.class, ProductRecord.class).build();
	}

	@BeforeEach
	void setUp() throws Exception {
		database = database();
		WriteFixture.create(database, SqlappJdbcClient.builder(database).build().dialect(), catalog());
		jdbc = client(SqlappJdbcClient.builder(database));
	}

	@AfterEach
	void tearDown() throws Exception {
		database.failing.clear();
		database.shutdown();
	}

	private Product read(final int id) {
		return jdbc.sql("SELECT \"id\", \"name\", \"price\", \"version\" FROM \"product\" WHERE \"id\" = /*id*/0")
				.param("id", id).excludeProperty("parts").query(Product.class).single();
	}

	private String state(final int id) {
		final Product product = read(id);
		return product.name + ":" + product.version;
	}

	/** Another transaction's change. */
	private void change(final int id) {
		assertEquals(1, jdbc.sql("UPDATE \"product\" SET \"version\" = \"version\" + 1 WHERE \"id\" = /*id*/0")
				.param("id", id).update());
	}

	private static WriteException conflict(final org.junit.jupiter.api.function.Executable executable) {
		final WriteException e = assertThrows(WriteException.class, executable);
		assertEquals(WriteException.Reason.VERSION_CONFLICT, e.getReason(), e.getMessage());
		return e;
	}

	// ---- single and batch writes -----------------------------------------------

	@Test
	void insertStartsAtZeroAndUpdatesIncrement() {
		final Product product = new Product(1, "a");
		final WriteResult<Product> inserted = jdbc.insert(product);
		assertEquals(0L, product.version);
		assertEquals(Map.of("version", 0L), inserted.generatedValuesOf(product));
		product.name = "b";
		assertEquals(Map.of("version", 1L), jdbc.update(product).generatedValuesOf(product));
		assertEquals(1L, product.version);
		product.name = "c";
		jdbc.updateColumns(product, "name");
		assertEquals(2L, product.version);
		assertEquals("c:2", state(1));
		jdbc.delete(product);
		assertEquals(0, jdbc.sql("SELECT \"id\" FROM \"product\"").query(Integer.class).count());
	}

	@Test
	void aSuppliedVersionIsInserted() {
		final Product product = new Product(1, "a");
		product.version = 7L;
		jdbc.insert(product);
		assertEquals("a:7", state(1));
	}

	@Test
	void staleUpdateAndDeleteConflict() {
		final Product product = new Product(1, "a");
		jdbc.insert(product);
		change(1);
		product.name = "stale";
		final WriteException update = conflict(() -> jdbc.update(product));
		assertEquals(TransactionOutcome.ROLLED_BACK, update.getResult().getTransactionOutcome());
		assertEquals(OptionalLong.of(0), update.getResult().getEntries().get(0).affectedCount());
		assertEquals(Map.of(), update.getResult().getEntries().get(0).generatedValues());
		assertEquals(0L, product.version, "a failed update keeps the version that was read");
		conflict(() -> jdbc.updateColumns(product, "name"));
		conflict(() -> jdbc.delete(product));
		assertEquals("a:1", state(1));
		final Product current = read(1);
		jdbc.delete(current);
		conflict(() -> jdbc.update(current));
	}

	@Test
	void aConflictRollsBackTheWholeBatchAndKeepsEveryVersion() {
		final List<Product> products = List.of(new Product(1, "a"), new Product(2, "b"), new Product(3, "c"));
		jdbc.batchInsert(products);
		change(2);
		products.forEach(p -> p.name = "x");
		final WriteException e = conflict(() -> jdbc.batchUpdate(products));
		assertTrue(e.getMessage().contains("Input 1 "), e.getMessage());
		assertEquals(List.of(1L, 0L, 1L),
				e.getResult().getEntries().stream().map(n -> n.affectedCount().getAsLong()).toList());
		assertEquals(List.of(0L, 0L, 0L), products.stream().map(p -> p.version).toList());
		assertEquals("a:0", state(1));
		products.get(1).version = 1L;
		jdbc.batchUpdate(products, WriteOptions.defaults().batchSize(2));
		assertEquals(List.of(1L, 2L, 1L), products.stream().map(p -> p.version).toList());
		assertEquals("x:2", state(2));
		jdbc.batchDelete(products);
	}

	@Test
	void recordsReportTheNewVersionInTheResult() {
		final ProductRecord first = new ProductRecord(1, "a", 1, null);
		assertEquals(0L, jdbc.insert(first).generatedValuesOf(first).get("version"));
		final ProductRecord read = new ProductRecord(1, "b", 1, 0L);
		assertEquals(1L, jdbc.update(read).generatedValuesOf(read).get("version"));
		conflict(() -> jdbc.update(read));
	}

	@Test
	void aFailedCommitKeepsTheVersion() {
		final Product product = new Product(1, "a");
		jdbc.insert(product);
		database.failing.add("commit");
		assertEquals(WriteException.Reason.COMMIT_FAILED,
				assertThrows(WriteException.class, () -> jdbc.update(product)).getReason());
		assertEquals(0L, product.version);
	}

	@Test
	void repeatedUpdatesWorkInOneTransactionAndACaughtConflictRollsBack() {
		final Product product = new Product(1, "a");
		jdbc.useTransaction(tx -> {
			tx.insert(product);
			tx.update(product);
			tx.update(product);
		});
		assertEquals("a:2", state(1));
		final Product stale = read(1);
		change(1);
		final WriteException e = assertThrows(WriteException.class, () -> jdbc.useTransaction(tx -> {
			tx.insert(new Product(2, "b"));
			conflict(() -> tx.update(stale));
		}));
		assertEquals(WriteException.Reason.VERSION_CONFLICT, ((WriteException) e.getCause()).getReason());
		assertEquals(1, jdbc.sql("SELECT \"id\" FROM \"product\"").query(Integer.class).count());
	}

	@Test
	void unsafeRequestsFailBeforeAnySql() {
		final Product product = new Product(1, "a");
		database.preparedSql.clear();
		for (final org.junit.jupiter.api.function.Executable write : List.<org.junit.jupiter.api.function.Executable>of(
				() -> jdbc.update(product), () -> jdbc.delete(product), () -> jdbc.updateColumns(product, "version"),
				() -> jdbc.insert(product, WriteOptions.defaults().useDatabaseDefault("version")),
				() -> jdbc.insert(product, WriteOptions.defaults().defaultWhenNull("version")))) {
			assertEquals(WriteException.Reason.INVALID_INPUT, assertThrows(WriteException.class, write).getReason());
		}
		product.version = Long.MAX_VALUE;
		assertEquals(WriteException.Reason.INVALID_INPUT,
				assertThrows(WriteException.class, () -> jdbc.update(product)).getReason());
		assertEquals(WriteException.Reason.UNSUPPORTED,
				assertThrows(WriteException.class, () -> jdbc.merge(product)).getReason());
		assertEquals(List.of(), database.preparedSql);
	}

	// ---- mapping ---------------------------------------------------------------

	@DbTable("product")
	public static class Plain {
		public Integer id;
		public String name;
		public Integer price;
		public Long version;
	}

	@DbTable("product")
	public record TwoVersions(@DbVersion int id, String name, @DbVersion Integer price, long version) {
	}

	@Test
	void aVersionIsOptInAndValidatedByBuild() {
		final Plain plain = new Plain();
		plain.id = 1;
		plain.version = 5L;
		final SqlappJdbcClient unversioned = SqlappJdbcClient.builder(database).schema(catalog()).register(Plain.class)
				.build();
		unversioned.insert(plain);
		unversioned.update(plain);
		assertEquals("null:5", state(1), "a column name alone does not enable locking");
		SqlappJdbcClient.builder(database).schema(catalog()).register(EntityMapping.of(Plain.class).version("version"))
				.build().update(plain);
		assertEquals(6L, plain.version);
		for (final EntityMapping<?> mapping : List.of(EntityMapping.of(Plain.class).version("name"),
				EntityMapping.of(Plain.class).version("id"), EntityMapping.of(Plain.class).version("unknown"),
				EntityMapping.of(Plain.class).version("version").exclude("version"),
				EntityMapping.of(TwoVersions.class))) {
			assertThrows(MappingException.class,
					() -> SqlappJdbcClient.builder(database).schema(catalog()).register(mapping).build());
		}
	}

	// ---- trees -----------------------------------------------------------------

	private Product tree() {
		final Product product = new Product(1, "a");
		product.parts.add(new Part(10, "p"));
		product.parts.add(new Part(11, "q"));
		jdbc.insertTree(product);
		return product;
	}

	private String parts() {
		return jdbc.sql("SELECT \"label\", \"row_version\" FROM \"part\" ORDER BY \"part_id\"")
				.query((row, number) -> row.getString(1) + ":" + row.getInt(2)).list().toString();
	}

	private static void select(final EntitySession session) {
		session.select(Product.class);
		session.select(Part.class);
	}

	@Test
	void treeWritesCheckAndIncrementVersions() {
		final Product product = tree();
		assertEquals(0L, product.version);
		final List<Object> seen = new ArrayList<>();
		jdbc.execute(Product.class, session -> {
			select(session);
			while (session.next(Product.class)) {
				final Product current = session.getEntity(Product.class);
				current.name = "b";
				session.update(current);
				seen.add(current);
				while (session.next(Part.class)) {
					final Part part = session.getEntity(Part.class);
					if (part.partId == 10) {
						part.label = "changed";
						session.update(part);
						seen.add(part);
					} else {
						session.delete(part);
					}
				}
				final Part added = session.newEntity(current, () -> new Part(12, "new"));
				added.rowVersion = 3;
			}
		});
		assertEquals("b:1", state(1));
		assertEquals("[changed:1, new:3]", parts());
		assertEquals(1L, ((Product) seen.get(0)).version);
		assertEquals(1, ((Part) seen.get(1)).rowVersion);
		jdbc.update(seen.get(0));
		assertEquals("b:2", state(1));
	}

	@Test
	void aTreeConflictRollsBackTheTree() {
		tree();
		for (final boolean delete : new boolean[] { false, true }) {
			final TreeWriteException e = assertThrows(TreeWriteException.class, () -> jdbc.useTransaction(tx -> {
				tx.execute(Product.class, session -> {
					select(session);
					while (session.next(Product.class)) {
						while (session.next(Part.class)) {
							final Part part = session.getEntity(Part.class);
							if (delete) {
								session.delete(part);
							} else {
								session.update(part);
							}
							if (part.partId == 10) {
								tx.sql("UPDATE \"part\" SET \"row_version\" = 9 WHERE \"part_id\" = 10").update();
							}
						}
					}
				});
			}));
			assertEquals(WriteException.Reason.VERSION_CONFLICT, e.getReason(), e.getMessage());
			assertEquals(1, assertInstanceOf(OptimisticLockException.class, e.getCause()).getRows().size());
			assertEquals("[p:0, q:0]", parts());
		}
	}

	@Test
	void theVersionOfASelectedEntityMustNotChange() {
		tree();
		final TreeWriteException e = assertThrows(TreeWriteException.class,
				() -> jdbc.execute(Product.class, session -> {
					select(session);
					while (session.next(Product.class)) {
						final Product product = session.getEntity(Product.class);
						product.version = 5L;
						session.update(product);
					}
				}));
		assertEquals(WriteException.Reason.INVALID_INPUT, e.getReason());
		assertTrue(e.getMessage().contains("version"), e.getMessage());
	}

	// ---- generated SQL ---------------------------------------------------------

	@Test
	void everyDialectMatchesTheVersionStrictly() {
		for (final String[] product : new String[][] { { "PostgreSQL", "18" }, { "MySQL", "8" }, { "Oracle", "19" },
				{ "Microsoft SQL Server", "16" }, { "H2", "2" }, { "HSQL Database Engine", "2" } }) {
			final SqlappJdbcClient other = client(SqlappJdbcClient.builder(database)
					.dialect(DialectResolver.getInstance().getDialect(product[0], Integer.parseInt(product[1]), 0)));
			final Product stale = new Product(99, "x");
			stale.version = 1L;
			for (final Runnable write : List.<Runnable>of(() -> other.update(stale), () -> other.delete(stale))) {
				database.preparedSql.clear();
				assertThrows(WriteException.class, write::run);
				final String sql = database.preparedSql.get(0).replaceAll("[\"`\\[\\]]", "").replaceAll("\\s+", " ");
				assertTrue(sql.matches("(?i).*WHERE .*\\bid = \\?.* AND version = \\?.*"), product[0] + ": " + sql);
				assertEquals(sql.startsWith("UPDATE"), sql.contains("version = version + 1"), sql);
			}
		}
	}
}
