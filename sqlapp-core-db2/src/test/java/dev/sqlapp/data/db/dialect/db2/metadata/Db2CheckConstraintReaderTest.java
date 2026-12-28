/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.metadata;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.Timestamp;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.JdbcQueryHandler;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

class Db2CheckConstraintReaderTest {
	@Test
	void bulkReadPreservesConfirmedAndUnknownEnforcement() {
		var reader = new Db2CheckConstraintReader(DialectResolver.getInstance().getDialect("DB2", 11, 5, null)) {
			int queries;

			@Override
			protected JdbcQueryHandler execute(Connection connection, SqlNode node, ParametersContext context,
					ResultSetNextHandler handler) {
				assertEquals(1, ++queries);
				try {
					for (int row = 0; row < 3; row++) {
						final int index = row;
						handler.handleResultSetNext(new ExResultSet(null) {
							@Override
							public String getString(String name) {
								return switch (name.toUpperCase(java.util.Locale.ROOT)) {
								case "SCHEMA_NAME" -> "APP";
								case "TABLE_NAME" -> "ITEMS" + index;
								case "CONSTRAINT_NAME" -> "POSITIVE";
								case "COLUMN_NAME" -> "ID";
								case "TEXT" -> "ID > 0";
								case "ENFORCED" -> index == 0 ? "Y" : index == 1 ? "N" : null;
								default -> null;
								};
							}

							@Override
							public Timestamp getTimestamp(String name) {
								return null;
							}
						});
					}
				} catch (java.sql.SQLException e) {
					throw new IllegalStateException(e);
				}
				return null;
			}
		};
		var checks = reader.doGetAll(null, new ParametersContext(), null);
		assertEquals(3, checks.size());
		assertEquals(true, checks.get(0).getEnforced());
		assertEquals(false, checks.get(1).getEnforced());
		assertNull(checks.get(2).getEnforced());
	}
}
