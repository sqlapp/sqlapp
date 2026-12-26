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
}
