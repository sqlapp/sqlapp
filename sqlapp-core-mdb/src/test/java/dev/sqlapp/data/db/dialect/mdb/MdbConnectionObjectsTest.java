/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mdb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.sql.ConnectionSqlExecutor;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.View;

/** Every step opens the file again, so only what the file keeps is seen. */
class MdbConnectionObjectsTest {
	@TempDir
	Path directory;

	@ParameterizedTest
	@ValueSource(strings = { "V2000", "V2010" })
	void validationRulesAndSavedQueriesSurviveAReadAndCreate(final String format) throws Exception {
		final Table table = table();
		table.getColumns().get("A").setCheck(">0 And <100");
		table.getColumns().get("B").setCheck("[B] <> 5");
		table.getConstraints().addCheckConstraint(null, "[A] < [B]");
		final View view = new View("Q 1");
		view.setStatement("SELECT ID, A FROM [T 1] WHERE A > 1");
		final Path first = directory.resolve("first." + (format.equals("V2000") ? "mdb" : "accdb"));
		try (var connection = open(first, format)) {
			execute(connection, create(table));
			execute(connection, create(view));
		}
		final Schema schema = read(first, format);
		final Table observed = schema.getTables().get("T 1");
		assertEquals(">0 And <100", observed.getColumns().get("A").getCheck());
		assertEquals("[A] < [B]", observed.getConstraints().getCheckConstraints().getFirst().getExpression());
		assertTrue(String.join(" ", schema.getViews().get("Q 1").getDefinition()).contains("WHERE"));

		final Path second = directory.resolve("second." + (format.equals("V2000") ? "mdb" : "accdb"));
		try (var connection = open(second, format)) {
			execute(connection, create(observed));
			execute(connection, create(schema.getViews().get("Q 1")));
		}
		update(second, format, "INSERT INTO [T 1] VALUES (1, 2, 3)");
		for (final String values : List.of("2, 0, 3", "3, 100, 200", "4, 2, 5", "5, 9, 8")) {
			assertThrows(SQLException.class, () -> update(second, format, "INSERT INTO [T 1] VALUES (" + values + ")"),
					values);
		}
		try (var connection = open(second, format); var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT COUNT(*) FROM [Q 1]")) {
			assertTrue(rows.next());
			assertEquals(1, rows.getInt(1));
		}
	}

	@Test
	void aRuleIsACommentInAScriptAndAppliesWithoutAutoCommit() throws Exception {
		final Table table = table();
		table.getColumns().get("A").setCheck(">0");
		final var operations = create(table);
		assertFalse(operations.getFirst().getSqlText().contains(">0"));
		assertEquals("-- Validation rules of T 1, not available in SQL: A: >0", operations.getLast().getSqlText());
		final Path file = directory.resolve("transaction.accdb");
		try (var connection = open(file, "V2010")) {
			connection.setAutoCommit(false);
			execute(connection, operations);
			try (var statement = connection.createStatement()) {
				statement.execute("INSERT INTO [T 1] VALUES (1, 1, 1)");
			}
			connection.commit();
		}
		assertThrows(SQLException.class, () -> update(file, "V2010", "INSERT INTO [T 1] VALUES (2, 0, 1)"));
		update(file, "V2010", "INSERT INTO [T 1] VALUES (3, 3, 1)");
	}

	@Test
	void aDifferenceChangesAndRemovesRules() throws Exception {
		final Table before = table();
		before.getColumns().get("A").setCheck(">0");
		before.getConstraints().addCheckConstraint(null, "[A] < [B]");
		final Path file = directory.resolve("difference.accdb");
		try (var connection = open(file, "V2010")) {
			execute(connection, create(before));
		}
		final Table after = before.clone();
		after.getColumns().get("A").setCheck(">10");
		after.getConstraints().removeIf(constraint -> constraint.getClass().getSimpleName().equals("CheckConstraint"));
		try (var connection = open(file, "V2010")) {
			execute(connection, DialectHolder.defaultDialect.createSqlFactoryRegistry().createSql(before.diff(after),
					SqlType.ALTER));
		}
		final Table observed = read(file, "V2010").getTables().get("T 1");
		assertEquals(">10", observed.getColumns().get("A").getCheck());
		assertTrue(observed.getConstraints().getCheckConstraints().isEmpty());
	}

	@Test
	void dropsASavedQueryAndReportsAMissingOne() throws Exception {
		final View view = new View("Q");
		view.setStatement("SELECT ID FROM [T 1]");
		final Path file = directory.resolve("drop.accdb");
		try (var connection = open(file, "V2010")) {
			execute(connection, create(table()));
			execute(connection, create(view));
			final var drop = DialectHolder.defaultDialect.createSqlFactoryRegistry().createSql(view, SqlType.DROP);
			assertEquals("DROP VIEW Q", drop.getFirst().getSqlText().replace("[", "").replace("]", ""));
			execute(connection, drop);
			assertThrows(SQLException.class, () -> execute(connection, drop));
			view.setStatement("SELECT ID FROM MISSING");
			assertThrows(SQLException.class, () -> execute(connection, create(view)));
		}
		assertNull(read(file, "V2010").getViews().get("Q"));
	}

	private static Table table() {
		final Table table = new Table("T 1");
		table.setDialect(DialectHolder.defaultDialect);
		final Column id = new Column("ID").setDataType(DataType.INT).setNotNull(true);
		table.getColumns().add(id);
		table.getColumns().add(new Column("A").setDataType(DataType.INT));
		table.getColumns().add(new Column("B").setDataType(DataType.INT));
		table.setPrimaryKey("PK_T", id);
		return table;
	}

	private static List<SqlOperation> create(final Table table) {
		return DialectHolder.defaultDialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE);
	}

	private static void execute(final Connection connection, final List<SqlOperation> operations) throws SQLException {
		new ConnectionSqlExecutor(connection).execute(operations);
	}

	private static void update(final Path file, final String format, final String sql) throws SQLException {
		try (var connection = open(file, format); var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	private static Schema read(final Path file, final String format) throws SQLException {
		try (var connection = open(file, format)) {
			return DialectHolder.defaultDialect.getCatalogReader().getAllFull(connection).getFirst().getSchemas()
					.getFirst();
		}
	}

	private static Connection open(final Path file, final String format) throws SQLException {
		return DriverManager.getConnection("jdbc:ucanaccess://" + file.toAbsolutePath()
				+ ";immediatelyReleaseResources=true" + (file.toFile().exists() ? "" : ";newDatabaseVersion=" + format));
	}
}
