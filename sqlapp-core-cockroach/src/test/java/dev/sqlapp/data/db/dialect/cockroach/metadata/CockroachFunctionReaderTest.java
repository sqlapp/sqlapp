/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.metadata;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.cockroach.CockroachDB;
import dev.sqlapp.data.parameter.ParametersContext;

class CockroachFunctionReaderTest {
	@Test
	void matchesProcedureDefinitionsByIdentityWithTwoQueries() {
		var queries = new AtomicInteger();
		String intDdl = "CREATE PROCEDURE public.p(x INT8) LANGUAGE SQL AS $$ SELECT 1; $$";
		String textDdl = "CREATE PROCEDURE public.p(x STRING) LANGUAGE SQL AS $$ SELECT 1; $$";
		var connection = connection(queries, List.of(List.of(102L, textDdl), List.of(101L, intDdl)));
		var result = new CockroachFunctionReader(new CockroachDB())
				.doGetAll(connection, new ParametersContext(), null);
		assertEquals(2, queries.get());
		assertEquals("p(int8)", result.getFirst().getSpecificName());
		assertEquals(List.of(intDdl), result.getFirst().getDefinition());
		assertEquals("p(text)", result.getLast().getSpecificName());
		assertEquals(List.of(textDdl), result.getLast().getDefinition());
	}

	@Test
	void rejectsMissingCompleteProcedureDefinition() {
		var connection = connection(new AtomicInteger(), List.of());
		var exception = assertThrows(IllegalStateException.class,
				() -> new CockroachFunctionReader(new CockroachDB())
						.doGetAll(connection, new ParametersContext(), null));
		assertTrue(exception.getMessage().contains("public.p(int8)"));
	}

	private static Connection connection(AtomicInteger queries, List<List<Object>> definitions) {
		return (Connection) Proxy.newProxyInstance(CockroachFunctionReaderTest.class.getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> switch (method.getName()) {
				case "createStatement" -> Proxy.newProxyInstance(CockroachFunctionReaderTest.class.getClassLoader(),
						new Class<?>[] { Statement.class }, (statement, operation, parameters) -> switch (operation.getName()) {
						case "executeQuery" -> {
							int query = queries.incrementAndGet();
							yield rows(query == 1 ? List.of(
									List.of("public", "p", 100101L, "p", "SELECT 1;", "int8"),
									List.of("public", "p", 100102L, "p", "SELECT 1;", "text")) : definitions);
						}
						case "close" -> null;
						default -> throw new AssertionError(operation.getName());
						});
				default -> throw new AssertionError(method.getName());
				});
	}

	private static ResultSet rows(List<List<Object>> values) {
		var position = new AtomicInteger(-1);
		return (ResultSet) Proxy.newProxyInstance(CockroachFunctionReaderTest.class.getClassLoader(),
				new Class<?>[] { ResultSet.class }, (proxy, method, args) -> switch (method.getName()) {
				case "next" -> position.incrementAndGet() < values.size();
				case "getString" -> values.get(position.get()).get((Integer) args[0] - 1).toString();
				case "getLong" -> ((Number) values.get(position.get()).get((Integer) args[0] - 1)).longValue();
				case "close" -> null;
				default -> throw new AssertionError(method.getName());
				});
	}
}
