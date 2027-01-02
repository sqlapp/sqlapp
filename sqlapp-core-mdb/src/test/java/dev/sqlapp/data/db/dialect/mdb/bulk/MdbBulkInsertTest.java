/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mdb.bulk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkInsertResolver;
import dev.sqlapp.jdbc.bulk.BulkOption;
import dev.sqlapp.jdbc.bulk.GeneratedKeyCounterProvider;

class MdbBulkInsertTest {
	private static final BulkOption KEEP = BulkOption.builder().keepIdentity(true).batchSize(2).build();

	@TempDir
	Path directory;

	@Test
	void keepsAutoNumberValuesAndContinuesAfterThem() throws SQLException {
		try (var connection = connect(";newDatabaseVersion=V2010")) {
			execute(connection, "CREATE TABLE [受注 明細] (ID COUNTER PRIMARY KEY, NAME TEXT(50))");
			assertInstanceOf(MdbBulkInsertExecutor.class, BulkInsertResolver.resolve(connection));
			assertEquals(3, BulkInsertResolver.execute(connection, table(10, 20, 40), KEEP));
			assertEquals(1, BulkInsertResolver.execute(connection, table(99), BulkOption.defaults()));
			assertEquals(List.of("10:n10", "20:n20", "40:n40", "41:n99"), rows(connection));
			var dialect = DialectResolver.getInstance().getDialect(connection);
			assertTrue(GeneratedKeyCounterProvider.find(dialect).orElseThrow().followsInsertedKeys());
		}
		try (var connection = connect("")) {
			execute(connection, "INSERT INTO [受注 明細] (NAME) VALUES ('n')");
			assertEquals(List.of("10:n10", "20:n20", "40:n40", "41:n99", "42:n"), rows(connection));
		}
	}

	@Test
	void rollsBackAndNumbersAgainAfterAFailure() throws SQLException {
		try (var connection = connect(";newDatabaseVersion=V2010")) {
			execute(connection, "CREATE TABLE [受注 明細] (ID COUNTER PRIMARY KEY, NAME TEXT(50))");
			connection.setAutoCommit(false);
			assertThrows(SQLException.class, () -> BulkInsertResolver.execute(connection, table(5, 6, 6), KEEP));
			connection.rollback();
			assertEquals(List.of(), rows(connection));
			BulkInsertResolver.execute(connection, table(7), BulkOption.defaults());
			connection.commit();
			assertEquals(1, rows(connection).size());
			assertTrue(!rows(connection).contains("7:n7"), "AutoNumber is on again");
		}
	}

	private Connection connect(final String options) throws SQLException {
		return DriverManager.getConnection("jdbc:ucanaccess://" + directory.resolve("bulk.accdb").toAbsolutePath()
				+ ";immediatelyReleaseResources=true" + options);
	}

	private static Table table(final int... ids) {
		final Table table = new Table("受注 明細");
		final Column id = new Column("ID").setDataType(DataType.INT).setIdentity(true).setNotNull(true);
		table.getColumns().add(id);
		table.getColumns().add(new Column("NAME").setDataType(DataType.VARCHAR).setLength(50L));
		for (final int value : ids) {
			final var row = table.newRow();
			row.put("ID", value);
			row.put("NAME", "n" + value);
			table.getRows().add(row);
		}
		return table;
	}

	private static void execute(final Connection connection, final String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	private static List<String> rows(final Connection connection) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT ID, NAME FROM [受注 明細] ORDER BY ID")) {
			final List<String> result = new ArrayList<>();
			while (rows.next()) {
				result.add(rows.getInt(1) + ":" + rows.getString(2));
			}
			return result;
		}
	}
}
