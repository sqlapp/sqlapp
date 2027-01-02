/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.opengauss;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussB;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussSqlCompatibility;
import dev.sqlapp.data.db.dialect.test.DataTypeServerAssertions;
import dev.sqlapp.data.db.dialect.test.GeneratedKeyCounterAssertions;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkInsertResolver;
import dev.sqlapp.jdbc.bulk.BulkOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertResolver;

/**
 * openGauss in a MySQL-compatible ({@code B}) database, which openGauss 7.0
 * gives the {@code dolphin} extension. Schema names are in lower case: dolphin
 * creates functions and sequences in a lower-cased schema even when the name is
 * backquoted. On a server without dolphin (the 5.0 image) only the rejection is
 * tested.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OpenGaussBIntegrationTest {
	private final OpenGaussTestDatabase opengauss = new OpenGaussTestDatabase();
	private boolean dolphin;

	@BeforeAll
	void startContainer() throws Exception {
		opengauss.start();
		try (var connection = connect("")) {
			dolphin = scalar(connection, "SELECT count(*) FROM pg_catalog.pg_extension WHERE extname = 'dolphin'") > 0;
		}
	}

	@AfterAll
	void stopContainer() {
		opengauss.stop();
	}

	private Connection connect(final String options) throws SQLException {
		return opengauss.connect(OpenGaussTestDatabase.B_DATABASE, options);
	}

	private void requireDolphin() {
		Assumptions.assumeTrue(dolphin, "the server has no dolphin extension");
	}

	private static Schema read(final Dialect dialect, final Connection connection, final String schemaName) {
		var reader = dialect.getCatalogReader().getSchemaReader();
		reader.setSchemaName(schemaName);
		return reader.getAllFull(connection).stream().filter(s -> schemaName.equals(s.getName())).findFirst()
				.orElseThrow();
	}

	private static Schema xml(final Schema schema) throws Exception {
		return SchemaUtils.readXml(new StringReader(schema.asXml()));
	}

	private static void create(final Dialect dialect, final Connection connection, final Schema schema)
			throws SQLException {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		try (var statement = connection.createStatement()) {
			for (var operation : registry.createSql(schema, SqlType.CREATE)) {
				statement.execute(operation.getSqlText());
			}
		}
	}

	private static String name(final String prefix) {
		return prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
	}

	private static int scalar(final Connection connection, final String sql) throws SQLException {
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
			assertTrue(rows.next(), sql);
			return rows.getInt(1);
		}
	}

	private static void execute(final Connection connection, final String... sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			for (final String each : sql) {
				statement.execute(each);
			}
		}
	}

	@Test
	void resolvesTheDolphinDialectAndRejectsADatabaseWithoutDolphin() throws Exception {
		try (var connection = connect("")) {
			if (!dolphin) {
				var error = assertThrows(IllegalStateException.class,
						() -> DialectResolver.getInstance().getDialect(connection));
				assertTrue(error.getMessage().contains("dolphin"), error.getMessage());
				return;
			}
			Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			assertInstanceOf(OpenGaussB.class, dialect);
			assertEquals(OpenGaussSqlCompatibility.B, ((OpenGaussB) dialect).getSqlCompatibility());
			assertThrows(IllegalStateException.class, () -> DialectResolver.getInstance()
					.getDialect(connection.getMetaData(), Map.of(OpenGaussSqlCompatibility.OPTION_NAME, "PG")));
		}
	}

	@Test
	void recreatesTablesViewsRoutinesAndTriggers() throws Exception {
		requireDolphin();
		final String schemaName = name("og_b_");
		final String s = schemaName + ".";
		// The driver splits extended-protocol statements at semicolons, which
		// breaks procedure and trigger bodies.
		try (var connection = connect("&preferQueryMode=simple")) {
			Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			execute(connection, "CREATE SCHEMA " + schemaName);
			try {
				execute(connection, "CREATE TABLE " + s + "`Order`(`id` int AUTO_INCREMENT PRIMARY KEY, "
						+ "`Name` varchar(20) NOT NULL DEFAULT 'x' COMMENT 'the name', small tinyint, "
						+ "usmall tinyint unsigned, big bigint unsigned, "
						+ "ts datetime(3) DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3), "
						+ "tz timestamp DEFAULT CURRENT_TIMESTAMP, y year, e enum('a','b c','it''s') DEFAULT 'a', "
						+ "st set('p','q'), bl blob, bn binary(4), vb varbinary(10), amount decimal(10,2), "
						+ "flag bool DEFAULT true, j json, dt date, `key` int, UNIQUE KEY `uk_Name` (`Name`)) "
						+ "COMMENT='orders'",
						"CREATE INDEX `ix_Name` ON " + s + "`Order`(`Name`, amount DESC)",
						"CREATE TABLE " + s + "`Line`(id int PRIMARY KEY, order_id int, qty int CHECK (qty > 0), "
								+ "CONSTRAINT fk_order FOREIGN KEY (order_id) REFERENCES " + s
								+ "`Order`(id) ON DELETE CASCADE)",
						"CREATE VIEW " + s + "`V` AS SELECT id, concat(`Name`, '!') AS `Label` FROM " + s
								+ "`Order` WHERE amount > 0",
						"CREATE TABLE " + s + "plain(id int, v varchar(10))",
						"CREATE SEQUENCE " + s + "seq_a START WITH 5 INCREMENT BY 2",
						"CREATE OR REPLACE PROCEDURE " + s
								+ "p_add(IN a int, OUT b int) AS BEGIN b := a + 1; END;",
						"CREATE FUNCTION " + s + "f_twice(a int) RETURNS int AS $$ BEGIN RETURN a * 2; END; $$ "
								+ "LANGUAGE plpgsql",
						"CREATE TRIGGER trg_plain BEFORE INSERT ON " + s
								+ "plain FOR EACH ROW begin\n SET NEW.v = upper(NEW.v);\nend;");
				Schema original = read(dialect, connection, schemaName);
				var order = original.getTables().get("Order");
				var columns = order.getColumns();
				assertTrue(columns.get("id").isIdentity());
				assertEquals(null, columns.get("id").getDefaultValue());
				assertEquals("CURRENT_TIMESTAMP(3)", columns.get("ts").getDefaultValue());
				assertEquals("CURRENT_TIMESTAMP(3)", columns.get("ts").getOnUpdate());
				assertEquals(DataType.ENUM, columns.get("e").getDataType());
				assertEquals("'a'", columns.get("e").getDefaultValue());
				assertEquals(DataType.SET, columns.get("st").getDataType());
				assertEquals(DataType.UTINYINT, columns.get("usmall").getDataType());
				assertEquals(DataType.UBIGINT, columns.get("big").getDataType());
				assertEquals(DataType.BOOLEAN, columns.get("flag").getDataType());
				// dolphin writes booleans as 1 and 0; the reader still reads true.
				assertEquals("true", columns.get("flag").getDefaultValue());
				assertEquals("the name", columns.get("Name").getRemarks());
				assertEquals("orders", order.getRemarks());
				// dolphin writes the given names of constraints and indexes in lower case.
				assertTrue(order.getConstraints().getUniqueConstraints().stream().anyMatch(c -> "uk_name".equals(c.getName())),
						order.getConstraints().toString());
				assertTrue(order.getIndexes().get("ix_name") != null, order.getIndexes().toString());
				assertEquals(List.of("Name", "amount"),
						order.getIndexes().get("ix_name").getColumns().stream().map(c -> c.getName()).toList());
				assertFalse(order.getIndexes().get("ix_name").isUnique());
				assertTrue(original.getTables().get("Line").getConstraints().getForeignKeyConstraints().stream()
						.anyMatch(c -> "fk_order".equals(c.getName())));

				Schema restored = xml(original);
				assertEquals(dialect, restored.getDialect());
				execute(connection, "DROP SCHEMA " + schemaName + " CASCADE");
				create(restored.getDialect(), connection, restored);
				Schema again = xml(read(dialect, connection, schemaName));
				for (var table : restored.getTables()) {
					var other = again.getTables().get(table.getName());
					assertEquals(table.getColumns().toString(), other.getColumns().toString(), table.getName());
					assertEquals(table.getConstraints().toString(), other.getConstraints().toString(),
							table.getName());
					assertEquals(table.getIndexes().toString(), other.getIndexes().toString(), table.getName());
					assertEquals(table.getRemarks(), other.getRemarks(), table.getName());
				}
				assertEquals(restored.getViews().size(), again.getViews().size());
				assertEquals(restored.getSequences().toString(), again.getSequences().toString());
				assertEquals(restored.getFunctions().size(), again.getFunctions().size());
				assertEquals(restored.getProcedures().size(), again.getProcedures().size());
				assertEquals(1, again.getTriggers().size());
				// The recreated objects work.
				execute(connection, "INSERT INTO " + s + "plain(id, v) VALUES (1, 'abc')",
						"INSERT INTO " + s + "`Order`(`Name`, amount, e) VALUES ('n', 3, 'it''s')");
				try (var statement = connection.createStatement();
						var rows = statement.executeQuery("SELECT v, " + s + "f_twice(id) FROM " + s + "plain")) {
					assertTrue(rows.next());
					assertEquals("ABC", rows.getString(1));
					assertEquals(2, rows.getInt(2));
				}
				assertEquals(1, scalar(connection, "SELECT count(*) FROM " + s + "`V`"));
				assertEquals(1, scalar(connection, "SELECT count(*) FROM " + s + "`Order` WHERE flag"));
			} finally {
				execute(connection, "DROP SCHEMA IF EXISTS " + schemaName + " CASCADE");
			}
		}
	}

	/**
	 * Alters a schema to a target that the server built from DDL. dolphin's
	 * {@code ALTER COLUMN ... TYPE} drops {@code NOT NULL} and cannot change an
	 * {@code ENUM} or {@code ON UPDATE}, so columns change with
	 * {@code MODIFY COLUMN}.
	 */
	@Test
	void altersTablesToATargetSchema() throws Exception {
		requireDolphin();
		final String schemaName = name("og_b_alter_");
		final String s = schemaName + ".";
		try (var connection = connect("")) {
			Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			try {
				execute(connection, "CREATE SCHEMA " + schemaName,
						"CREATE TABLE " + s + "`Order`(`id` int AUTO_INCREMENT PRIMARY KEY, "
								+ "`Name` varchar(40) NOT NULL DEFAULT 'y' COMMENT 'renamed name', "
								+ "qty bigint NOT NULL DEFAULT 0, amount decimal(12,3), e enum('a','b','c') DEFAULT 'b', "
								+ "ts datetime(3) DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3), "
								+ "u bigint unsigned, added varchar(10) NOT NULL DEFAULT 'z' COMMENT 'new', "
								+ "flag bool DEFAULT true, CONSTRAINT ck_qty CHECK (qty >= 0), "
								+ "UNIQUE KEY `uk_Name` (`Name`)) COMMENT='orders v2'",
						"CREATE INDEX ix_amount ON " + s + "`Order`(amount)",
						"CREATE TABLE " + s + "`Line`(id int PRIMARY KEY, order_id int, qty int, "
								+ "note varchar(5) NOT NULL, CONSTRAINT uk_line UNIQUE (order_id, qty), "
								+ "CONSTRAINT fk_line_order FOREIGN KEY (order_id) REFERENCES " + s + "`Order`(id))",
						"CREATE SEQUENCE " + s + "seq_a START WITH 5 INCREMENT BY 3");
				Schema target = read(dialect, connection, schemaName);
				execute(connection, "DROP SCHEMA " + schemaName + " CASCADE", "CREATE SCHEMA " + schemaName,
						"CREATE TABLE " + s + "`Order`(`id` int AUTO_INCREMENT PRIMARY KEY, "
								+ "`Name` varchar(20) NOT NULL DEFAULT 'x' COMMENT 'the name', qty int, "
								+ "amount decimal(10,2), e enum('a','b') DEFAULT 'a', gone int, ts datetime(3), "
								+ "u int unsigned, UNIQUE KEY `uk_Name` (`Name`)) COMMENT='orders'",
						"CREATE INDEX ix_qty ON " + s + "`Order`(qty)",
						"CREATE TABLE " + s + "`Line`(id int PRIMARY KEY, order_id int, qty int, note varchar(5))",
						"CREATE SEQUENCE " + s + "seq_a START WITH 5 INCREMENT BY 2",
						"INSERT INTO " + s + "`Order`(`Name`, e) VALUES ('n1', 'b')");
				Schema original = read(dialect, connection, schemaName);
				var registry = dialect.createSqlFactoryRegistry();
				registry.getOptions().setDecorateSchemaName(true);
				// As the commands compare: index sizes and other statistics are no difference.
				var equalsHandler = new dev.sqlapp.data.schemas.DefaultSchemaEqualsHandler();
				var operations = registry.createSql(original.diff(target, equalsHandler));
				assertFalse(operations.stream().anyMatch(o -> o.getSqlText().contains("ALTER COLUMN")),
						operations.toString());
				try (var statement = connection.createStatement()) {
					for (var operation : operations) {
						statement.execute(operation.getSqlText());
					}
				}
				Schema altered = read(dialect, connection, schemaName);
				assertEquals(List.of(), registry.createSql(altered.diff(target, equalsHandler)).stream()
						.map(o -> o.getSqlText()).toList());
				for (var table : target.getTables()) {
					var other = altered.getTables().get(table.getName());
					assertEquals(table.getColumns().toString(), other.getColumns().toString(), table.getName());
					table.getConstraints().forEach(c -> c.getStatistics().clear());
					other.getConstraints().forEach(c -> c.getStatistics().clear());
					assertEquals(table.getConstraints().toString(), other.getConstraints().toString(),
							table.getName());
				}
				// The row keeps its values and gets the defaults of the new columns.
				try (var statement = connection.createStatement(); var rows = statement.executeQuery(
						"SELECT `Name`, e, qty, added, id FROM " + s + "`Order`")) {
					assertTrue(rows.next());
					assertEquals("n1", rows.getString(1));
					assertEquals("b", rows.getString(2));
					assertEquals(0, rows.getInt(3));
					assertEquals("z", rows.getString(4));
					assertEquals(1, rows.getInt(5));
				}
				// AUTO_INCREMENT still numbers new rows.
				execute(connection, "INSERT INTO " + s + "`Order`(`Name`, e) VALUES ('n2', 'c')");
				assertEquals(2, scalar(connection, "SELECT max(id) FROM " + s + "`Order`"));
				// Transfer and migration read foreign keys through JDBC metadata; the
				// driver's own query for them fails in a B database.
				var metadata = dev.sqlapp.jdbc.JdbcUtils.metaData(connection);
				for (var keys : List.of(metadata.getImportedKeys(null, schemaName, "Line"),
						metadata.getExportedKeys(null, schemaName, "Order"),
						metadata.getCrossReference(null, schemaName, "Order", null, schemaName, "Line"))) {
					try (keys) {
						assertTrue(keys.next());
						assertEquals(schemaName, keys.getString("PKTABLE_SCHEM"));
						assertEquals("Order", keys.getString("PKTABLE_NAME"));
						assertEquals("id", keys.getString("PKCOLUMN_NAME"));
						assertEquals("Line", keys.getString("FKTABLE_NAME"));
						assertEquals("order_id", keys.getString("FKCOLUMN_NAME"));
						assertEquals(1, keys.getShort("KEY_SEQ"));
						assertEquals(java.sql.DatabaseMetaData.importedKeyNoAction, keys.getShort("DELETE_RULE"));
						assertEquals("fk_line_order", keys.getString("FK_NAME"));
						assertFalse(keys.next());
					}
				}
				try (var keys = metadata.getImportedKeys(null, schemaName, "Order")) {
					assertFalse(keys.next());
				}
			} finally {
				execute(connection, "DROP SCHEMA IF EXISTS " + schemaName + " CASCADE");
			}
		}
	}

	@Test
	void createsAndReadsBackDataTypes() throws Exception {
		requireDolphin();
		try (var connection = connect("")) {
			DataTypeServerAssertions.verify(connection, "TINYINT", "TINYINT UNSIGNED", "SMALLINT UNSIGNED",
					"INT UNSIGNED", "BIGINT UNSIGNED", "DATETIME(3)", "NUMERIC(12,3)", "VARCHAR(12)", "VARBINARY(10)",
					"BINARY(4)", "BLOB", "JSON", "BOOLEAN", "DATE");
		}
	}

	@Test
	void copiesAndMergesRowsOfMySqlTypes() throws Exception {
		requireDolphin();
		final String schemaName = name("og_bulk_");
		try (var connection = connect("")) {
			Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			execute(connection, "CREATE SCHEMA " + schemaName);
			try {
				final String target = schemaName + ".`Item`";
				execute(connection, "CREATE TABLE " + target + "(`Code` varchar(20) PRIMARY KEY, label text, "
						+ "flag bool, e enum('a','b'), u int unsigned, big bigint unsigned, amount decimal(10,2), "
						+ "ts datetime(3), payload varbinary(10))");
				Table table = read(dialect, connection, schemaName).getTables().get("Item");
				table.getRows().add(r -> {
					r.put("Code", "A");
					r.put("label", "初期値");
					r.put("flag", true);
					r.put("e", "b");
					r.put("u", 4294967295L);
					r.put("big", new BigDecimal("18446744073709551615"));
					r.put("amount", new BigDecimal("12.50"));
					r.put("ts", LocalDateTime.of(2026, 1, 2, 3, 4, 5, 678_000_000));
					r.put("payload", new byte[] { 0, 1, (byte) 0xff });
				});
				table.getRows().add(r -> {
					r.put("Code", "N");
					r.put("flag", false);
				});
				assertEquals(2, BulkInsertResolver.execute(connection, table, BulkOption.defaults()));
				try (var statement = connection.createStatement(); var rows = statement.executeQuery(
						"SELECT label, flag::int, e, u, big, amount, ts, payload FROM " + target + " WHERE `Code` = 'A'")) {
					assertTrue(rows.next());
					assertEquals("初期値", rows.getString(1));
					assertEquals(1, rows.getInt(2));
					assertEquals("b", rows.getString(3));
					assertEquals(4294967295L, rows.getLong(4));
					assertEquals(0, new BigDecimal("18446744073709551615").compareTo(rows.getBigDecimal(5)));
					assertEquals(0, new BigDecimal("12.50").compareTo(rows.getBigDecimal(6)));
					assertEquals(LocalDateTime.of(2026, 1, 2, 3, 4, 5, 678_000_000),
							rows.getTimestamp(7).toLocalDateTime());
					// The driver returns the bytes of the hexadecimal text; the dialect decodes it.
					assertArrayEquals(new byte[] { 0, 1, (byte) 0xff }, (byte[]) dialect.getDbDataTypes()
							.getDbType(DataType.VARBINARY).getJdbcTypeHandler().getObject(rows, 8));
				}
				// A bound byte array is stored as it is.
				try (var insert = connection.prepareStatement(
						"INSERT INTO " + target + "(`Code`, payload) VALUES (?, ?)")) {
					insert.setString(1, "P");
					insert.setBytes(2, new byte[] { 7, 0, (byte) 0x80 });
					assertEquals(1, insert.executeUpdate());
				}
				assertEquals(3, scalar(connection, "SELECT length(payload) FROM " + target + " WHERE `Code` = 'P'"));
				execute(connection, "DELETE FROM " + target + " WHERE `Code` = 'P'");
				assertEquals(1, scalar(connection, "SELECT count(*) FROM " + target + " WHERE `Code` = 'N' AND NOT flag"));
				table.getRows().clear();
				table.getRows().add(r -> {
					r.put("Code", "A");
					r.put("label", "changed");
					r.put("flag", false);
				});
				table.getRows().add(r -> {
					r.put("Code", "B");
					r.put("label", "new");
					r.put("flag", true);
				});
				assertEquals(2, BulkUpsertResolver.execute(connection, table, BulkUpsertOption.defaults()));
				assertEquals(3, scalar(connection, "SELECT count(*) FROM " + target));
				assertEquals(1, scalar(connection,
						"SELECT count(*) FROM " + target + " WHERE `Code` = 'A' AND label = 'changed' AND NOT flag"));
				assertEquals(1, scalar(connection, "SELECT count(*) FROM " + target + " WHERE `Code` = 'B' AND flag"));
			} finally {
				execute(connection, "DROP SCHEMA IF EXISTS " + schemaName + " CASCADE");
			}
		}
	}

	@Test
	void raisesAutoIncrementPastImportedKeys() throws Exception {
		requireDolphin();
		final String schemaName = name("og_key_");
		try (var connection = connect("")) {
			execute(connection, "CREATE SCHEMA " + schemaName);
			try {
				execute(connection, "CREATE TABLE " + schemaName + ".`Auto`(id int AUTO_INCREMENT PRIMARY KEY, v int)");
				GeneratedKeyCounterAssertions.assertRaisesPastImportedKeys(connection,
						new Table("Auto").setSchemaName(schemaName), new Column("id").setIdentity(true), false,
						"INSERT INTO " + schemaName + ".`Auto`(id, v) VALUES (5, 1), (42, 2)",
						"INSERT INTO " + schemaName + ".`Auto`(v) VALUES (3)",
						"SELECT id FROM " + schemaName + ".`Auto` WHERE v = 3");
			} finally {
				execute(connection, "DROP SCHEMA IF EXISTS " + schemaName + " CASCADE");
			}
		}
	}

	/**
	 * The session defaults of dolphin 4 (openGauss 6.0): names are lower-cased,
	 * {@code "name"} is an identifier and {@code ||} concatenates. sqlapp's own
	 * SQL must not depend on them.
	 */
	@Test
	void worksWithTheSessionDefaultsOfDolphin4() throws Exception {
		requireDolphin();
		final String schemaName = name("og_b_d4_");
		final String s = schemaName + ".";
		try (var connection = connect("&preferQueryMode=simple")) {
			String modes;
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT pg_catalog.current_setting('dolphin.sql_mode')")) {
				rows.next();
				modes = rows.getString(1);
			}
			execute(connection, "SET dolphin.lower_case_table_names = 1",
					"SET dolphin.sql_mode = '" + modes + ",ansi_quotes,pipes_as_concat'");
			Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			assertInstanceOf(OpenGaussB.class, dialect);
			try {
				execute(connection, "CREATE SCHEMA " + schemaName,
						"CREATE TABLE " + s + "`Parent`(id int AUTO_INCREMENT PRIMARY KEY, "
								+ "`Name` varchar(10) NOT NULL DEFAULT 'x' COMMENT 'the name', "
								+ "ts datetime(3) DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3), "
								+ "e enum('a','b') DEFAULT 'a', flag bool DEFAULT true, bn varbinary(4))",
						"CREATE TABLE " + s + "Child(id int PRIMARY KEY, parent_id int, "
								+ "CONSTRAINT fk_parent FOREIGN KEY (parent_id) REFERENCES " + s + "`Parent`(id))",
						"CREATE VIEW " + s + "v AS SELECT id, \"Name\" || '!' AS label FROM " + s + "`Parent`");
				Schema original = read(dialect, connection, schemaName);
				// dolphin 4 lower-cases even backquoted table names, but not column names.
				try (var statement = connection.createStatement();
						var rows = statement.executeQuery("SELECT pg_catalog.current_setting('dolphin.sql_mode')")) {
					rows.next();
					modes = rows.getString(1);
				}
				var parent = original.getTables().get("parent");
				assertTrue(parent != null, original.getTables().toString());
				assertTrue(parent.getColumns().get("id").isIdentity());
				assertEquals("CURRENT_TIMESTAMP(3)", parent.getColumns().get("ts").getOnUpdate());
				assertEquals("true", parent.getColumns().get("flag").getDefaultValue());
				assertEquals("the name", parent.getColumns().get("Name").getRemarks());

				Schema restored = xml(original);
				execute(connection, "DROP SCHEMA " + schemaName + " CASCADE");
				create(restored.getDialect(), connection, restored);
				Schema again = xml(read(dialect, connection, schemaName));
				for (var table : restored.getTables()) {
					var other = again.getTables().get(table.getName());
					assertEquals(table.getColumns().toString(), other.getColumns().toString(), table.getName());
					assertEquals(table.getConstraints().toString(), other.getConstraints().toString(),
							table.getName());
				}
				assertEquals(1, again.getViews().size());

				// Rows go in through COPY, and AUTO_INCREMENT continues after them.
				Table rows = again.getTables().get("parent");
				rows.getRows().clear();
				rows.getRows().add(r -> {
					r.put("id", 7);
					r.put("Name", "n");
					r.put("e", "b");
					r.put("bn", new byte[] { 1, 2 });
				});
				assertEquals(1, BulkInsertResolver.execute(connection, rows, BulkOption.defaults()));
				GeneratedKeyCounterAssertions.assertRaisesPastImportedKeys(connection,
						new Table("Parent").setSchemaName(schemaName), new Column("id").setIdentity(true), false,
						"INSERT INTO " + s + "`Parent`(id, `Name`) VALUES (42, 'm')",
						"INSERT INTO " + s + "`Parent`(`Name`) VALUES ('k')",
						"SELECT id FROM " + s + "`Parent` WHERE `Name` = 'k'");
				assertEquals(1, scalar(connection, "SELECT count(*) FROM " + s + "v WHERE label = 'n!'"));

				var metadata = dev.sqlapp.jdbc.JdbcUtils.metaData(connection);
				try (var keys = metadata.getImportedKeys(null, schemaName, "child")) {
					assertTrue(keys.next());
					assertEquals("parent", keys.getString("PKTABLE_NAME"));
					assertEquals("fk_parent", keys.getString("FK_NAME"));
				}
				try (var tables = metadata.getTables(null, schemaName, "%", new String[] { "TABLE" })) {
					int count = 0;
					while (tables.next()) {
						count++;
					}
					assertEquals(2, count);
				}
				// The session keeps its settings.
				try (var statement = connection.createStatement(); var settings = statement.executeQuery(
						"SELECT pg_catalog.current_setting('dolphin.sql_mode'), "
								+ "pg_catalog.current_setting('dolphin.lower_case_table_names')")) {
					settings.next();
					assertEquals(modes, settings.getString(1));
					assertTrue(modes.contains("ansi_quotes") && modes.contains("pipes_as_concat"), modes);
					assertEquals("1", settings.getString(2));
				}
			} finally {
				execute(connection, "DROP SCHEMA IF EXISTS " + schemaName + " CASCADE");
			}
		}
	}

	/**
	 * SCD2 history snapshots in a {@code B} database: a backquoted, mixed-case
	 * table, MySQL types and a session stage that is dropped afterwards.
	 */
	@Test
	void snapshotsHistoryOfMySqlTypes() throws Exception {
		requireDolphin();
		final String schemaName = name("og_b_scd_");
		try (var connection = connect("")) {
			execute(connection, "CREATE SCHEMA " + schemaName);
			try {
				var history = new Table("History").setSchemaName(schemaName);
				history.getColumns().add("Id", c -> c.setDataType(DataType.INT));
				history.getColumns().add("value", c -> c.setDataType(DataType.VARCHAR).setLength(20));
				history.getColumns().add("valid_from", c -> c.setDataType(DataType.TIMESTAMP));
				history.getColumns().add("valid_to", c -> c.setDataType(DataType.TIMESTAMP));
				history.getColumns().add("current", c -> c.setDataType(DataType.BOOLEAN));
				Dialect dialect = DialectResolver.getInstance().getDialect(connection);
				var registry = dialect.createSqlFactoryRegistry();
				registry.getOptions().setDecorateSchemaName(true);
				try (var statement = connection.createStatement()) {
					for (var sql : registry.createSql(history, SqlType.CREATE)) {
						statement.execute(sql.getSqlText());
					}
				}
				var definition = new dev.sqlapp.data.schemas.migration.MigrationSnapshotDefinition("history",
						schemaName + ".History", List.of("Id"), List.of("value"), "valid_from", "valid_to", "current",
						true);
				var executor = dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotResolver.resolve(dialect);
				var first = java.time.Instant.parse("2026-01-01T00:00:00Z");
				var second = first.plusSeconds(3600);
				var original = List.of(Map.<String, Object>of("Id", 1, "value", "before"),
						Map.<String, Object>of("Id", 2, "value", "missing"));
				var changed = List.of(Map.<String, Object>of("Id", 1, "value", "after"),
						Map.<String, Object>of("Id", 3, "value", "new"));
				assertEquals(new dev.sqlapp.jdbc.snapshot.MigrationSnapshotExecutionResult(0, 2, 0),
						executor.execute(connection, history, definition, first, original, 1));
				assertTrue(connection.getAutoCommit());
				assertEquals(0, scalar(connection, "SELECT count(*) FROM pg_catalog.pg_class"
						+ " WHERE relname LIKE 'sqlapp_scd2_%' AND relnamespace = pg_my_temp_schema()"));
				connection.setAutoCommit(false);
				assertEquals(new dev.sqlapp.jdbc.snapshot.MigrationSnapshotExecutionResult(2, 2, 0),
						executor.execute(connection, history, definition, second, changed, 1));
				connection.rollback();
				connection.setAutoCommit(true);
				assertEquals(new dev.sqlapp.jdbc.snapshot.MigrationSnapshotExecutionResult(2, 2, 0),
						executor.execute(connection, history, definition, second, changed, 1));
				final String table = schemaName + ".`History`";
				assertEquals(1, scalar(connection, "SELECT count(*) FROM " + table
						+ " WHERE `Id` = 1 AND value = 'after' AND valid_to IS NULL AND `current`"));
				assertEquals(1, scalar(connection, "SELECT count(*) FROM " + table
						+ " WHERE `Id` = 2 AND valid_to IS NOT NULL AND NOT `current`"));
				assertEquals(1, scalar(connection, "SELECT count(*) FROM " + table
						+ " WHERE `Id` = 1 AND value = 'before' AND valid_to IS NOT NULL AND NOT `current`"));
				assertEquals(4, scalar(connection, "SELECT count(*) FROM " + table));
			} finally {
				if (!connection.getAutoCommit()) {
					connection.rollback();
					connection.setAutoCommit(true);
				}
				execute(connection, "DROP SCHEMA IF EXISTS " + schemaName + " CASCADE");
			}
		}
	}
}
