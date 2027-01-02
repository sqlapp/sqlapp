/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlite.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.jdbc.JdbcUtils;

class SqliteJdbcMetaDataTest {
	@Test
	void reportsTheSchemaMainAndEveryPrimaryKey() throws SQLException {
		try (var connection = DriverManager.getConnection("jdbc:sqlite::memory:");
				var statement = connection.createStatement()) {
			statement.execute("CREATE TABLE \"it's\" (ID INTEGER PRIMARY KEY, T TEXT)");
			statement.execute("CREATE TABLE P (B INT NOT NULL, A INT, PRIMARY KEY (B ASC, A DESC))");
			statement.execute("CREATE TABLE N (A INT REFERENCES P (A))");
			final DatabaseMetaData metadata = JdbcUtils.metaData(connection);
			assertEquals(false, JdbcUtils.catalogsAreSchemas(metadata));
			assertEquals(List.of("main"), values(metadata.getSchemas(), "TABLE_SCHEM"));
			assertEquals(List.of("main"), values(metadata.getSchemas(null, "MA%"), "TABLE_SCHEM"));
			assertEquals(List.of(), values(metadata.getSchemas(null, "x"), "TABLE_SCHEM"));
			assertEquals(List.of("main"), values(metadata.getTables(null, "main", "P", null), "TABLE_SCHEM"));
			assertEquals(List.of("ID"), values(metadata.getPrimaryKeys(null, "main", "it's"), "COLUMN_NAME"));
			assertEquals(List.of("A", "B"), values(metadata.getPrimaryKeys(null, "main", "P"), "COLUMN_NAME"));
			assertEquals(List.of("2", "1"), values(metadata.getPrimaryKeys(null, "main", "P"), "KEY_SEQ"));
			assertEquals(List.of(), values(metadata.getPrimaryKeys(null, "main", "N"), "COLUMN_NAME"));
			try (ResultSet rows = metadata.getColumns(null, "main", "it's", "%")) {
				rows.next();
				assertEquals(DatabaseMetaData.columnNoNulls, rows.getInt("NULLABLE"));
				rows.next();
				assertEquals(DatabaseMetaData.columnNullable, rows.getInt("NULLABLE"));
			}
		}
	}

	private static List<String> values(final ResultSet rows, final String label) throws SQLException {
		try (rows) {
			final List<String> result = new ArrayList<>();
			while (rows.next()) {
				result.add(rows.getString(label));
			}
			return result;
		}
	}
}
