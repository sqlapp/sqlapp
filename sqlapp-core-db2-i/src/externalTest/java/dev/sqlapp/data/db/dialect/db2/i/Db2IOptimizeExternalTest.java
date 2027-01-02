/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.db2.i.Db2IExternalTest.Fixture;
import dev.sqlapp.data.db.dialect.db2.i.sql.Db2IOptimizeTableFactory;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

class Db2IOptimizeExternalTest {
	@Test
	void reclaimsDeletedRecordsAndRetainsRowsAndIndexesInBothLockModes() throws Exception {
		try (var fixture = new Fixture()) {
			fixture.connection.setHoldability(ResultSet.CLOSE_CURSORS_AT_COMMIT);
			fixture.prepareJournal();
			for (boolean allowRead : new boolean[] { false, true }) {
				String name = fixture.name(allowRead ? "R" : "X") + " owner's table";
				String qualified = fixture.qualified(name);
				fixture.create("TABLE", name, "CREATE TABLE " + qualified
						+ " (ID INTEGER NOT NULL PRIMARY KEY, TXT VARCHAR(200) CCSID 1208)");
				fixture.journal(name);
				String index = fixture.name(allowRead ? "RI" : "XI");
				fixture.create("INDEX", index, "CREATE INDEX " + fixture.qualified(index) + " ON " + qualified + " (TXT)");
				try (var insert = fixture.connection.prepareStatement("INSERT INTO " + qualified + " VALUES (?, ?)")) {
					for (int i = 1; i <= 120; i++) {
						insert.setInt(1, i);
						insert.setString(2, "row-" + i + " 日本語  ");
						insert.addBatch();
					}
					insert.executeBatch();
				}
				fixture.sql("DELETE FROM " + qualified + " WHERE MOD(ID,2)=0");
				var before = rows(fixture, qualified);
				assertEquals(60, before.size());
				assertTrue(deletedRows(fixture, name) > 0);
				var registry = fixture.dialect.createSqlFactoryRegistry();
				registry.getOptions().setDecorateSchemaName(true);
				var table = new Table(name).setSchemaName(fixture.schema);
				var factory = (Db2IOptimizeTableFactory) registry.getSqlFactory(table, SqlType.OPTIMIZE);
				factory.setAllowRead(allowRead);
				fixture.sql(factory.createSql(table).getFirst().getSqlText());
				assertEquals(0, deletedRows(fixture, name));
				assertEquals(before, rows(fixture, qualified));
				try (var statement = fixture.connection.prepareStatement(
						"SELECT COUNT(*) FROM QSYS2.SYSINDEXES WHERE INDEX_SCHEMA=? AND INDEX_NAME=?")) {
					statement.setString(1, fixture.schema);
					statement.setString(2, index);
					try (var result = statement.executeQuery()) {
						assertTrue(result.next());
						assertEquals(1, result.getInt(1));
					}
				}
				String view = fixture.name(allowRead ? "RV" : "XV");
				fixture.create("VIEW", view, "CREATE VIEW " + fixture.qualified(view) + " AS SELECT * FROM " + qualified);
				for (String unsupported : List.of(view, fixture.name("ABSENT"))) {
					String sql = factory.createSql(new Table(unsupported).setSchemaName(fixture.schema)).getFirst().getSqlText();
					var failure = assertThrows(SQLException.class, () -> fixture.sql(sql));
					assertEquals("75000", failure.getSQLState(), failure.getMessage());
				}
			}
		}
	}

	private static long deletedRows(Fixture fixture, String name) throws SQLException {
		try (var statement = fixture.connection.prepareStatement("SELECT SUM(NUMBER_DELETED_ROWS)"
				+ " FROM QSYS2.SYSPARTITIONSTAT WHERE TABLE_SCHEMA=? AND TABLE_NAME=?")) {
			statement.setString(1, fixture.schema);
			statement.setString(2, name);
			try (var rows = statement.executeQuery()) {
				assertTrue(rows.next());
				long value = rows.getLong(1);
				assertFalse(rows.wasNull());
				return value;
			}
		}
	}

	private static List<String> rows(Fixture fixture, String qualified) throws SQLException {
		var result = new ArrayList<String>();
		try (var statement = fixture.connection.createStatement();
				var rows = statement.executeQuery("SELECT ID, TXT FROM " + qualified + " ORDER BY ID")) {
			while (rows.next()) result.add(rows.getInt(1) + ":" + rows.getString(2));
		}
		return result;
	}
}
