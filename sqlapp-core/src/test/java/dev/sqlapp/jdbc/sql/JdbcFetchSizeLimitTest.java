/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;

class JdbcFetchSizeLimitTest {
	private final Dialect unlimited = new Dialect(() -> null) { };
	private final Dialect limited = new Dialect(() -> null) {
		@Override public int getMaxFetchSize() { return 3; }
	};

	@Test
	void streamingCapsOnlyTheUpperBoundAndKeepsDriverHints() throws Exception {
		var actual = new AtomicInteger();
		var statement = statement(actual);
		assertEquals(Integer.MAX_VALUE, unlimited.getMaxFetchSize());
		unlimited.setFetchSizeForStream(statement, 10000);
		assertEquals(10000, actual.get());
		for (int requested : new int[] { 10000, 2, 0, Integer.MIN_VALUE }) {
			limited.setFetchSizeForStream(statement, requested);
			assertEquals(requested > 3 ? 3 : requested, actual.get());
		}
	}

	@Test
	void parameterCollectionsKeepTheRequestButApplyTheDialectLimit() throws Exception {
		var actual = new AtomicInteger();
		for (Dialect dialect : new Dialect[] { limited, unlimited, null }) {
			var parameters = new SqlParameterCollection(dialect);
			parameters.setFetchSize(10000);
			JdbcHandlerUtils.setStatementParameters(parameters, statement(actual));
			assertEquals(dialect == limited ? 3 : 10000, actual.get());
			assertEquals(10000, parameters.getFetchSize());
		}
	}

	@Test
	void queryHandlerUsesItsDialectOrTheEvaluatedSqlDialect() throws Exception {
		var actual = new AtomicInteger();
		var statement = statement(actual);
		var connection = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> {
					if (method.getName().equals("prepareStatement")) return statement;
					throw new AssertionError("Unexpected JDBC call: " + method.getName());
				});
		var handler = new JdbcHandler((dev.sqlapp.jdbc.sql.node.SqlNode) null);
		var parameters = new SqlParameterCollection(limited);
		parameters.setFetchSize(10000);
		handler.getStatement(connection, parameters, null);
		assertEquals(3, actual.get());
		parameters.setDialect(null);
		handler.setDialect(limited);
		handler.getStatement(connection, parameters, null);
		assertEquals(3, actual.get());
		handler.setDialect(unlimited);
		handler.getStatement(connection, parameters, null);
		assertEquals(10000, actual.get());
	}

	private PreparedStatement statement(AtomicInteger actual) {
		return (PreparedStatement) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { PreparedStatement.class }, (proxy, method, args) -> {
					if (method.getName().equals("setFetchSize")) actual.set((Integer) args[0]);
					else if (!method.getName().equals("setFetchDirection"))
						throw new AssertionError("Unexpected JDBC call: " + method.getName());
					return null;
				});
	}
}
