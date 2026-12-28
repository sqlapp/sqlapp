package dev.sqlapp.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.DataException;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.Table;

class DbUtilsReadTableTest {

	@Test
	void tableHasNoJdbcReadingConstructorsOrMethods() {
		for (Constructor<?> constructor : Table.class.getDeclaredConstructors()) {
			for (Class<?> param : constructor.getParameterTypes()) {
				assertFalse(Connection.class.isAssignableFrom(param) || ResultSet.class.isAssignableFrom(param),
						() -> "Table constructor should not accept JDBC types: " + constructor);
			}
		}
		for (Method method : Table.class.getDeclaredMethods()) {
			for (Class<?> param : method.getParameterTypes()) {
				assertFalse(Connection.class.isAssignableFrom(param) || ResultSet.class.isAssignableFrom(param),
						() -> "Table method should not accept JDBC types: " + method);
			}
		}
	}

	@Test
	void readTableDataCreatesNamedColumnsAndReadsRows() {
		final Table table = new Table("ITEMS");
		table.setDialect(DialectResolver.getInstance().getDefaultDialect());
		final ResultSet rs = stubResultSet(null, List.of(new Object[] { 1, "alpha" }, new Object[] { 2, "beta" }),
				false, new AtomicBoolean());

		DbUtils.readTableData(rs, table);

		assertEquals(2, table.getColumns().size());
		assertEquals("ID", table.getColumns().get(0).getName());
		assertEquals("NAME", table.getColumns().get(1).getName());
		assertEquals(2, table.getRows().size());
		assertEquals(Integer.valueOf(1), table.getRows().get(0).get("ID"));
		assertEquals("beta", table.getRows().get(1).get("NAME"));
	}

	@Test
	void readTableDataStreamsToRowHandlerAndDoesNotCloseCallerResultSetOnError() {
		final Table table = new Table("ITEMS");
		table.setDialect(DialectResolver.getInstance().getDefaultDialect());
		final AtomicBoolean closed = new AtomicBoolean(false);
		final ResultSet rs = stubResultSet(null, List.<Object[]>of(new Object[] { 1, "alpha" }), true, closed);
		final List<Row> received = new ArrayList<>();

		assertThrows(DataException.class, () -> DbUtils.readTableData(rs, table, received::add));
		assertEquals(1, received.size());
		assertEquals("alpha", received.getFirst().get("NAME"));
		assertFalse(closed.get(), "readTableData must not close a caller-owned ResultSet");
	}

	@Test
	void readTableFromConnectionReadsMetadataAndRows() {
		final Table table = new Table("ITEMS");
		table.setDialect(DialectResolver.getInstance().getDefaultDialect());
		final List<String> executedSql = new ArrayList<>();
		final Connection connection = stubConnection(executedSql,
				List.of(new Object[] { 10, "ten" }, new Object[] { 20, "twenty" }));

		DbUtils.readTable(connection, table);

		assertEquals(1, executedSql.size());
		assertTrue(executedSql.getFirst().toUpperCase().contains("SELECT"));
		assertEquals(2, table.getColumns().size());
		assertEquals(2, table.getRows().size());
		assertEquals(Integer.valueOf(10), table.getRows().get(0).get("ID"));
		assertEquals("twenty", table.getRows().get(1).get("NAME"));
	}

	private static Connection stubConnection(final List<String> executedSql, final List<Object[]> rows) {
		final Connection[] connRef = new Connection[1];
		final DatabaseMetaData dbMeta = (DatabaseMetaData) Proxy.newProxyInstance(
				DatabaseMetaData.class.getClassLoader(), new Class<?>[] { DatabaseMetaData.class },
				(proxy, method, args) -> switch (method.getName()) {
				case "getDatabaseProductName" -> "Standard";
				case "getDatabaseProductVersion" -> "1.0";
				case "getDatabaseMajorVersion" -> 1;
				case "getDatabaseMinorVersion" -> 0;
				case "getPrimaryKeys" -> emptyResultSet();
				default -> defaultValue(method.getReturnType());
				});
		final Connection connection = (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> switch (method.getName()) {
				case "getMetaData" -> dbMeta;
				case "createStatement" -> stubStatement(connRef[0], executedSql, rows);
				case "close" -> null;
				default -> defaultValue(method.getReturnType());
				});
		connRef[0] = connection;
		return connection;
	}

	private static Statement stubStatement(final Connection connection, final List<String> executedSql,
			final List<Object[]> rows) {
		final Statement[] stmtRef = new Statement[1];
		final Statement statement = (Statement) Proxy.newProxyInstance(Statement.class.getClassLoader(),
				new Class<?>[] { Statement.class }, (proxy, method, args) -> switch (method.getName()) {
				case "getConnection" -> connection;
				case "executeQuery" -> {
					executedSql.add((String) args[0]);
					yield stubResultSet(stmtRef[0], rows, false, new AtomicBoolean());
				}
				case "close" -> null;
				default -> defaultValue(method.getReturnType());
				});
		stmtRef[0] = statement;
		return statement;
	}

	private static ResultSet stubResultSet(final Statement statement, final List<Object[]> rows,
			final boolean failAfterRows, final AtomicBoolean closed) {
		final int[] cursor = { -1 };
		final ResultSetMetaData rsMeta = (ResultSetMetaData) Proxy.newProxyInstance(
				ResultSetMetaData.class.getClassLoader(), new Class<?>[] { ResultSetMetaData.class },
				(proxy, method, args) -> switch (method.getName()) {
				case "getColumnCount" -> 2;
				case "getColumnLabel", "getColumnName" -> ((Integer) args[0]) == 1 ? "ID" : "NAME";
				case "getColumnType" -> ((Integer) args[0]) == 1 ? Types.INTEGER : Types.VARCHAR;
				case "getColumnTypeName" -> ((Integer) args[0]) == 1 ? "INTEGER" : "VARCHAR";
				case "getPrecision" -> ((Integer) args[0]) == 1 ? 10 : 50;
				case "getScale" -> 0;
				case "getTableName" -> "ITEMS";
				case "isNullable" -> ResultSetMetaData.columnNullable;
				default -> defaultValue(method.getReturnType());
				});
		return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[] { ResultSet.class },
				(proxy, method, args) -> switch (method.getName()) {
				case "getStatement" -> statement;
				case "getMetaData" -> rsMeta;
				case "next" -> {
					cursor[0]++;
					if (cursor[0] < rows.size()) {
						yield true;
					}
					if (failAfterRows) {
						throw new SQLException("boom");
					}
					yield false;
				}
				case "getObject" -> rows.get(cursor[0])[((Integer) args[0]) - 1];
				case "close" -> {
					closed.set(true);
					yield null;
				}
				default -> defaultValue(method.getReturnType());
				});
	}

	private static ResultSet emptyResultSet() {
		return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[] { ResultSet.class },
				(proxy, method, args) -> switch (method.getName()) {
				case "next" -> false;
				case "close" -> null;
				default -> defaultValue(method.getReturnType());
				});
	}

	private static Object defaultValue(final Class<?> returnType) {
		if (returnType == boolean.class) {
			return false;
		}
		if (returnType == int.class) {
			return 0;
		}
		if (returnType == long.class) {
			return 0L;
		}
		return null;
	}
}
