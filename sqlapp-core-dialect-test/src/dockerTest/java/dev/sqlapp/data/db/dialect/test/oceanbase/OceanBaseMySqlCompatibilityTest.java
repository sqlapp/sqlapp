/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oceanbase;

import static org.junit.jupiter.api.Assertions.*;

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
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql42;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql43;
import dev.sqlapp.data.db.dialect.test.CountingJdbc;
import dev.sqlapp.data.db.dialect.test.DataTypeServerAssertions;
import dev.sqlapp.data.db.dialect.test.MySqlIndexAuditAssertions;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.jdbc.bulk.BulkInsertMethod;
import dev.sqlapp.jdbc.bulk.BulkInsertResolver;
import dev.sqlapp.jdbc.bulk.BulkOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertResolver;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;

/**
 * OceanBase Community Edition MySQL-mode tenant in a disposable container.
 * <p>
 * The {@code mini} deployment is a single observer; distributed placement,
 * obproxy routing and Enterprise-only features are not covered.
 */
class OceanBaseMySqlCompatibilityTest {
	private static String database;

	@BeforeAll
	static void start() throws Exception {
		database = OceanBaseTestServer.createDatabase("sqlapp_ob_");
	}

	@AfterAll
	static void stop() throws Exception {
		OceanBaseTestServer.dropDatabase(database);
	}

	/** @return the MySQL Connector/J URL of the database of this class */
	protected String connectionUrl() {
		return OceanBaseTestServer.url(database, null);
	}

	/** @return a connection to the database of this class */
	protected Connection connect() throws SQLException {
		return OceanBaseTestServer.connect(database, null);
	}

	/** @return the product name the driver reports */
	protected String productName() {
		return "MySQL";
	}

	/** @return the only query identification may issue */
	protected String identificationQuery() {
		return "SHOW VARIABLES WHERE Variable_name = 'version_comment'";
	}

	private Dialect dialect(final Connection connection) throws SQLException {
		var dialect = assertInstanceOf(OceanBaseMySql42.class, DialectResolver.getInstance().getDialect(connection));
		assertEquals(OceanBaseTestServer.release43(), dialect instanceof OceanBaseMySql43, dialect.toString());
		return dialect;
	}

	private String name() {
		return "ob_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
	}

	private Table table(final String name) {
		var table = new Table(name);
		table.getColumns().add("Id", c -> c.setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add("value", c -> c.setDataType(DataType.VARCHAR).setLength(200));
		table.getColumns().add("payload", c -> c.setDataType(DataType.VARBINARY).setLength(20));
		table.setPrimaryKey("pk_" + name, table.getColumns().get("Id"));
		return table;
	}

	private void create(final Connection connection, final Dialect dialect, final Table table) throws Exception {
		try (var statement = connection.createStatement()) {
			for (var sql : dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE)) {
				statement.execute(sql.getSqlText());
			}
		}
	}

	private void drop(final Connection connection, final Dialect dialect, final String name) throws Exception {
		try (var statement = connection.createStatement()) {
			statement.execute("DROP TABLE IF EXISTS " + dialect.quote(name));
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
		return reader.getAllFull(connection).stream().filter(s -> database.equalsIgnoreCase(s.getName())).findFirst()
				.orElseThrow();
	}

	@Test
	void identifiesTenantWithOneReadOnlyQueryAndNoTransactionChanges() throws Exception {
		try (var connection = connect()) {
			var metadata = connection.getMetaData();
			assertEquals(productName(), metadata.getDatabaseProductName());
			// MySQL Connector/J reports only the MySQL-compatible version, not the
			// OceanBase suffix.
			System.out.println("JDBC product version: " + metadata.getDatabaseProductVersion());
			var ordinary = DialectResolver.getInstance().getDialect(productName(), metadata.getDatabaseMajorVersion(),
					metadata.getDatabaseMinorVersion(), null);
			assertFalse(ordinary instanceof OceanBaseMySql42, "Product-name resolution must stay MySQL");
			var plain = dialect(connection);
			var table = table(name());
			create(connection, plain, table);
			try {
				connection.setAutoCommit(false);
				try (var statement = connection.createStatement()) {
					statement.executeUpdate("INSERT INTO " + plain.quote(table.getName()) + " (`Id`) VALUES (1)");
				}
				var queries = new AtomicInteger();
				var identity = new AtomicInteger();
				var counted = CountingJdbc.wrap(CountingJdbc.wrap(connection, sql -> true, queries),
						sql -> sql.equals(identificationQuery()), identity);
				// The resolver reaches the connection through DatabaseMetaData.getConnection().
				var real = connection.getMetaData();
				var countedMetadata = (java.sql.DatabaseMetaData) java.lang.reflect.Proxy.newProxyInstance(
						java.sql.DatabaseMetaData.class.getClassLoader(),
						new Class<?>[] { java.sql.DatabaseMetaData.class }, (p, m, a) -> {
							if (m.getName().equals("getConnection"))
								return counted;
							try {
								return m.invoke(real, a);
							} catch (java.lang.reflect.InvocationTargetException e) {
								throw e.getCause();
							}
						});
				assertInstanceOf(OceanBaseMySql42.class, DialectResolver.getInstance().getDialect(countedMetadata));
				assertEquals(1, queries.get(), "Identification must issue exactly one query");
				assertEquals(1, identity.get(), "Identification must only issue " + identificationQuery());
				assertFalse(connection.getAutoCommit());
				assertEquals(1, count(connection, plain, table.getName()), "Detection must not roll back");
				connection.rollback();
				assertEquals(0, count(connection, plain, table.getName()), "Detection must not commit");
			} finally {
				connection.rollback();
				connection.setAutoCommit(true);
				drop(connection, plain, table.getName());
			}
		}
	}

	@Test
	void roundTripsTypesThroughMetadataAndGeneratedDdl() throws Exception {
		try (var connection = connect()) {
			DataTypeServerAssertions.verify(connection, dialect(connection), "TINYINT", "SMALLINT", "MEDIUMINT", "INT",
					"BIGINT", "TINYINT UNSIGNED", "INT UNSIGNED", "BIGINT UNSIGNED", "DECIMAL(12,3)", "FLOAT", "DOUBLE",
					"BIT(3)", "CHAR(10)", "VARCHAR(12)", "BINARY(4)", "VARBINARY(12)", "TINYTEXT", "TEXT", "MEDIUMTEXT",
					"LONGTEXT", "TINYBLOB", "BLOB", "MEDIUMBLOB", "LONGBLOB", "DATE", "TIME(3)", "DATETIME(6)",
					"TIMESTAMP(6)", "YEAR", "JSON", "ENUM('a','b')", "SET('x','y')");
		}
	}

	@Test
	void readsIndexesPerTable() throws Exception {
		try (var connection = connect()) {
			MySqlIndexAuditAssertions.verify(connection);
		}
	}

	@Test
	void recreatesConstraintsIndexesAndViewFromSchemaMetadata() throws Exception {
		// OceanBase 4.2 has no INVISIBLE columns.
		boolean invisible = OceanBaseTestServer.release43();
		try (var connection = connect()) {
			var dialect = dialect(connection);
			String parent = name(), child = parent + "_c", view = parent + "_v";
			String parentCopy = parent + "_pr", childCopy = parent + "_cr";
			try (var statement = connection.createStatement()) {
				try {
					statement.execute("CREATE TABLE " + parent
							+ " (id INT NOT NULL AUTO_INCREMENT PRIMARY KEY, code VARCHAR(30) NOT NULL"
							+ " COMMENT 'business code', amount DECIMAL(10,2) DEFAULT 0.00,"
							+ " created DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6), secret INT"
							+ (invisible ? " INVISIBLE," : ",")
							+ " CONSTRAINT uq_code UNIQUE (code), CONSTRAINT ck_amount CHECK (amount >= 0),"
							+ " INDEX ix_amount (amount DESC), INDEX ix_code_prefix (code(5)),"
							+ " INDEX ix_expression ((amount + 1))) COMMENT='parent table'");
					statement.execute("CREATE TABLE " + child + " (id INT PRIMARY KEY, parent_id INT NOT NULL,"
							+ " CONSTRAINT fk_parent FOREIGN KEY (parent_id) REFERENCES " + parent
							+ " (id) ON DELETE CASCADE)");
					statement.execute("CREATE VIEW " + view + " AS SELECT id, code FROM " + parent);

					var schema = readSchema(connection, dialect);
					var read = schema.getTables().get(parent);
					assertNotNull(read, parent);
					assertEquals("parent table", read.getRemarks());
					assertEquals("business code", read.getColumns().get("code").getRemarks());
					assertTrue(read.getColumns().get("id").isIdentity(), "AUTO_INCREMENT");
					assertEquals(invisible, read.getColumns().get("secret").isHidden(), "INVISIBLE");
					assertInstanceOf(UniqueConstraint.class, read.getConstraints().get("PRIMARY"));
					assertInstanceOf(UniqueConstraint.class, read.getConstraints().get("uq_code"));
					var check = assertInstanceOf(CheckConstraint.class, read.getConstraints().get("ck_amount"));
					assertTrue(check.getExpression().contains("amount"), check.getExpression());
					var expression = read.getIndexes().get("ix_expression");
					assertNotNull(expression, read.getIndexes().toString());
					assertEquals(1, expression.getColumns().size());
					assertTrue(expression.getColumns().getFirst().getName().contains("amount"),
							"Expression key part, not the hidden SYS_NC column: " + expression.getColumns());
					assertEquals(5L,
							read.getIndexes().get("ix_code_prefix").getColumns().getFirst().getLength().longValue());
					var fk = assertInstanceOf(ForeignKeyConstraint.class,
							schema.getTables().get(child).getConstraints().get("fk_parent"));
					assertEquals(parent, fk.getRelatedTableName());
					assertNotNull(schema.getViews().get(view), view);

					var parentRecreated = read.clone().setName(parentCopy);
					parentRecreated.getConstraints().stream().forEach(c -> {
						if (!"PRIMARY".equals(c.getName()))
							c.setName(c.getName() + "_r");
					});
					parentRecreated.getIndexes().forEach(i -> i.setName(i.getName() + "_r"));
					create(connection, dialect, parentRecreated);
					var childRecreated = schema.getTables().get(child).clone().setName(childCopy);
					var recreatedFk = (ForeignKeyConstraint) childRecreated.getConstraints().get("fk_parent");
					recreatedFk.setName("fk_parent_r");
					recreatedFk.setRelatedTableName(parentCopy);
					create(connection, dialect, childRecreated);
					statement.execute("DROP VIEW " + view);
					for (var sql : dialect.createSqlFactoryRegistry().createSql(schema.getViews().get(view),
							SqlType.CREATE)) {
						statement.execute(sql.getSqlText());
					}

					var reread = readSchema(connection, dialect);
					var copy = reread.getTables().get(parentCopy);
					assertNotNull(copy);
					assertEquals(read.getColumns().size(), copy.getColumns().size());
					assertEquals(invisible, copy.getColumns().get("secret").isHidden());
					assertNotNull(copy.getConstraints().get("ck_amount_r"), copy.getConstraints().toString());
					assertNotNull(copy.getConstraints().get("uq_code_r"), copy.getConstraints().toString());
					assertEquals(read.getIndexes().size(), copy.getIndexes().size(), copy.getIndexes().toString());
					assertNotNull(reread.getTables().get(childCopy).getConstraints().get("fk_parent_r"));

					statement.executeUpdate("INSERT INTO " + parentCopy + " (code, amount) VALUES ('A', 1)");
					assertThrows(SQLException.class,
							() -> statement
									.executeUpdate("INSERT INTO " + parentCopy + " (code, amount) VALUES ('B', -1)"),
							"Recreated CHECK must be enforced");
					assertThrows(SQLException.class,
							() -> statement
									.executeUpdate("INSERT INTO " + parentCopy + " (code, amount) VALUES ('A', 2)"),
							"Recreated UNIQUE must be enforced");
					assertThrows(SQLException.class,
							() -> statement.executeUpdate("INSERT INTO " + childCopy + " VALUES (1, 999)"),
							"Recreated FOREIGN KEY must be enforced");
					statement.executeUpdate("INSERT INTO " + parent + " (code) VALUES ('view')");
					try (var rows = statement.executeQuery("SELECT code FROM " + view)) {
						assertTrue(rows.next());
						assertEquals("view", rows.getString(1));
					}
				} finally {
					statement.execute("DROP VIEW IF EXISTS " + view);
					statement.execute("DROP TABLE IF EXISTS " + childCopy);
					statement.execute("DROP TABLE IF EXISTS " + parentCopy);
					statement.execute("DROP TABLE IF EXISTS " + child);
					statement.execute("DROP TABLE IF EXISTS " + parent);
				}
			}
		}
	}

	@Test
	void recreatesRoutinesAndTriggersFromSchemaMetadata() throws Exception {
		try (var connection = connect()) {
			var dialect = dialect(connection);
			String table = name(), function = table + "_f", procedure = table + "_p", trigger = table + "_t";
			try (var statement = connection.createStatement()) {
				try {
					statement.execute("CREATE TABLE " + table + " (id INT PRIMARY KEY, code VARCHAR(40))");
					statement.execute("CREATE FUNCTION " + function + "(v INT) RETURNS INT DETERMINISTIC RETURN v * 2");
					statement.execute(
							"CREATE PROCEDURE " + procedure + "(IN v INT, OUT r INT) BEGIN SET r = v + 1; END");
					statement.execute("CREATE TRIGGER " + trigger + " BEFORE INSERT ON " + table
							+ " FOR EACH ROW SET NEW.code = CONCAT('t:', NEW.code)");
					var schema = readSchema(connection, dialect);
					var readFunction = schema.getFunctions().get(function);
					var readProcedure = schema.getProcedures().get(procedure);
					var readTrigger = schema.getTriggers().get(trigger);
					assertNotNull(readFunction, schema.getFunctions().toString());
					assertNotNull(readProcedure, schema.getProcedures().toString());
					assertNotNull(readTrigger, schema.getTriggers().toString());
					statement.execute("DROP TRIGGER " + trigger);
					statement.execute("DROP FUNCTION " + function);
					statement.execute("DROP PROCEDURE " + procedure);
					var registry = dialect.createSqlFactoryRegistry();
					for (var sql : registry.createSql(readFunction, SqlType.CREATE))
						statement.execute(sql.getSqlText());
					for (var sql : registry.createSql(readProcedure, SqlType.CREATE))
						statement.execute(sql.getSqlText());
					for (var sql : registry.createSql(readTrigger, SqlType.CREATE))
						statement.execute(sql.getSqlText());
					try (var rows = statement.executeQuery("SELECT " + function + "(21)")) {
						assertTrue(rows.next());
						assertEquals(42, rows.getInt(1));
					}
					try (var call = connection.prepareCall("{CALL " + procedure + "(?, ?)}")) {
						call.setInt(1, 4);
						call.registerOutParameter(2, java.sql.Types.INTEGER);
						call.execute();
						assertEquals(5, call.getInt(2));
					}
					statement.executeUpdate("INSERT INTO " + table + " VALUES (1, 'x')");
					try (var rows = statement.executeQuery("SELECT code FROM " + table)) {
						assertTrue(rows.next());
						assertEquals("t:x", rows.getString(1));
					}
				} finally {
					statement.execute("DROP TRIGGER IF EXISTS " + trigger);
					statement.execute("DROP FUNCTION IF EXISTS " + function);
					statement.execute("DROP PROCEDURE IF EXISTS " + procedure);
					statement.execute("DROP TABLE IF EXISTS " + table);
				}
			}
		}
	}

	@Test
	void bulkInsertPreservesEscapesNullEmptyAndBinary() throws Exception {
		try (var connection = connect()) {
			var dialect = dialect(connection);
			var table = table(name());
			create(connection, dialect, table);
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
				assertThrows(IllegalArgumentException.class, () -> BulkInsertResolver.resolve(dialect),
						"No native LOAD DATA path on OceanBase");
				assertEquals(3, BulkInsertResolver.resolve(dialect, BulkInsertMethod.AUTO).execute(connection, table,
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
				drop(connection, dialect, table.getName());
			}
		}
	}

	@Test
	void bulkInsertJoinsCallerTransactionAndUpsertRefusesIt() throws Exception {
		try (var connection = connect()) {
			var dialect = dialect(connection);
			var table = table(name());
			create(connection, dialect, table);
			try {
				try (var statement = connection.createStatement()) {
					statement.executeUpdate(
							"INSERT INTO " + dialect.quote(table.getName()) + " (`Id`, `value`) VALUES (1, 'old')");
				}
				connection.setAutoCommit(false);
				table.getRows().add(r -> {
					r.put("Id", 2);
					r.put("value", "inserted");
				});
				assertEquals(1, BulkInsertResolver.resolve(dialect, BulkInsertMethod.AUTO).execute(connection, table,
						BulkOption.defaults()));
				assertFalse(connection.getAutoCommit());
				assertEquals(2, count(connection, dialect, table.getName()));
				connection.rollback();
				assertEquals(1, count(connection, dialect, table.getName()));

				// DROP TEMPORARY TABLE commits on OceanBase: the staging upsert must refuse
				// a caller transaction before sending SQL, leaving the caller's work open.
				try (var statement = connection.createStatement()) {
					statement.executeUpdate(
							"INSERT INTO " + dialect.quote(table.getName()) + " (`Id`, `value`) VALUES (5, 'open')");
				}
				table.getRows().clear();
				table.getRows().add(r -> {
					r.put("Id", 1);
					r.put("value", "updated");
				});
				if (OceanBaseTestServer.release43()) {
					var refused = assertThrows(IllegalStateException.class, () -> BulkUpsertResolver.resolve(dialect)
							.execute(connection, table, BulkUpsertOption.defaults()));
					assertTrue(refused.getMessage().contains("caller-owned transaction"), refused.getMessage());
				} else {
					// OceanBase 4.2: no temporary tables, so no staging upsert at all.
					var refused = assertThrows(IllegalArgumentException.class,
							() -> BulkUpsertResolver.resolve(dialect));
					assertTrue(refused.getMessage().contains("No bulk upsert provider"), refused.getMessage());
				}
				assertFalse(connection.getAutoCommit());
				assertEquals(2, count(connection, dialect, table.getName()));
				connection.rollback();
				assertEquals(1, count(connection, dialect, table.getName()), "Refusal must not commit");
			} finally {
				connection.rollback();
				connection.setAutoCommit(true);
				drop(connection, dialect, table.getName());
			}
		}
	}

	@Test
	void temporaryTableDropCommitsOpenTransaction() throws Exception {
		// Records the server behavior that the upsert guard depends on.
		try (var connection = connect()) {
			var dialect = dialect(connection);
			var table = table(name());
			create(connection, dialect, table);
			String temporary = table.getName() + "_tmp";
			if (!OceanBaseTestServer.release43()) {
				// Why OceanBase 4.2 has neither the staging upsert nor Transform.
				try (var statement = connection.createStatement()) {
					var e = assertThrows(SQLException.class,
							() -> statement.execute("CREATE TEMPORARY TABLE " + temporary + " (id INT)"));
					assertEquals(1235, e.getErrorCode(), e.getMessage());
				} finally {
					drop(connection, dialect, table.getName());
				}
				return;
			}
			try (var statement = connection.createStatement()) {
				statement.execute("CREATE TEMPORARY TABLE " + temporary + " (id INT)");
				connection.setAutoCommit(false);
				statement.executeUpdate("INSERT INTO " + dialect.quote(table.getName()) + " (`Id`) VALUES (1)");
				statement.execute("DROP TEMPORARY TABLE " + temporary);
				connection.rollback();
				assertEquals(1, count(connection, dialect, table.getName()),
						"OceanBase commits on DROP TEMPORARY TABLE; if this changes, revisit the upsert guard");
			} finally {
				connection.rollback();
				connection.setAutoCommit(true);
				try (var statement = connection.createStatement()) {
					statement.execute("DROP TEMPORARY TABLE IF EXISTS " + temporary);
				}
				drop(connection, dialect, table.getName());
			}
		}
	}

	@Test
	void bulkUpsertCommitsOwnedTransactionAndRestoresAutocommit() throws Exception {
		try (var connection = connect()) {
			var dialect = dialect(connection);
			var table = table(name());
			create(connection, dialect, table);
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
				if (!OceanBaseTestServer.release43()) {
					assertTrue(BulkUpsertResolver.find(dialect).isEmpty());
					assertTrue(MigrationModelExecutorResolver.find(dialect).isEmpty());
					return;
				}
				BulkUpsertResolver.resolve(dialect).execute(connection, table, BulkUpsertOption.defaults());
				assertTrue(connection.getAutoCommit());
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
				drop(connection, dialect, table.getName());
			}
		}
	}

	@Test
	void recreatesGeneratedColumnsAndPartitionedTableAndRunsDml() throws Exception {
		try (var connection = connect()) {
			var dialect = dialect(connection);
			String sourceTable = name();
			String copyTable = sourceTable + "_r";
			try (var statement = connection.createStatement()) {
				try {
					statement.execute("CREATE TABLE " + sourceTable
							+ " (id INT NOT NULL, amount INT NOT NULL,"
							+ " doubled INT GENERATED ALWAYS AS (amount * 2) STORED,"
							+ " tripled INT GENERATED ALWAYS AS (amount * 3) VIRTUAL,"
							+ " PRIMARY KEY (id)) PARTITION BY HASH(id) PARTITIONS 4");
					var read = readSchema(connection, dialect).getTables().get(sourceTable);
					assertNotNull(read, sourceTable);
					assertNotNull(read.getPartitioning(), "PARTITION BY HASH must be read");
					assertEquals(4, read.getPartitioning().getPartitions().size(),
							read.getPartitioning().getPartitions().toString());
					assertNotNull(read.getColumns().get("doubled").getFormula(), "STORED generated column formula");
					assertNotNull(read.getColumns().get("tripled").getFormula(), "VIRTUAL generated column formula");

					var copy = read.clone().setName(copyTable);
					create(connection, dialect, copy);
					var reread = readSchema(connection, dialect).getTables().get(copyTable);
					assertNotNull(reread);
					assertNotNull(reread.getPartitioning());
					assertEquals(4, reread.getPartitioning().getPartitions().size());

					statement.executeUpdate(
							"INSERT INTO " + copyTable + " (id, amount) VALUES (1, 10), (2, 20), (3, 30)");
					// MySQL 8.0.19+ row and column aliases generated by MySqlMergeFactory.
					var mergeSql = dialect.createSqlFactoryRegistry().createSql(copy, SqlType.MERGE).getFirst()
							.getSqlText();
					assertTrue(mergeSql.contains("AS sqlapp_new_row"), mergeSql);
					statement.executeUpdate(mergeSql.replace("/*id*/0", "2").replace("/*amount*/0", "25"));
					statement.executeUpdate(mergeSql.replace("/*id*/0", "4").replace("/*amount*/0", "40"));
					try (var rows = statement.executeQuery(
							"SELECT id, amount, doubled, tripled FROM " + copyTable + " ORDER BY id LIMIT 2 OFFSET 1")) {
						assertTrue(rows.next());
						assertEquals(2, rows.getInt(1));
						assertEquals(25, rows.getInt(2));
						assertEquals(50, rows.getInt(3));
						assertEquals(75, rows.getInt(4));
						assertTrue(rows.next());
						assertEquals(3, rows.getInt(1));
						assertEquals(30, rows.getInt(2));
						assertEquals(60, rows.getInt(3));
						assertEquals(90, rows.getInt(4));
						assertFalse(rows.next());
					}
				} finally {
					statement.execute("DROP TABLE IF EXISTS " + copyTable);
					statement.execute("DROP TABLE IF EXISTS " + sourceTable);
				}
			}
		}
	}
}
