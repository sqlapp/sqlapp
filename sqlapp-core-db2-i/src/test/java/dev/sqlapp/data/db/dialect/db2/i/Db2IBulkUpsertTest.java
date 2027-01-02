/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.db2.Db2;
import dev.sqlapp.data.db.dialect.db2.i.bulk.Db2IBulkUpsertExecutor;
import dev.sqlapp.data.db.dialect.db2.i.bulk.Db2IBulkUpsertProvider;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkUpsertOption;

class Db2IBulkUpsertTest {
	@Test
	void createsSessionStageWithoutLuwOptions() throws Exception {
		var executor = new Exposed();
		String sql = executor.sql(List.of(new Column("A\"B").setDataType(DataType.INT)));
		assertEquals("DECLARE GLOBAL TEMPORARY TABLE SESSION.\"S\" AS (SELECT \"A\"\"B\" FROM \"T\""
				+ " WHERE 1 = 0) WITH NO DATA ON COMMIT PRESERVE ROWS", sql);
		assertTrue(executor.stagingUnavailable(connection(Connection.TRANSACTION_READ_COMMITTED)).isEmpty());
		assertFalse(new Db2IBulkUpsertProvider().supports(new Db2(null)));
		assertFalse(new Db2IBulkUpsertProvider().supports(null));
		assertEquals(List.of("BEGIN NOT ATOMIC DECLARE CONTINUE HANDLER FOR SQLSTATE '42704' BEGIN END; "
				+ "DROP TABLE SESSION.\"S\"; END"), executor.dropSql());
	}

	@Test
	void rejectsNoCommitBeforeTransactionOrDdlAndAlsoInStagedApi() throws Exception {
		var executor = new Exposed();
		var connection = connection(Connection.TRANSACTION_NONE);
		var table = new Table("T");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT));
		table.getConstraints().addPrimaryKeyConstraint("PK", "ID");
		assertTrue(executor.stagingUnavailable(connection).isPresent());
		assertEquals("25000", assertThrows(SQLException.class,
				() -> executor.execute(connection, table, BulkUpsertOption.defaults())).getSQLState());
		var staged = executor.stage(connection, table, BulkUpsertOption.defaults());
		assertEquals("25000", assertThrows(SQLException.class, staged::create).getSQLState());
		assertEquals("25000", assertThrows(SQLException.class, staged::apply).getSQLState());
	}

	private static Connection connection(int isolation) {
		return Db2I75Test.proxy(Connection.class, (proxy, method, args) -> {
			if (method.getName().equals("getTransactionIsolation")) return isolation;
			throw new AssertionError("Unexpected JDBC operation: " + method.getName());
		});
	}

	private static class Exposed extends Db2IBulkUpsertExecutor {
		Exposed() { super(new Db2I75()); }
		List<String> dropSql() { return dropStagingSql("SESSION.\"S\""); }
		String sql(List<Column> columns) {
			return createStagingSql("SESSION.\"S\"", "\"T\"", columns, BulkUpsertOption.defaults());
		}
	}
}
