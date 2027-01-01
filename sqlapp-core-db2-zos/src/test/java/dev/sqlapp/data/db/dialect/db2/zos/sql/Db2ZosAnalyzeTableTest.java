/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.zos.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/** Generated text and return code handling only; no Db2 for z/OS server was used. */
class Db2ZosAnalyzeTableTest {
	private final List<String> calls = new ArrayList<>();

	private static Dialect dialect(int major) {
		return DialectResolver.getInstance().getDialect("db2-zos", major, 0);
	}

	private static Db2ZosAnalyzeTableFactory factory(int major) {
		return (Db2ZosAnalyzeTableFactory) dialect(major).createSqlFactoryRegistry().getSqlFactory(new Table("T"),
				SqlType.ANALYZE);
	}

	@ParameterizedTest
	@ValueSource(ints = { 12, 13 })
	void callsTheRunstatsUtility(int major) throws Exception {
		var factory = factory(major);
		var table = new Table("It'em_1").setSchemaName("My S");
		var before = table.asXml();
		var operation = factory.createSql(table).getFirst();
		assertEquals(SqlType.ANALYZE, operation.getSqlType());
		String sql = operation.getSqlText();
		assertTrue(sql.matches("(?s)CALL SYSPROC\\.DSNUTILU\\('SQLAPP\\.[0-9A-F]{8}', 'NO', '.*', \\?\\)"), sql);
		assertTrue(sql.endsWith("'LISTDEF SQLAPP INCLUDE TABLESPACES TABLE \"My S\".\"It''em_1\""
				+ " RUNSTATS TABLESPACE LIST SQLAPP TABLE(ALL) INDEX(ALL)', ?)"), sql);
		factory.setSamplePercent(25);
		factory.setIndexes(false);
		assertTrue(factory.createSql(table).getFirst().getSqlText().endsWith(" TABLE(ALL) SAMPLE 25', ?)"));
		assertEquals(before, table.asXml());
		for (int value : new int[] { 0, -1, 101 })
			assertThrows(IllegalArgumentException.class, () -> factory.setSamplePercent(value));
	}

	@Test
	void usesOneUtilityIdPerTable() {
		var factory = factory(13);
		String first = id(factory, "S", "A");
		assertEquals(first, id(factory, "S", "A"));
		assertNotEquals(first, id(factory, "S", "B"));
		assertNotEquals(first, id(factory, "S2", "A"));
	}

	private static String id(Db2ZosAnalyzeTableFactory factory, String schema, String name) {
		return factory.createSql(new Table(name).setSchemaName(schema)).getFirst().getSqlText().split("'")[1];
	}

	@Test
	void rejectsNamesThatTheUtilityCannotAddress() {
		var factory = factory(13);
		for (var table : List.of(new Table().setSchemaName("S"), new Table("T"), new Table("T").setSchemaName(" ")))
			assertThrows(IllegalArgumentException.class, () -> factory.createSql(table));
		for (String name : List.of("A%", "A?", "A*", "A\"B", "A\nB")) {
			assertThrows(IllegalArgumentException.class, () -> factory.createSql(new Table(name).setSchemaName("S")));
			assertThrows(IllegalArgumentException.class, () -> factory.createSql(new Table("T").setSchemaName(name)));
		}
	}

	@Test
	void returnsTheUtilityOutput() throws Exception {
		var table = new Table("T").setSchemaName("S");
		for (int code : new int[] { 0, 4 }) {
			calls.clear();
			var result = new Db2ZosUtilityExecutor(dialect(13)).analyze(connection(code), table);
			assertEquals(code, result.returnCode());
			assertEquals(List.of("DSNU050I RUNSTATS", "DSNU010I DONE"), result.output());
			assertEquals(List.of(factory(13).createSql(table).getFirst().getSqlText(), "out 1 " + Types.INTEGER,
					"close result", "close statement"), calls);
		}
	}

	@Test
	void failsOnTheReturnCodeBecauseTheProcedureDoesNotThrow() {
		var table = new Table("T").setSchemaName("S");
		var executor = new Db2ZosUtilityExecutor(dialect(12));
		var failure = assertThrows(SQLException.class, () -> executor.analyze(connection(8), table));
		assertEquals(8, failure.getErrorCode());
		assertTrue(failure.getMessage().contains("return code 8"), failure.getMessage());
		assertTrue(failure.getMessage().contains("DSNU010I DONE"), failure.getMessage());
		assertThrows(SQLException.class, () -> executor.analyze(connection(null), table));
		assertTrue(calls.contains("close statement"));
	}

	@Test
	void runsUtilityCallsOnly() {
		var executor = new Db2ZosUtilityExecutor(dialect(13));
		for (String sql : List.of("DELETE FROM T", "CALL SYSPROC.DSNUTILU('A', 'NO', 'B', 0)"))
			assertThrows(IllegalArgumentException.class,
					() -> executor.execute(connection(0), new SqlOperation(sql, SqlType.ANALYZE)));
		assertTrue(calls.isEmpty());
	}

	private Connection connection(Integer returnCode) {
		var lines = List.of("DSNU050I RUNSTATS   ", "DSNU010I DONE");
		int[] row = { -1 };
		var result = proxy(ResultSet.class, (proxy, method, args) -> switch (method.getName()) {
		case "next" -> ++row[0] < lines.size();
		case "getString" -> args[0].equals(2) ? lines.get(row[0]) : fail("SYSPRINT text is column 2");
		case "close" -> calls.add("close result") ? null : null;
		default -> throw new UnsupportedOperationException(method.getName());
		});
		var statement = proxy(CallableStatement.class, (proxy, method, args) -> switch (method.getName()) {
		case "registerOutParameter" -> calls.add("out " + args[0] + " " + args[1]) ? null : null;
		case "execute" -> true;
		case "getMoreResults" -> false;
		case "getResultSet" -> result;
		case "getInt" -> returnCode == null ? 0 : returnCode;
		case "wasNull" -> returnCode == null;
		case "close" -> calls.add("close statement") ? null : null;
		default -> throw new UnsupportedOperationException(method.getName());
		});
		return proxy(Connection.class, (proxy, method, args) -> {
			assertEquals("prepareCall", method.getName());
			calls.add((String) args[0]);
			return statement;
		});
	}

	private static <T> T proxy(Class<T> type, InvocationHandler handler) {
		return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
	}
}
