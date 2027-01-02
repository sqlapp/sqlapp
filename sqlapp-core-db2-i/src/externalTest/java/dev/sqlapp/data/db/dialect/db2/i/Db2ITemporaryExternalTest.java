/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.db2.i.Db2IExternalTest.Fixture;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.IdentityGenerationType;
import dev.sqlapp.data.schemas.Table;

class Db2ITemporaryExternalTest {
	@Test
	void sessionIsolationCommitPoliciesAndClearWithoutIdentityRestart() throws Exception {
		try (var owner = new Fixture(); var other = new Fixture()) {
			for (var connection : new Connection[] { owner.connection, other.connection }) {
				connection.setHoldability(ResultSet.CLOSE_CURSORS_AT_COMMIT);
				connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
				connection.setAutoCommit(false);
			}
			for (boolean preserve : new boolean[] { true, false }) {
				var table = new Table(owner.name("T") + (preserve ? " keep" : " delete")).setSchemaName("IGNORED");
				table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true)
						.setIdentity(true).setIdentityGenerationType(IdentityGenerationType.ByDefault));
				table.getColumns().add(new Column("TXT").setDataType(DataType.VARCHAR).setLength(20));
				table.getIndexes().add(index -> {
					index.setName(owner.name("UX"));
					index.setUnique(true);
					index.getColumns().add("ID");
				});
				table.getIndexes().add(index -> {
					index.setName(owner.name("IX") + " quoted");
					index.getColumns().add("TXT");
				});
				String before = table.asXml();
				try (var first = new Temporary(owner, table, preserve); var second = new Temporary(other, table, preserve)) {
					owner.connection.commit();
					other.connection.commit();
					var duplicate = assertThrows(SQLException.class, () -> owner.sql(first.registry
							.createSqlRequired(table, SqlType.CREATE_TEMPORARY).getFirst().getSqlText()));
					assertEquals("42710", duplicate.getSQLState(), duplicate.getMessage());
					owner.sql("INSERT INTO " + first.name + " (TXT) VALUES ('owner')");
					other.sql("INSERT INTO " + second.name + " (TXT) VALUES ('other')");
					assertEquals(1, scalar(owner, "SELECT COUNT(*) FROM " + first.name + " WHERE TXT='owner'"));
					assertEquals(0, scalar(other, "SELECT COUNT(*) FROM " + second.name + " WHERE TXT='owner'"));
					owner.connection.commit();
					assertEquals(preserve ? 1 : 0, scalar(owner, "SELECT COUNT(*) FROM " + first.name));
					assertEquals(1, scalar(other, "SELECT COUNT(*) FROM " + second.name));
					for (var operation : first.registry.createSqlRequired(table, SqlType.TRUNCATE_TEMPORARY))
						owner.sql(operation.getSqlText());
					assertEquals(0, scalar(owner, "SELECT COUNT(*) FROM " + first.name));
					owner.sql("INSERT INTO " + first.name + " (TXT) VALUES ('after clear')");
					assertEquals(2, scalar(owner, "SELECT ID FROM " + first.name));
					assertEquals(before, table.asXml());
				}
			}
		}
	}

	private static int scalar(Fixture fixture, String sql) throws SQLException {
		try (var statement = fixture.connection.createStatement(); var rows = statement.executeQuery(sql)) {
			assertTrue(rows.next());
			return rows.getInt(1);
		}
	}

	private static class Temporary implements AutoCloseable {
		final Fixture fixture;
		final SqlFactoryRegistry registry;
		final String name;
		boolean declared;

		Temporary(Fixture fixture, Table table, boolean preserve) throws SQLException {
			this.fixture = fixture;
			registry = fixture.dialect.createSqlFactoryRegistry();
			registry.getTableOptions().setTemporaryTableNamePrefix(t -> "P_");
			registry.getTableOptions().setTemporaryTableNameSuffix(t -> "_S");
			registry.getTableOptions().setTempTableOnCommitPreserveRows(preserve);
			name = fixture.dialect.getTemporaryTableName(table, "P_", "_S", true);
			try {
				for (var operation : registry.createSqlRequired(table, SqlType.CREATE_TEMPORARY)) {
					fixture.sql(operation.getSqlText());
					if (operation.getSqlType() == SqlType.CREATE_TEMPORARY) declared = true;
				}
			} catch (SQLException | RuntimeException e) {
				try { close(); } catch (SQLException cleanup) { e.addSuppressed(cleanup); }
				throw e;
			}
		}

		@Override
		public void close() throws SQLException {
			if (declared) {
				fixture.sql("DROP TABLE " + name);
				declared = false;
			}
		}
	}
}
