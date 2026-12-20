/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.jdbcclient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.db.sql.SqlOperation;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.client.DbChildren;
import com.sqlapp.jdbc.client.DbColumn;
import com.sqlapp.jdbc.client.DbForeignKey;
import com.sqlapp.jdbc.client.DbId;
import com.sqlapp.jdbc.client.DbTable;
import com.sqlapp.jdbc.client.DbTransient;
import com.sqlapp.jdbc.client.DbVersion;
import com.sqlapp.jdbc.client.SchemaDeclaration;
import com.sqlapp.jdbc.client.SqlStatement;
import com.sqlapp.jdbc.client.SqlappJdbcClient;
import com.sqlapp.jdbc.client.TreeWriteException;
import com.sqlapp.jdbc.client.WriteException;
import com.sqlapp.jdbc.client.WriteOptions;

/**
 * SQL updates, transactions over several calls, optimistic locking and reads by
 * primary key. Every
 * test uses its own range of ids in tables created on first use. The data
 * source may have a single connection, so a callback uses only the client it
 * receives.
 */
interface TransactionAndVersionTests {

	@DbTable("JC_VER_PRODUCT")
	public static class Product {
		@DbId
		public int id;
		@DbColumn(type = DataType.NVARCHAR, length = 30)
		public String name;
		@DbVersion
		public Long rowVer;
		@DbChildren
		public List<Part> parts = new ArrayList<>();

		public Product() {
		}

		Product(final int id, final String name) {
			this.id = id;
			this.name = name;
		}
	}

	@DbTable("JC_VER_PART")
	@DbForeignKey(name = "FK_JC_VER_PART", properties = "productId", references = Product.class)
	public static class Part {
		@DbId
		public int id;
		public Integer productId;
		@DbColumn(length = 30)
		public String label;
		@DbVersion
		public int rowVer;

		public Part() {
		}

		Part(final int id, final String label) {
			this.id = id;
			this.label = label;
		}
	}

	Pattern NAME = Pattern.compile("([A-Z_]+)@");

	DataSource dataSource();

	private SqlappJdbcClient versioned() throws SQLException {
		final Catalog catalog;
		try (Connection connection = dataSource().getConnection()) {
			final DatabaseMetaData metadata = connection.getMetaData();
			catalog = (Catalog) SchemaDeclaration.builder().declare(Product.class, Part.class)
					.database(metadata.getDatabaseProductName(), metadata.getDatabaseMajorVersion(),
							metadata.getDatabaseMinorVersion())
					.nameCase(SchemaDeclaration.NameCase.UPPER).build().compile().candidate();
		}
		final SqlappJdbcClient client = SqlappJdbcClient.builder(dataSource()).schema(catalog)
				.register(Product.class, Part.class).build();
		// Resolved before a connection of the pool is taken.
		final var registry = client.dialect().createSqlFactoryRegistry();
		try (Connection connection = dataSource().getConnection()) {
			// Some servers store unquoted names in lower case.
			try (var tables = connection.getMetaData().getTables(null, null, "%", new String[] { "TABLE" })) {
				while (tables.next()) {
					if ("JC_VER_PART".equalsIgnoreCase(tables.getString("TABLE_NAME"))) {
						return client;
					}
				}
			}
			try (Statement statement = connection.createStatement()) {
				for (final Table table : catalog.getSchemas().get(0).getTables()) {
					for (final SqlOperation operation : registry.createSql(table, SqlType.CREATE)) {
						statement.execute(operation.getSqlText());
					}
				}
			}
			if (!connection.getAutoCommit()) {
				connection.commit();
			}
		}
		return client;
	}

	/** Quotes every name that ends with an at sign. */
	private static String sql(final SqlappJdbcClient client, final String text) {
		return NAME.matcher(text).replaceAll(m -> Matcher.quoteReplacement(client.dialect().quote(m.group(1))));
	}

	private static SqlStatement rename(final SqlappJdbcClient client, final int from, final int to, final String name) {
		return client
				.sql(sql(client,
						"UPDATE JC_VER_PRODUCT@ SET NAME@ = /*name*/'x' WHERE ID@ BETWEEN /*from*/0 AND /*to*/0"))
				.param("name", name).param("from", from).param("to", to);
	}

	/** Another transaction's change of one product. */
	private static void change(final SqlappJdbcClient client, final int id) {
		assertEquals(1,
				client.sql(sql(client, "UPDATE JC_VER_PRODUCT@ SET ROW_VER@ = ROW_VER@ + 1 WHERE ID@ = /*id*/0"))
						.param("id", id).update());
	}

	private static String products(final SqlappJdbcClient client, final int from, final int to) {
		return client
				.sql(sql(client,
						"SELECT NAME@, ROW_VER@ FROM JC_VER_PRODUCT@"
								+ " WHERE ID@ BETWEEN /*from*/0 AND /*to*/0 ORDER BY ID@"))
				.param("from", from).param("to", to).query((row, number) -> row.getString(1) + ":" + row.getLong(2))
				.list().toString();
	}

	private static String parts(final SqlappJdbcClient client, final int product) {
		return client
				.sql(sql(client, "SELECT LABEL@, ROW_VER@ FROM JC_VER_PART@ WHERE PRODUCT_ID@ = /*id*/0 ORDER BY ID@"))
				.param("id", product).query((row, number) -> row.getString(1) + ":" + row.getInt(2)).list().toString();
	}

	private static List<Product> range(final int from, final int count) {
		return IntStream.range(from, from + count).mapToObj(i -> new Product(i, "p" + i)).toList();
	}

	@Test
	default void sqlUpdateReturnsTheAffectedRows() throws SQLException {
		final SqlappJdbcClient client = versioned();
		client.batchInsert(range(100, 3));
		assertEquals(2, rename(client, 100, 101, "名前").update());
		assertEquals("[名前:0, 名前:0, p102:0]", products(client, 100, 199));
		assertEquals(0, rename(client, 190, 199, "none").update());
		final WriteException e = assertThrows(WriteException.class, () -> client
				.sql(sql(client, "INSERT INTO JC_VER_PRODUCT@ (ID@, NAME@, ROW_VER@) VALUES (/*id*/0, 'dup', 0)"))
				.param("id", 100).update());
		assertEquals(WriteException.Reason.EXECUTION_FAILED, e.getReason());
		assertEquals(3, client.sql(sql(client, "DELETE FROM JC_VER_PRODUCT@ WHERE ID@ BETWEEN /*a*/0 AND /*b*/0"))
				.param("a", 100).param("b", 199).update());
	}

	@Test
	default void transactionsCommitOrRollBackEveryOperation() throws SQLException {
		final SqlappJdbcClient client = versioned();
		final Product product = new Product(200, "a");
		client.useTransaction(tx -> {
			tx.insert(product);
			rename(tx, 200, 200, "b").update();
			final Product tree = new Product(201, "tree");
			tree.parts.add(new Part(2010, "part"));
			tx.insertTree(tree);
			assertEquals("[b:0, tree:0]", products(tx, 200, 299));
		});
		assertEquals("[b:0, tree:0]", products(client, 200, 299));
		assertEquals("[part:0]", parts(client, 201));
		final IllegalStateException failure = new IllegalStateException("business rule");
		assertSame(failure, assertThrows(IllegalStateException.class, () -> client.useTransaction(tx -> {
			tx.insert(new Product(202, "c"));
			rename(tx, 200, 299, "x").update();
			throw failure;
		})));
		assertThrows(WriteException.class, () -> client.useTransaction(tx -> {
			rename(tx, 201, 201, "x").update();
			assertThrows(WriteException.class, () -> tx.insert(new Product(200, "duplicate")));
		}));
		assertEquals("[b:0, tree:0]", products(client, 200, 299));
	}

	/** Not registered: the column names come from its annotations. */
	public record ProductView(@DbColumn("ID") int number, @DbColumn("NAME") String title, @DbTransient int visits) {
	}

	@Test
	default void entitiesAreReadByKeyAndByQuery() throws SQLException {
		final SqlappJdbcClient client = versioned();
		client.batchInsert(List.of(new Product(600, "名前"), new Product(601, null)));
		final Product found = client.find(Product.class, 600).orElseThrow();
		assertEquals("600 名前 0", found.id + " " + found.name + " " + found.rowVer);
		assertEquals(0, found.parts.size());
		found.name = "b";
		client.update(found);
		client.useTransaction(tx -> assertEquals("b", tx.find(Product.class, 600L).orElseThrow().name));
		assertEquals(null, client.find(Product.class, 601).orElseThrow().name);
		assertTrue(client.find(Product.class, 699).isEmpty());
		final SqlStatement all = client
				.sql(sql(client, "SELECT * FROM JC_VER_PRODUCT@ WHERE ID@ BETWEEN 600 AND 699 ORDER BY ID@"));
		assertEquals(1L, all.query(Product.class).list().get(0).rowVer);
		assertEquals(List.of(new ProductView(600, "b", 0), new ProductView(601, null, 0)),
				all.query(ProductView.class).list());
	}

	private static void conflict(final org.junit.jupiter.api.function.Executable write) {
		final WriteException e = assertThrows(WriteException.class, write);
		assertEquals(WriteException.Reason.VERSION_CONFLICT, e.getReason(), e.getMessage());
	}

	@Test
	default void versionsAreCheckedByUpdateAndDelete() throws SQLException {
		final SqlappJdbcClient client = versioned();
		final Product product = new Product(300, "a");
		client.insert(product);
		product.name = "b";
		client.update(product);
		product.name = "c";
		client.updateColumns(product, "name");
		assertEquals(2L, product.rowVer);
		assertEquals("[c:2]", products(client, 300, 300));
		change(client, 300);
		conflict(() -> client.update(product));
		conflict(() -> client.delete(product));
		assertEquals(2L, product.rowVer);
		product.rowVer = 3L;
		client.delete(product);
		assertEquals("[]", products(client, 300, 300));
		conflict(() -> client.update(product));
	}

	@Test
	default void batchesReportTheCountOfEveryVersionedInput() throws SQLException {
		final SqlappJdbcClient client = versioned();
		final List<Product> products = range(400, 12);
		final WriteOptions five = WriteOptions.defaults().batchSize(5);
		client.batchInsert(products, five);
		products.forEach(p -> p.name = "u");
		client.batchUpdate(products, five);
		assertEquals(12, products.stream().filter(p -> p.rowVer == 1L).count());
		change(client, 407);
		conflict(() -> client.batchUpdate(products, five));
		conflict(() -> client.batchDelete(products, five));
		assertEquals(12, products.stream().filter(p -> p.rowVer == 1L).count());
		assertEquals("[u:1, u:2, u:1]", products(client, 406, 408));
		products.get(7).rowVer = 2L;
		client.batchDelete(products, five);
		assertEquals("[]", products(client, 400, 499));
	}

	@Test
	default void treesCheckTheVersionOfEveryRow() throws SQLException {
		final SqlappJdbcClient client = versioned();
		final List<Product> roots = range(500, 3);
		for (final Product root : roots) {
			root.parts.add(new Part(root.id * 10, "a"));
			root.parts.add(new Part(root.id * 10 + 1, "b"));
		}
		client.batchInsertTree(roots);
		final WriteOptions two = WriteOptions.defaults().batchSize(2);
		final String rootSql = sql(client, "SELECT * FROM JC_VER_PRODUCT@ WHERE ID@ BETWEEN 500 AND 599 ORDER BY ID@");
		client.execute(Product.class, two, session -> {
			session.select(Product.class, rootSql, Map.of());
			session.select(Part.class);
			while (session.next(Product.class)) {
				final Product root = session.getEntity(Product.class);
				root.name = "u";
				session.update(root);
				while (session.next(Part.class)) {
					final Part part = session.getEntity(Part.class);
					if (part.label.equals("a")) {
						part.label = "a2";
						session.update(part);
					} else {
						session.delete(part);
					}
				}
				session.newEntity(root, () -> new Part(root.id * 10 + 2, "new"));
			}
		});
		assertEquals("[u:1, u:1, u:1]", products(client, 500, 599));
		assertEquals("[a2:1, new:0]", parts(client, 502));
		final TreeWriteException e = assertThrows(TreeWriteException.class, () -> client.useTransaction(tx -> {
			tx.execute(Product.class, two, session -> {
				session.select(Product.class, rootSql, Map.of());
				session.select(Part.class);
				while (session.next(Product.class)) {
					while (session.next(Part.class)) {
						final Part part = session.getEntity(Part.class);
						session.update(part);
						if (part.id == 5000) {
							tx.sql(sql(tx, "UPDATE JC_VER_PART@ SET ROW_VER@ = 9 WHERE ID@ = 5000")).update();
						}
					}
				}
			});
		}));
		assertEquals(WriteException.Reason.VERSION_CONFLICT, e.getReason(), e.getMessage());
		assertEquals("[a2:1, new:0]", parts(client, 500));
	}
}
