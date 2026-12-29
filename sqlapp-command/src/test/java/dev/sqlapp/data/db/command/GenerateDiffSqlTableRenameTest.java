/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.RenameDetection;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

/** Declared table renames in generateDiffSql. */
class GenerateDiffSqlTableRenameTest {

	private static final String TABLES = """
			formatVersion: 1
			tables:
			  - schema: %1$s
			    from: CUSTOMER
			    to: CUSTOMERS
			""";
	private static final String COLUMNS = """
			columns:
			  - table: {schema: %1$s, name: CUSTOMER}
			    from: FAX
			    to: FAX_NUMBER
			""";

	@TempDir
	Path directory;

	private static Schema schema(final Dialect dialect, final String name, final String customer, final String fax) {
		final Schema schema = new Schema(name);
		schema.setDialect(dialect);
		final Table parent = new Table(customer);
		schema.getTables().add(parent);
		parent.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		parent.getColumns().add(new Column(fax).setDataType(DataType.VARCHAR).setLength(20));
		parent.setPrimaryKey("PK_C", parent.getColumns().get("ID"));
		final Table orders = new Table("ORDERS");
		schema.getTables().add(orders);
		orders.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		orders.getColumns().add(new Column("CUSTOMER_ID").setDataType(DataType.INT));
		orders.getConstraints().addForeignKeyConstraint("FK_ORDERS", orders.getColumns().get("CUSTOMER_ID"),
				parent.getColumns().get("ID"));
		return schema;
	}

	private GenerateDiffSqlCommand command(final Dialect dialect, final DbCommonObject<?> before,
			final DbCommonObject<?> after, final String yaml) throws Exception {
		final GenerateDiffSqlCommand command = new GenerateDiffSqlCommand();
		command.setOriginal(before);
		command.setTarget(after);
		command.setSqlFactoryRegistry(dialect.createSqlFactoryRegistry());
		command.setRenameDetection(RenameDetection.EXPLICIT);
		command.setRenamesFile(Files.writeString(directory.resolve("renames.yaml"), yaml).toFile());
		return command;
	}

	private static List<String> sql(final GenerateDiffSqlCommand command) {
		command.run();
		return command.getSqlOperations().stream().map(SqlOperation::getSqlText)
				.map(text -> text.replaceAll("\\s+", " ").trim()).toList();
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', quoteCharacter = '~', value = {
			"H2|2|3|ALTER TABLE S.CUSTOMER RENAME TO S.CUSTOMERS|ALTER TABLE CUSTOMER RENAME TO CUSTOMERS",
			"HSQL Database Engine|2|7|ALTER TABLE S.CUSTOMER RENAME TO S.CUSTOMERS|ALTER TABLE CUSTOMER RENAME TO CUSTOMERS",
			"DuckDB|1|4|ALTER TABLE S.CUSTOMER RENAME TO CUSTOMERS|ALTER TABLE CUSTOMER RENAME TO CUSTOMERS",
			"SQLite|3|50|ALTER TABLE S.CUSTOMER RENAME TO CUSTOMERS|ALTER TABLE S.CUSTOMER RENAME TO CUSTOMERS",
			"PostgreSQL|17|0|ALTER TABLE S.CUSTOMER RENAME TO CUSTOMERS|ALTER TABLE CUSTOMER RENAME TO CUSTOMERS",
			"MySQL|8|4|ALTER TABLE S.CUSTOMER RENAME TO S.CUSTOMERS|ALTER TABLE CUSTOMER RENAME TO CUSTOMERS",
			"Oracle|19|0|ALTER TABLE S.CUSTOMER RENAME TO CUSTOMERS|ALTER TABLE CUSTOMER RENAME TO CUSTOMERS",
			"Microsoft SQL Server|16|0|EXEC sys.sp_rename N'S.CUSTOMER', N'CUSTOMERS'|EXEC sys.sp_rename N'CUSTOMER', N'CUSTOMERS'" })
	void renameAloneIsOneStatementInBothDirections(final String product, final int major, final int minor,
			final String qualified, final String unqualified) throws Exception {
		final Dialect dialect = DialectResolver.getInstance().getDialect(product, major, minor);
		for (final boolean decorate : new boolean[] { true, false }) {
			final GenerateDiffSqlCommand command = command(dialect, schema(dialect, "S", "CUSTOMER", "FAX").getTables(),
					schema(dialect, "S", "CUSTOMERS", "FAX").getTables(), TABLES.formatted("S"));
			command.getSchemaOptions().setDecorateSchemaName(decorate);
			final List<String> up = sql(command);
			assertEquals(1, up.size(), up.toString());
			assertEquals(decorate ? qualified : unqualified, up.getFirst().replaceAll("[\"`\\[\\]]", ""));
			command.swap();
			final List<String> down = sql(command);
			assertEquals(1, down.size(), down.toString());
			assertTrue(down.getFirst().replaceAll("[\"`\\[\\]]", "").matches(".*CUSTOMERS\\b.*\\bCUSTOMER\\b.*"),
					down.toString());
		}
	}

	@Test
	void unknownDatabaseIsAnError() throws Exception {
		unsupported(DialectResolver.getInstance().getDialect("Default", 0, 0));
	}

	private void unsupported(final Dialect dialect) throws Exception {
		final GenerateDiffSqlCommand command = command(dialect, schema(dialect, "S", "CUSTOMER", "FAX").getTables(),
				schema(dialect, "S", "CUSTOMERS", "FAX").getTables(), TABLES.formatted("S"));
		final Exception e = assertThrows(Exception.class, command::run);
		assertTrue(e.toString().contains("CUSTOMER -> CUSTOMERS"), e.toString());
		assertTrue(command.getSqlOperations().isEmpty());
	}

	@Test
	void severalRenamesKeepTheFileOrder() throws Exception {
		final Dialect dialect = DialectResolver.getInstance().getDialect("PostgreSQL", 17, 0);
		final Schema after = schema(dialect, "S", "CUSTOMERS", "FAX");
		after.getTable("ORDERS").setName("SALES");
		final List<String> sql = sql(command(dialect, schema(dialect, "S", "CUSTOMER", "FAX").getTables(),
				after.getTables(), TABLES.formatted("S") + "  - {schema: S, from: ORDERS, to: SALES}\n"));
		assertEquals(2, sql.size(), sql.toString());
		assertTrue(sql.get(0).contains("CUSTOMERS") && sql.get(1).contains("SALES"), sql.toString());
	}

	@Test
	void diffSchemaXmlLogsTheRenameAndNoOtherDifference() throws Exception {
		final Dialect dialect = DialectResolver.getInstance().getDialect("PostgreSQL", 17, 0);
		final DiffCommand command = new DiffCommand();
		command.setOriginalFile(directory.resolve("before.xml").toFile());
		command.setTargetFile(directory.resolve("after.xml").toFile());
		schema(dialect, "S", "CUSTOMER", "FAX").writeXml(command.getOriginalFile());
		schema(dialect, "S", "CUSTOMERS", "FAX").writeXml(command.getTargetFile());
		command.setRenameDetection(RenameDetection.EXPLICIT);
		command.setRenamesFile(
				Files.writeString(directory.resolve("renames.yaml"), TABLES.formatted("S")).toFile());
		final var out = new java.io.ByteArrayOutputStream();
		command.setOut(new java.io.PrintStream(out, true, java.nio.charset.StandardCharsets.UTF_8));
		command.run();
		final String log = out.toString(java.nio.charset.StandardCharsets.UTF_8);
		assertTrue(log.contains("S.CUSTOMER -> CUSTOMERS") && log.contains("No other difference found."), log);
	}

	/** The database keeps the rows, also with a column rename and a new column. */
	@ParameterizedTest
	@CsvSource({ "jdbc:h2:mem:,PUBLIC", "jdbc:hsqldb:mem:,PUBLIC", "jdbc:duckdb:,main", "jdbc:sqlite::memory:," })
	void embeddedDatabaseKeepsRows(final String url, final String schemaName) throws Exception {
		final boolean named = url.startsWith("jdbc:h") && url.endsWith("mem:");
		try (Connection connection = DriverManager.getConnection(named ? url + UUID.randomUUID() : url);
				Statement statement = connection.createStatement()) {
			final Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			// DuckDB cannot rename a table that a foreign key references.
			final boolean foreignKey = !url.contains("duckdb");
			statement.execute("CREATE TABLE CUSTOMER (ID INTEGER NOT NULL, FAX VARCHAR(20), "
					+ "CONSTRAINT PK_C PRIMARY KEY (ID))");
			statement.execute("CREATE TABLE ORDERS (ID INTEGER NOT NULL, CUSTOMER_ID INTEGER"
					+ (foreignKey ? ", CONSTRAINT FK_ORDERS FOREIGN KEY (CUSTOMER_ID) REFERENCES CUSTOMER (ID)" : "")
					+ ")");
			statement.execute("INSERT INTO CUSTOMER VALUES (1, '03')");
			statement.execute("INSERT INTO ORDERS VALUES (1, 1)");
			final Schema before = schema(dialect, schemaName, "CUSTOMER", "FAX");
			final Schema after = schema(dialect, schemaName, "CUSTOMERS", "FAX_NUMBER");
			after.getTable("CUSTOMERS").getColumns().add(new Column("MEMO").setDataType(DataType.VARCHAR).setLength(9));
			if (!foreignKey) {
				before.getTable("ORDERS").getConstraints().clear();
				after.getTable("ORDERS").getConstraints().clear();
			}
			final GenerateDiffSqlCommand command = command(dialect, before.getTables(), after.getTables(),
					(TABLES + COLUMNS).formatted(schemaName));
			execute(statement, sql(command));
			assertEquals("03", value(statement, "SELECT FAX_NUMBER FROM CUSTOMERS WHERE MEMO IS NULL"));
			if (foreignKey) {
				if (url.contains("sqlite")) {
					statement.execute("PRAGMA foreign_keys=ON");
				}
				assertThrows(SQLException.class, () -> statement.execute("INSERT INTO ORDERS VALUES (2, 99)"));
			}
			command.swap();
			execute(statement, sql(command));
			assertEquals("03", value(statement, "SELECT FAX FROM CUSTOMER"));
		}
	}

	private static void execute(final Statement statement, final List<String> sql) throws SQLException {
		for (final String text : sql) {
			assertFalse(text.toUpperCase(Locale.ROOT).contains("TABLE \"CUSTOMER\" ("), text);
			assertFalse(text.toUpperCase(Locale.ROOT).startsWith("DROP TABLE"), text);
			statement.execute(text);
		}
	}

	private static String value(final Statement statement, final String sql) throws SQLException {
		try (ResultSet rs = statement.executeQuery(sql)) {
			assertTrue(rs.next());
			return rs.getString(1);
		}
	}
}
