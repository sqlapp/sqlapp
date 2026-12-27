/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.metadata;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.Connection;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.vertica.metadata.VerticaCheckConstraintReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.*;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.*;
import dev.sqlapp.jdbc.sql.node.SqlNode;

class VerticaCheckConstraintReaderTest {
	private static class Reader extends VerticaCheckConstraintReader {
		int queries;

		Reader(int major, int minor) {
			super(DialectResolver.getInstance().getDialect("Vertica", major, minor, 0));
		}

		@Override
		protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
			queries++;
			try {
				for (int i = 0; i < 2; i++) {
					final int id = i;
					h.handleResultSetNext(new ExResultSet(null) {
						@Override
						public String getString(String name) {
							return switch (name.toUpperCase(java.util.Locale.ROOT)) {
							case "TABLE_SCHEMA" -> "app";
							case "TABLE_NAME" -> "items" + id;
							case "CONSTRAINT_NAME" -> "positive";
							case "PREDICATE" -> "amount > " + id;
							default -> null;
							};
						}

						@Override
						public boolean getBoolean(String name) {
							return id == 0;
						}

						@Override
						public boolean wasNull() {
							return false;
						}
					});
				}
			} catch (java.sql.SQLException e) {
				throw new IllegalStateException(e);
			}
			return null;
		}
	}

	@Test
	void bulkChecksRetainExecutablePredicateAndEnforcementThroughXml() throws Exception {
		for (int major : new int[] { 7, 8, 11, 25 }) {
			Reader reader = new Reader(major, major == 7 ? 2 : 0);
			var checks = reader.doGetAll(null, new ParametersContext(), null);
			assertEquals(1, reader.queries);
			assertEquals(2, checks.size());
			for (int i = 0; i < 2; i++) {
				var check = checks.get(i);
				Table table = new Table(check.getTableName());
				table.setSchemaName(check.getSchemaName());
				table.getConstraints().add(check);
				Table restored = SchemaUtils.readXml(new java.io.StringReader(table.asXml()));
				var restoredCheck = restored.getConstraints().getCheckConstraints().get(0);
				assertEquals("amount > " + i, restoredCheck.getExpression());
				assertEquals(i == 0, restoredCheck.getEnforced());
				String sql = DialectResolver.getInstance().getDialect("Vertica", major, major == 7 ? 2 : 0, 0)
						.createSqlFactoryRegistry().createSql(restored, dev.sqlapp.data.db.sql.SqlType.CREATE).get(0)
						.getSqlText();
				assertTrue(sql.contains("amount > " + i), sql);
				assertTrue(sql.contains(i == 0 ? "ENABLED" : "DISABLED"), sql);
			}
		}
	}
}
