/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.tidb;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigInteger;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.test.CountingJdbc;
import dev.sqlapp.data.db.dialect.test.DataTypeServerAssertions;
import dev.sqlapp.data.db.dialect.test.MySqlIndexAuditAssertions;
import dev.sqlapp.data.db.dialect.tidb.TiDB;
import dev.sqlapp.data.db.dialect.tidb.TiDb75;
import dev.sqlapp.data.db.dialect.tidb.TiDb76;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.jdbc.bulk.BulkInsertMethod;
import dev.sqlapp.jdbc.bulk.BulkInsertResolver;
import dev.sqlapp.jdbc.bulk.BulkOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertResolver;

/**
 * TiDB compatibility in disposable unistore or distributed fixtures.
 */
class TiDbCompatibilityTest {
	private static String database;

	@BeforeAll
	static void start() throws Exception {
		database = TiDbTestServer.createDatabase("sqlapp_tidb_");
	}

	@AfterAll
	static void stop() throws Exception {
		TiDbTestServer.dropDatabase(database);
	}

	private Connection connect() throws SQLException {
		return TiDbTestServer.connect(database, null);
	}

	private Dialect dialect(final Connection connection) {
		return assertInstanceOf(TiDb75.class, DialectResolver.getInstance().getDialect(connection));
	}

	private String name() {
		return "ti_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
	}

	private Table table(final String name) {
		var table = new Table(name);
		table.getColumns().add("Id", c -> c.setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add("value", c -> c.setDataType(DataType.VARCHAR).setLength(200));
		table.getColumns().add("payload", c -> c.setDataType(DataType.VARBINARY).setLength(20));
		table.setPrimaryKey("PRIMARY", table.getColumns().get("Id"));
		return table;
	}

	private void execute(final Connection connection, final Dialect dialect, final Object object) throws Exception {
		try (var statement = connection.createStatement()) {
			for (var sql : dialect.createSqlFactoryRegistry().createSql(object, SqlType.CREATE)) {
				try {
					statement.execute(sql.getSqlText());
				} catch (java.sql.SQLException e) {
					throw new AssertionError(e.getMessage() + "\n" + sql.getSqlText(), e);
				}
			}
		}
	}

	private long count(final Connection connection, final Dialect dialect, final String name) throws Exception {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT COUNT(*) FROM " + dialect.quote(name))) {
			assertTrue(rows.next());
			return rows.getLong(1);
		}
	}

	private Schema readSchema(final Connection connection, final Dialect dialect) {
		var reader = dialect.getCatalogReader().getSchemaReader();
		reader.setSchemaName(database);
		return reader.getAllFull(connection).stream().filter(s -> database.equalsIgnoreCase(s.getName()))
				.findFirst().orElseThrow();
	}

	@Test
	void identifiesTiDbWithoutQueriesOrTransactionChanges() throws Exception {
		try (var connection = connect()) {
			var metadata = connection.getMetaData();
			assertEquals("MySQL", metadata.getDatabaseProductName());
			System.out.println("JDBC product version: " + metadata.getDatabaseProductVersion());
			assertTrue(metadata.getDatabaseProductVersion().contains("-TiDB-v"));
			var queries = new AtomicInteger();
			var counted = CountingJdbc.wrap(connection, sql -> true, queries);
			var countedMetadata = (java.sql.DatabaseMetaData) java.lang.reflect.Proxy.newProxyInstance(
					java.sql.DatabaseMetaData.class.getClassLoader(), new Class<?>[] { java.sql.DatabaseMetaData.class },
					(p, m, a) -> {
						if (m.getName().equals("getConnection"))
							return counted;
						try {
							return m.invoke(metadata, a);
						} catch (java.lang.reflect.InvocationTargetException e) {
							throw e.getCause();
						}
					});
			connection.setAutoCommit(false);
			try {
				assertInstanceOf(TiDb75.class,
						DialectResolver.getInstance().getDialect(countedMetadata, java.util.Map.of()));
				assertEquals(0, queries.get(), "Identification must not query TiDB");
				assertFalse(connection.getAutoCommit());
			} finally {
				connection.rollback();
				connection.setAutoCommit(true);
			}
		}
	}

	@Test
	void roundTripsTypesThroughMetadataAndGeneratedDdl() throws Exception {
		try (var connection = connect()) {
			DataTypeServerAssertions.verify(connection, dialect(connection), "TINYINT", "SMALLINT", "MEDIUMINT",
					"INT", "BIGINT", "TINYINT UNSIGNED", "INT UNSIGNED", "BIGINT UNSIGNED", "DECIMAL(12,3)",
					"FLOAT", "DOUBLE", "BIT(3)", "CHAR(10)", "VARCHAR(12)", "BINARY(4)", "VARBINARY(12)",
					"TINYTEXT", "TEXT", "MEDIUMTEXT", "LONGTEXT", "TINYBLOB", "BLOB", "MEDIUMBLOB", "LONGBLOB",
					"DATE", "TIME(3)", "DATETIME(6)", "TIMESTAMP(6)", "YEAR", "JSON", "ENUM('a','b')",
					"SET('x','y')");
		}
	}

	@Test
	void readsIndexesPerTable() throws Exception {
		try (var connection = connect()) {
			MySqlIndexAuditAssertions.verify(connection);
		}
	}

	@Test
	void readsTheWholeCatalog() throws Exception {
		try (var connection = connect()) {
			var catalogs = dialect(connection).getCatalogReader().getAllFull(connection);
			assertFalse(catalogs.isEmpty());
			var catalog = catalogs.getFirst();
			assertNotNull(catalog.getSchemas().get(database), catalog.getSchemas().toString());
			assertFalse(catalog.getSettings().isEmpty(), "GLOBAL_VARIABLES");
		}
	}

	@Test
	void recreatesTablesConstraintsIndexesAndViewFromSchemaMetadata() throws Exception {
		try (var connection = connect()) {
			var dialect = dialect(connection);
			String parent = name(), child = parent + "_c", view = parent + "_v", random = parent + "_r",
					sharded = parent + "_s";
			String parentCopy = parent + "_pr", childCopy = parent + "_cr", randomCopy = parent + "_rr",
					shardedCopy = parent + "_sr";
			try (var statement = connection.createStatement()) {
				try {
					statement.execute("CREATE TABLE " + parent
							+ " (id INT NOT NULL AUTO_INCREMENT PRIMARY KEY, code VARCHAR(30) NOT NULL"
							+ " COMMENT 'business code', amount DECIMAL(10,2) DEFAULT 0.00,"
							+ " created DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6), token VARCHAR(36) DEFAULT (UUID()),"
							+ " upper_code VARCHAR(30) AS (UPPER(code)) VIRTUAL,"
							+ " CONSTRAINT uq_code UNIQUE (code), CONSTRAINT ck_amount CHECK (amount >= 0),"
							+ " INDEX ix_code_prefix (code(5)), INDEX ix_expression ((LOWER(code))),"
							+ " INDEX ix_hidden (amount) INVISIBLE) COMMENT='parent table'");
					statement.execute("CREATE TABLE " + child + " (id INT, k VARCHAR(10), parent_id INT NOT NULL,"
							+ " PRIMARY KEY (id, k) NONCLUSTERED, CONSTRAINT fk_parent FOREIGN KEY (parent_id)"
							+ " REFERENCES " + parent + " (id) ON DELETE CASCADE)");
					statement.execute("CREATE TABLE " + random + " (id BIGINT AUTO_RANDOM(4, 40) PRIMARY KEY,"
							+ " v INT COMMENT 'value')");
					// TiDB 7.5 allows the CHECK name of the parent again, and must still find the table;
					// later releases require names unique in the schema, as MySQL does.
					final String shardedCheckName = dialect instanceof TiDb76 ? "ck_v" : "ck_amount";
					statement.execute("CREATE TABLE " + sharded + " (id INT, v INT, CONSTRAINT " + shardedCheckName
							+ " CHECK (v >= 0)) SHARD_ROW_ID_BITS = 3");
					statement.execute("CREATE VIEW " + view + " AS SELECT id, code FROM " + parent);

					var schema = readSchema(connection, dialect);
					assertTrue(schema.getFunctions().isEmpty() && schema.getTriggers().isEmpty());
					var read = schema.getTables().get(parent);
					assertNotNull(read, parent);
					assertEquals("parent table", read.getRemarks());
					assertEquals("business code", read.getColumns().get("code").getRemarks());
					assertTrue(read.getColumns().get("id").isIdentity(), "AUTO_INCREMENT");
					var pk = assertInstanceOf(UniqueConstraint.class, read.getConstraints().get("PRIMARY"));
					assertEquals("CLUSTERED", pk.getSpecifics().get(TiDB.CLUSTERED));
					assertInstanceOf(UniqueConstraint.class, read.getConstraints().get("uq_code"));
					var check = assertInstanceOf(CheckConstraint.class, read.getConstraints().get("ck_amount"));
					assertTrue(check.getExpression().contains("amount"), check.getExpression());
					var expression = read.getIndexes().get("ix_expression");
					assertNotNull(expression, read.getIndexes().toString());
					assertTrue(expression.getColumns().getFirst().getName().toLowerCase().contains("lower"),
							expression.getColumns().toString());
					assertFalse(read.getIndexes().get("ix_hidden").isEnabled(), "INVISIBLE index");
					assertEquals(5L, read.getIndexes().get("ix_code_prefix").getColumns().getFirst().getLength());
					var childRead = schema.getTables().get(child);
					assertEquals("NONCLUSTERED",
							childRead.getConstraints().getPrimaryKeyConstraint().getSpecifics().get(TiDB.CLUSTERED));
					var fk = assertInstanceOf(ForeignKeyConstraint.class, childRead.getConstraints().get("fk_parent"));
					assertEquals(parent, fk.getRelatedTableName());
					var randomRead = schema.getTables().get(random);
					assertEquals("4, 40", randomRead.getColumns().get("id").getSpecifics().get(TiDB.AUTO_RANDOM));
					assertEquals("3", schema.getTables().get(sharded).getSpecifics().get(TiDB.SHARD_ROW_ID_BITS));
					var shardedCheck = assertInstanceOf(CheckConstraint.class,
							schema.getTables().get(sharded).getConstraints().get(shardedCheckName));
					assertTrue(shardedCheck.getExpression().contains("v"), shardedCheck.getExpression());
					assertFalse(shardedCheck.getExpression().contains("amount"), shardedCheck.getExpression());
					assertFalse(check.getExpression().contains("`v`"), check.getExpression());
					assertNotNull(schema.getViews().get(view), view);

					var parentRecreated = read.clone().setName(parentCopy);
					parentRecreated.getConstraints().stream().forEach(c -> {
						if (!"PRIMARY".equals(c.getName()))
							c.setName(c.getName() + "_r");
					});
					parentRecreated.getIndexes().forEach(i -> i.setName(i.getName() + "_r"));
					execute(connection, dialect, parentRecreated);
					var childRecreated = childRead.clone().setName(childCopy);
					var recreatedFk = (ForeignKeyConstraint) childRecreated.getConstraints().get("fk_parent");
					recreatedFk.setName("fk_parent_r");
					recreatedFk.setRelatedTableName(parentCopy);
					execute(connection, dialect, childRecreated);
					execute(connection, dialect, randomRead.clone().setName(randomCopy));
					var shardedRecreated = schema.getTables().get(sharded).clone().setName(shardedCopy);
					shardedRecreated.getConstraints().stream().filter(CheckConstraint.class::isInstance)
							.forEach(c -> c.setName(c.getName() + "_sr"));
					execute(connection, dialect, shardedRecreated);
					statement.execute("DROP VIEW " + view);
					execute(connection, dialect, schema.getViews().get(view));

					var reread = readSchema(connection, dialect);
					var copy = reread.getTables().get(parentCopy);
					assertNotNull(copy);
					assertEquals(read.getColumns().size(), copy.getColumns().size());
					assertEquals("upper(`code`)", copy.getColumns().get("upper_code").getFormula());
					assertNotNull(copy.getConstraints().get("ck_amount_r"), copy.getConstraints().toString());
					assertNotNull(copy.getConstraints().get("uq_code_r"), copy.getConstraints().toString());
					assertEquals(read.getIndexes().size(), copy.getIndexes().size(), copy.getIndexes().toString());
					assertFalse(copy.getIndexes().get("ix_hidden_r").isEnabled());
					assertEquals("NONCLUSTERED", reread.getTables().get(childCopy).getConstraints()
							.getPrimaryKeyConstraint().getSpecifics().get(TiDB.CLUSTERED));
					assertNotNull(reread.getTables().get(childCopy).getConstraints().get("fk_parent_r"));
					assertEquals("4, 40",
							reread.getTables().get(randomCopy).getColumns().get("id").getSpecifics().get(TiDB.AUTO_RANDOM));
					assertEquals("3", reread.getTables().get(shardedCopy).getSpecifics().get(TiDB.SHARD_ROW_ID_BITS));

					statement.executeUpdate("INSERT INTO " + parentCopy + " (code, amount) VALUES ('A', 1)");
					try (var rows = statement.executeQuery("SELECT token FROM " + parentCopy)) {
						assertTrue(rows.next());
						assertEquals(36, rows.getString(1).length(), "DEFAULT (UUID())");
					}
					assertThrows(SQLException.class,
							() -> statement.executeUpdate(
									"INSERT INTO " + parentCopy + " (code, amount) VALUES ('B', -1)"),
							"Recreated CHECK must be enforced");
					assertThrows(SQLException.class,
							() -> statement.executeUpdate(
									"INSERT INTO " + parentCopy + " (code, amount) VALUES ('A', 2)"),
							"Recreated UNIQUE must be enforced");
					assertThrows(SQLException.class,
							() -> statement.executeUpdate("INSERT INTO " + childCopy + " VALUES (1, 'k', 999)"),
							"Recreated FOREIGN KEY must be enforced");
					statement.executeUpdate("INSERT INTO " + randomCopy + " (v) VALUES (1)");
					assertEquals(1, count(connection, dialect, randomCopy), "AUTO_RANDOM generates the key");
					statement.executeUpdate("INSERT INTO " + parent + " (code) VALUES ('view')");
					try (var rows = statement.executeQuery("SELECT code FROM " + view)) {
						assertTrue(rows.next());
						assertEquals("view", rows.getString(1));
					}
				} finally {
					statement.execute("DROP VIEW IF EXISTS " + view);
					for (var table : new String[] { childCopy, parentCopy, randomCopy, shardedCopy, child, parent,
							random, sharded }) {
						statement.execute("DROP TABLE IF EXISTS " + table);
					}
				}
			}
		}
	}

	@Test
	void recreatesSequencesAndAltersThem() throws Exception {
		try (var connection = connect()) {
			var dialect = dialect(connection);
			String sequence = name(), copy = sequence + "_r";
			try (var statement = connection.createStatement()) {
				try {
					statement.execute("CREATE SEQUENCE " + sequence
							+ " START WITH 10 INCREMENT BY 5 MINVALUE 1 MAXVALUE 100000 CACHE 20 CYCLE COMMENT 'seq'");
					var read = readSchema(connection, dialect).getSequences().get(sequence);
					assertNotNull(read);
					assertEquals(BigInteger.TEN, read.getStartValue());
					assertEquals(BigInteger.valueOf(5), read.getIncrementBy());
					assertEquals(BigInteger.valueOf(100000), read.getMaxValue());
					assertEquals(20, read.getCacheSize());
					assertTrue(read.isCycle());
					assertEquals("seq", read.getRemarks());
					var recreated = read.clone();
					recreated.setName(copy);
					recreated.setCacheSize(0);
					execute(connection, dialect, recreated);
					var reread = readSchema(connection, dialect).getSequences().get(copy);
					assertEquals(0, reread.getCacheSize(), "NOCACHE");
					assertEquals(read.getMaxValue(), reread.getMaxValue());
					try (var rows = statement.executeQuery("SELECT NEXT VALUE FOR " + copy)) {
						assertTrue(rows.next());
						assertEquals(10, rows.getLong(1));
					}
					var altered = reread.clone();
					altered.setIncrementBy(BigInteger.valueOf(7));
					altered.setLastValue(BigInteger.valueOf(500));
					var difference = reread.diff(altered);
					try (var alter = connection.createStatement()) {
						for (var sql : dialect.createSqlFactoryRegistry().createSql(difference)) {
							alter.execute(sql.getSqlText());
						}
					}
					try (var rows = statement.executeQuery("SELECT NEXT VALUE FOR " + copy)) {
						assertTrue(rows.next());
						assertTrue(rows.getLong(1) >= 500, "Restarted at or above 500: " + rows.getLong(1));
					}
					assertEquals(BigInteger.valueOf(7),
							readSchema(connection, dialect).getSequences().get(copy).getIncrementBy());
				} finally {
					statement.execute("DROP SEQUENCE IF EXISTS " + sequence);
					statement.execute("DROP SEQUENCE IF EXISTS " + copy);
				}
			}
		}
	}

	@Test
	void bulkInsertPreservesEscapesNullEmptyAndBinary() throws Exception {
		try (var connection = connect()) {
			var dialect = dialect(connection);
			var table = table(name());
			execute(connection, dialect, table);
			try {
				table.getRows().add(r -> {
					r.put("Id", 1);
					r.put("value", "comma,\"quote\"\nline\t日本語\\path");
					r.put("payload", new byte[] { 0, (byte) 255 });
				});
				table.getRows().add(r -> {
					r.put("Id", 2);
					r.put("value", null);
				});
				table.getRows().add(r -> {
					r.put("Id", 3);
					r.put("value", "");
				});
				assertEquals(3, BulkInsertResolver.resolve(dialect, BulkInsertMethod.NATIVE).execute(connection, table,
						BulkOption.defaults()));
				try (var statement = connection.createStatement();
						var rows = statement
								.executeQuery("SELECT * FROM " + dialect.quote(table.getName()) + " ORDER BY `Id`")) {
					assertTrue(rows.next());
					assertEquals("comma,\"quote\"\nline\t日本語\\path", rows.getString("value"));
					assertArrayEquals(new byte[] { 0, (byte) 255 }, rows.getBytes("payload"));
					assertTrue(rows.next());
					assertNull(rows.getString("value"));
					assertNull(rows.getBytes("payload"));
					assertTrue(rows.next());
					assertEquals("", rows.getString("value"));
					assertFalse(rows.next());
				}
			} finally {
				try (var statement = connection.createStatement()) {
					statement.execute("DROP TABLE IF EXISTS " + dialect.quote(table.getName()));
				}
			}
		}
	}

	@Test
	void bulkUpsertInsideAndOutsideCallerTransaction() throws Exception {
		try (var connection = connect()) {
			var dialect = dialect(connection);
			var table = table(name());
			execute(connection, dialect, table);
			try {
				try (var statement = connection.createStatement()) {
					statement.executeUpdate(
							"INSERT INTO " + dialect.quote(table.getName()) + " (`Id`, `value`) VALUES (1, 'old')");
				}
				table.getRows().add(r -> {
					r.put("Id", 1);
					r.put("value", "updated");
				});
				table.getRows().add(r -> {
					r.put("Id", 2);
					r.put("value", "new");
				});
				connection.setAutoCommit(false);
				BulkUpsertResolver.resolve(dialect).execute(connection, table, BulkUpsertOption.defaults());
				assertFalse(connection.getAutoCommit());
				assertEquals(2, count(connection, dialect, table.getName()));
				connection.rollback();
				assertEquals(1, count(connection, dialect, table.getName()), "Upsert joins the caller transaction");
				connection.setAutoCommit(true);
				BulkUpsertResolver.resolve(dialect).execute(connection, table, BulkUpsertOption.defaults());
				try (var observer = connect();
						var statement = observer.createStatement();
						var rows = statement.executeQuery(
								"SELECT `Id`, `value` FROM " + dialect.quote(table.getName()) + " ORDER BY `Id`")) {
					assertTrue(rows.next());
					assertEquals("updated", rows.getString(2));
					assertTrue(rows.next());
					assertEquals("new", rows.getString(2));
					assertFalse(rows.next());
				}
			} finally {
				connection.setAutoCommit(true);
				try (var statement = connection.createStatement()) {
					statement.execute("DROP TABLE IF EXISTS " + dialect.quote(table.getName()));
				}
			}
		}
	}

	@Test
	void transactionalNativeLoadIsRejectedAndAutoFailureRollsBack() throws Exception {
		try (var connection = connect()) {
			var dialect = dialect(connection);
			var table = table(name());
			execute(connection, dialect, table);
			try {
				table.getRows().add(row -> row.put("Id", 1));
				table.getRows().add(row -> row.put("Id", 1));
				assertThrows(SQLException.class, () -> BulkInsertResolver.resolve(dialect, BulkInsertMethod.NATIVE)
						.execute(connection, table, BulkOption.builder().useTransaction(true)
								.insertMethod(BulkInsertMethod.NATIVE).build()));
				assertEquals(0, count(connection, dialect, table.getName()));
				assertThrows(SQLException.class, () -> BulkInsertResolver.resolve(dialect)
						.execute(connection, table, BulkOption.builder().useTransaction(true).build()));
				assertTrue(connection.getAutoCommit());
				assertEquals(0, count(connection, dialect, table.getName()));
				table.getRows().clear();
				table.getRows().add(row -> row.put("Id", 2));
				assertEquals(1, BulkInsertResolver.resolve(dialect).execute(connection, table,
						BulkOption.builder().useTransaction(true).build()));
			} finally {
				try (var statement = connection.createStatement()) {
					statement.execute("DROP TABLE " + dialect.quote(table.getName()));
				}
			}
		}
	}

	@Test
	void failedUpsertPreservesCallerWorkAndCleansItsStage() throws Exception {
		try (var connection = connect()) {
			var dialect = dialect(connection);
			var table = table(name());
			execute(connection, dialect, table);
			try (var statement = connection.createStatement()) {
				statement.execute("ALTER TABLE " + dialect.quote(table.getName()) + " ADD CONSTRAINT good CHECK (`Id` > 0)");
				connection.setAutoCommit(false);
				statement.executeUpdate("INSERT INTO " + dialect.quote(table.getName()) + " (`Id`, `value`) VALUES (10,'pending')");
				table.getRows().add(row -> { row.put("Id", -1); row.put("value", "bad"); });
				var droppedStage = new java.util.concurrent.atomic.AtomicReference<String>();
				var counted = dev.sqlapp.data.db.dialect.test.CountingJdbc.wrap(connection, sql -> {
					if (sql.startsWith("DROP TEMPORARY TABLE ")) {
						droppedStage.set(sql.substring("DROP TEMPORARY TABLE ".length()));
					}
					return false;
				}, new java.util.concurrent.atomic.AtomicInteger());
				assertThrows(SQLException.class, () -> BulkUpsertResolver.resolve(dialect)
						.execute(counted, table, BulkUpsertOption.defaults()));
				assertNotNull(droppedStage.get(), "failed upsert must drop its temporary stage");
				assertThrows(SQLException.class, () -> statement.executeQuery("SELECT * FROM " + droppedStage.get()));
				assertFalse(connection.getAutoCommit());
				assertEquals(1, count(connection, dialect, table.getName()));
				try (var observer = connect()) {
					assertEquals(0, count(observer, dialect, table.getName()), "caller work must not be committed");
				}
				table.getRows().clear();
				table.getRows().add(row -> row.put("Id", 20));
				BulkUpsertResolver.resolve(dialect).execute(connection, table, BulkUpsertOption.defaults());
				assertEquals(2, count(connection, dialect, table.getName()));
				connection.rollback();
				assertEquals(0, count(connection, dialect, table.getName()));
			} finally {
				connection.rollback();
				connection.setAutoCommit(true);
				try (var statement = connection.createStatement()) {
					statement.execute("DROP TABLE " + dialect.quote(table.getName()));
				}
			}
		}
	}

	@Test
	void nativeLoadingRefusesForeignKeyTargetsBeforeWritingRows() throws Exception {
		try (var connection = connect(); var statement = connection.createStatement()) {
			var dialect = dialect(connection);
			String parent = name();
			var child = table(name());
			statement.execute("CREATE TABLE " + dialect.quote(parent) + " (`Id` INT PRIMARY KEY)");
			execute(connection, dialect, child);
			try {
				statement.execute("ALTER TABLE " + dialect.quote(child.getName()) + " ADD FOREIGN KEY (`Id`) REFERENCES "
						+ dialect.quote(parent) + " (`Id`)");
				child.getRows().add(row -> row.put("Id", 123));
				SQLException failure = assertThrows(SQLException.class,
						() -> BulkInsertResolver.resolve(dialect, BulkInsertMethod.NATIVE).execute(connection, child,
								BulkOption.builder().insertMethod(BulkInsertMethod.NATIVE).build()));
				assertTrue(failure.getMessage().contains("does not enforce foreign key"));
				assertEquals(0, count(connection, dialect, child.getName()));
				assertTrue(connection.getAutoCommit());
			} finally {
				statement.execute("DROP TABLE " + dialect.quote(child.getName()));
				statement.execute("DROP TABLE " + dialect.quote(parent));
			}
		}
	}

	@Test
	void serverIgnoresDefinitionsThatGenerationRejects() throws Exception {
		// Records why generation rejects FULLTEXT, HASH and DESC: TiDB accepts them silently.
		try (var connection = connect(); var statement = connection.createStatement()) {
			String table = name();
			try {
				statement.execute("CREATE TABLE " + table + " (id INT PRIMARY KEY, t TEXT, k INT,"
						+ " FULLTEXT KEY fx (t), KEY hx (k) USING HASH, KEY dx (k DESC))");
				try (var rows = statement.executeQuery("SELECT INDEX_NAME, INDEX_TYPE, COLLATION"
						+ " FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = '"
						+ table + "' AND INDEX_NAME <> 'PRIMARY' ORDER BY INDEX_NAME")) {
					assertTrue(rows.next());
					assertEquals("dx", rows.getString(1));
					assertEquals("A", rows.getString(3), "DESC is ignored");
					assertTrue(rows.next());
					assertEquals("hx", rows.getString(1));
					assertEquals("BTREE", rows.getString(2), "HASH is ignored");
					assertFalse(rows.next(), "FULLTEXT is dropped");
				}
			} finally {
				statement.execute("DROP TABLE IF EXISTS " + table);
			}
		}
	}
}
