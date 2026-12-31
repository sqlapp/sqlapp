/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.tidb;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;

/** Opt-in real-engine checks; normal unit tests never start this fixture. */
class TiDbAlterRegressionIntegrationTest {
	@Test
	void preservesDisabledChecksAndAppliesIndexAndEnforcementChanges() throws Exception {
		String database = TiDbTestServer.createDatabase("ti_alter_");
		try (var connection = TiDbTestServer.connect(database, null); var statement = connection.createStatement()) {
			statement.execute("CREATE TABLE events (id INT, value INT, CONSTRAINT positive CHECK (id > 0) NOT ENFORCED, INDEX ix(id))");
			statement.executeUpdate("INSERT INTO events VALUES (-1, 10)");
			var dialect = DialectResolver.getInstance().getDialect(connection);
			var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(database);
			reader.setObjectName("events");
			var original = reader.getAllFull(connection).getFirst();
			assertEquals(Boolean.FALSE, original.getConstraints().get("positive").getEnforced());
			var copy = original.clone().setName("events_copy");
			copy.getConstraints().get("positive").setName("positive_copy");
			for (var sql : dialect.createSqlFactoryRegistry().createSql(copy, SqlType.CREATE)) statement.execute(sql.getSqlText());
			statement.executeUpdate("INSERT INTO events_copy VALUES (-1, 10)");
			var target = original.clone();
			target.getIndexes().get("ix").getColumns().clear();
			target.getIndexes().get("ix").getColumns().add(target.getColumns().get("value"));
			for (var sql : dialect.createSqlFactoryRegistry().createSql(original.diff(target))) statement.execute(sql.getSqlText());
			var reread = reader.getAllFull(connection).getFirst();
			assertEquals("value", reread.getIndexes().get("ix").getColumns().getFirst().getName());
			target = reread.clone();
			target.getConstraints().get("positive").setEnforced(true);
			var enabling = dialect.createSqlFactoryRegistry().createSql(reread.diff(target));
			assertEquals(1, enabling.size());
			assertThrows(java.sql.SQLException.class, () -> statement.execute(enabling.getFirst().getSqlText()));
			statement.executeUpdate("DELETE FROM events");
			statement.execute(enabling.getFirst().getSqlText());
			assertThrows(java.sql.SQLException.class, () -> statement.executeUpdate("INSERT INTO events VALUES (-1, 20)"));
			assertEquals(Boolean.TRUE, reader.getAllFull(connection).getFirst().getConstraints().get("positive").getEnforced());
		} finally {
			TiDbTestServer.dropDatabase(database);
		}
	}
}
