/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.db2.i.Db2IExternalTest.Fixture;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertResolver;

class Db2IBulkUpsertExternalTest {
	@Test
	void mergesTypedRowsAndPreservesTransactionOwnershipAndCleanup() throws Exception {
		try (var fixture = new Fixture(); var observer = new Fixture()) {
			fixture.connection.setHoldability(ResultSet.CLOSE_CURSORS_AT_COMMIT);
			fixture.connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
			fixture.prepareJournal();
			String name = fixture.name("UP") + " owner's table";
			String qualified = fixture.qualified(name);
			fixture.create("TABLE", name, "CREATE TABLE " + qualified + " (ID INTEGER NOT NULL PRIMARY KEY, "
					+ "\"Mixed name\" VARCHAR(80) CCSID 1208, AMOUNT DECIMAL(12,3) CHECK(AMOUNT>=0), "
					+ "FLAG BOOLEAN, PAYLOAD VARBINARY(12))");
			fixture.journal(name);
			try (var insert = fixture.connection.prepareStatement("INSERT INTO " + qualified
					+ " VALUES (?, ?, ?, ?, ?)")) {
				for (int id = 1; id <= 2; id++) {
					insert.setInt(1, id);
					insert.setString(2, id == 1 ? "old" : "stay");
					insert.setBigDecimal(3, new BigDecimal(id == 1 ? "1.250" : "2.500"));
					insert.setBoolean(4, id == 1);
					insert.setBytes(5, new byte[] {(byte) (id == 1 ? 0 : 255)});
					insert.executeUpdate();
				}
			}
			var table = fixture.readTable(name);
			String stage = fixture.name("STAGE");
			var options = BulkUpsertOption.builder().stagingTableName(stage)
					.bulkOption(BulkOption.builder().batchSize(1).build()).build();
			table.getRows().add(row -> {
				row.put("ID", 1); row.put("Mixed name", "更新\n日本語  ");
				row.put("AMOUNT", new BigDecimal("3.125")); row.put("FLAG", false); row.put("PAYLOAD", new byte[] {1});
			});
			table.getRows().add(row -> {
				row.put("ID", 3); row.put("Mixed name", null); row.put("AMOUNT", null);
				row.put("FLAG", true); row.put("PAYLOAD", new byte[0]);
			});
			assertEquals(2, BulkUpsertResolver.execute(fixture.connection, table, options));
			assertTrue(fixture.connection.getAutoCommit());
			try (var statement = observer.connection.createStatement();
					var rows = statement.executeQuery("SELECT \"Mixed name\",AMOUNT,FLAG,PAYLOAD FROM " + qualified + " WHERE ID=1")) {
				assertTrue(rows.next());
				assertEquals("更新\n日本語  ", rows.getString(1));
				assertEquals(new BigDecimal("3.125"), rows.getBigDecimal(2));
				assertFalse(rows.getBoolean(3));
				assertArrayEquals(new byte[] {1}, rows.getBytes(4));
			}
			var baseline = snapshot(observer, qualified);
			assertEquals(3, baseline.size());
			assertStageAbsent(fixture, stage);

			fixture.connection.setAutoCommit(false);
			try {
				fixture.sql("INSERT INTO " + qualified + " (ID,\"Mixed name\",AMOUNT,FLAG) VALUES (99,'caller pending',1,TRUE)");
				table.getRows().clear();
				table.getRows().add(row -> { row.put("ID", 2); row.put("Mixed name", "caller update"); });
				table.getRows().add(row -> { row.put("ID", 4); row.put("Mixed name", "caller insert"); });
				assertEquals(2, BulkUpsertResolver.execute(fixture.connection, table, options));
				assertFalse(fixture.connection.getAutoCommit());
				fixture.connection.rollback();
			} finally {
				fixture.connection.rollback();
				fixture.connection.setAutoCommit(true);
			}
			assertEquals(baseline, snapshot(observer, qualified), "Staging DDL must not commit caller-owned work");
			assertStageAbsent(fixture, stage);

			table.getRows().clear();
			table.getRows().add(row -> row.put("ID", 7));
			table.getRows().add(row -> row.put("ID", 7));
			var duplicate = assertThrows(IllegalArgumentException.class,
					() -> BulkUpsertResolver.execute(fixture.connection, table, options));
			assertEquals(0, duplicate.getSuppressed().length, "Duplicate failure should not hide cleanup failures");
			assertTrue(fixture.connection.getAutoCommit());
			assertEquals(baseline, snapshot(observer, qualified));
			assertStageAbsent(fixture, stage);

			table.getRows().clear();
			table.getRows().add(row -> { row.put("ID", 1); row.put("AMOUNT", new BigDecimal("9.000")); });
			table.getRows().add(row -> { row.put("ID", 5); row.put("AMOUNT", new BigDecimal("-1.000")); });
			var failure = assertThrows(SQLException.class,
					() -> BulkUpsertResolver.execute(fixture.connection, table, options));
			assertEquals("23513", failure.getSQLState(), failure.getMessage());
			assertEquals(0, failure.getSuppressed().length);
			assertTrue(fixture.connection.getAutoCommit());
			assertEquals(baseline, snapshot(observer, qualified));
			assertStageAbsent(fixture, stage);
		}
	}

	@Test
	void keyOnlyRowsAndExplicitByDefaultIdentityUseTheSharedPlan() throws Exception {
		try (var fixture = new Fixture()) {
			fixture.connection.setHoldability(ResultSet.CLOSE_CURSORS_AT_COMMIT);
			fixture.connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
			fixture.prepareJournal();
			String name = fixture.name("IDENT");
			fixture.create("TABLE", name, "CREATE TABLE " + fixture.qualified(name)
					+ " (ID INTEGER GENERATED BY DEFAULT AS IDENTITY NOT NULL PRIMARY KEY)");
			fixture.journal(name);
			var table = fixture.readTable(name);
			table.getRows().add(row -> row.put("ID", 10));
			table.getRows().add(row -> row.put("ID", 20));
			assertThrows(IllegalArgumentException.class,
					() -> BulkUpsertResolver.execute(fixture.connection, table, BulkUpsertOption.defaults()));
			var options = BulkUpsertOption.builder().stagingTableName(fixture.name("KEYSTAGE"))
					.bulkOption(BulkOption.builder().keepIdentity(true).build()).build();
			assertEquals(2, BulkUpsertResolver.execute(fixture.connection, table, options));
			assertEquals(0, BulkUpsertResolver.execute(fixture.connection, table, options), "Key-only matches have no UPDATE");
			assertStageAbsent(fixture, options.getStagingTableName());
		}
	}

	private static void assertStageAbsent(Fixture fixture, String stage) {
		var failure = assertThrows(SQLException.class,
				() -> fixture.sql("SELECT COUNT(*) FROM SESSION." + fixture.quote(stage)));
		assertEquals("42704", failure.getSQLState(), failure.getMessage());
	}

	private static List<String> snapshot(Fixture fixture, String qualified) throws SQLException {
		var result = new ArrayList<String>();
		try (var statement = fixture.connection.createStatement(); var rows = statement.executeQuery(
				"SELECT ID,\"Mixed name\",AMOUNT,FLAG,PAYLOAD FROM " + qualified + " ORDER BY ID")) {
			while (rows.next()) result.add(rows.getInt(1) + ":" + rows.getString(2) + ":" + rows.getBigDecimal(3)
					+ ":" + rows.getObject(4) + ":" + Arrays.toString(rows.getBytes(5)));
		}
		return result;
	}
}
