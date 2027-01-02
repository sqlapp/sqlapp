/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.metadata.IndexReader;
import dev.sqlapp.data.db.metadata.TableReader;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;

/** The shared fill factor and index size in every dialect that supports them. */
class FillFactorDialectTest {
	@ParameterizedTest
	@CsvSource(delimiter = '|', value = { //
			"PostgreSQL|9|0|WITH ( FILLFACTOR = 70 )|WITH (fillfactor = 70)",
			"PostgreSQL|11|0|WITH ( FILLFACTOR = 70 )|WITH (fillfactor = 70)",
			"PostgreSQL|18|0|WITH ( FILLFACTOR = 70 )|WITH (fillfactor = 70)",
			"Microsoft SQL Server|8|0|WITH FILLFACTOR = 70|WITH FILLFACTOR = 70",
			"Microsoft SQL Server|9|0|FILLFACTOR = 70|WITH (FILLFACTOR = 70)",
			"Microsoft SQL Server|16|0|FILLFACTOR = 70|WITH (FILLFACTOR = 70)",
			"Oracle|10|2|PCTFREE 30|USING INDEX PCTFREE 30", "Oracle|19|0|PCTFREE 30|USING INDEX PCTFREE 30",
			"DB2|11|1|PCTFREE 30|",
			"Adaptive Server Enterprise|16|0|WITH FILLFACTOR = 70|WITH FILLFACTOR = 70",
			"Informix|14|10|FILLFACTOR 70|", "HDB|2|0|FILLFACTOR 70|",
			"MySQL|8|0||" })
	void writesTheFillFactor(String product, int major, int minor, String indexClause, String keyClause) {
		Dialect dialect = DialectResolver.getInstance().getDialect(product, major, minor);
		Table table = table();
		table.setDialect(dialect);
		Index index = table.getIndexes().get("IX");
		assertClause(null, sql(dialect, index));
		index.setFillFactor(70);
		assertClause(indexClause, sql(dialect, index));
		index.setFillFactor(null);
		UniqueConstraint key = new UniqueConstraint("PK", true, table.getColumns().get("ID"));
		table.getConstraints().add(key);
		assertClause(null, sql(dialect, table));
		key.setFillFactor(70);
		assertClause(keyClause, sql(dialect, table));
	}

	private static void assertClause(String expected, String sql) {
		if (expected == null) {
			assertFalse(sql.matches("(?is).*(fillfactor|pctfree).*"), sql);
		} else {
			assertTrue(sql.contains(expected), sql);
			assertEquals(1, sql.split("(?i)fillfactor|pctfree", -1).length - 1, sql);
		}
	}

	private static String sql(Dialect dialect, dev.sqlapp.data.schemas.DbCommonObject<?> object) {
		return String.join(";", dialect.createSqlFactoryRegistry().createSql(object, SqlType.CREATE).stream()
				.map(o -> o.getSqlText()).toList()).replaceAll("\\s+", " ");
	}

	private static Table table() {
		Table table = new Table("T");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("V").setDataType(DataType.INT));
		table.getIndexes().add(new Index("IX", table.getColumns().get("V")));
		return table;
	}

	@Test
	void oracleRebuildsForAChangedFillFactor() {
		Dialect dialect = DialectResolver.getInstance().getDialect("Oracle", 19, 0);
		Table before = table();
		Table after = table();
		after.getIndexes().get("IX").setFillFactor(70);
		assertEquals(List.of("ALTER INDEX IX REBUILD PCTFREE 30"), alter(dialect, before, after));
		assertEquals(List.of("ALTER INDEX IX REBUILD PCTFREE 10"), alter(dialect, after, before));
	}

	private static List<String> alter(Dialect dialect, Table before, Table after) {
		return dialect.createSqlFactoryRegistry()
				.createSql(before.getIndexes().get("IX").diff(after.getIndexes().get("IX"))).stream()
				.map(o -> o.getSqlText()).toList();
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = { //
			"PostgreSQL|16|0|index_options|{fillfactor=70}|70|relpages",
			"PostgreSQL|8|4|index_options|{fillfactor=70}|70|relpages",
			"Microsoft SQL Server|8|0|fill_factor|70|70|si.used", "Microsoft SQL Server|8|0|fill_factor|0||si.used",
			"Microsoft SQL Server|16|0|fill_factor|70|70|used_pages", //
			"Oracle|19|0|PCT_FREE|30|70|LEAF_BLOCKS", "Oracle|19|0|PCT_FREE|10||LEAF_BLOCKS",
			"DB2|11|1|PCTFREE|30|70|NLEAF", "DB2|11|1|PCTFREE|-1||NLEAF", "DB2|10|1|PCTFREE|10|90|NLEAF",
			"Adaptive Server Enterprise|16|0|fill_factor|70|70|used_pages",
			"HDB|2|0|BTREE_FILL_FACTOR|70|70|", "HDB|2|0|BTREE_FILL_FACTOR|90||" })
	void readsTheFillFactorAndTheSize(String product, int major, int minor, String column, String value,
			Integer expected, String sizeSource) throws Exception {
		Dialect dialect = DialectResolver.getInstance().getDialect(product, major, minor);
		List<String> queries = new ArrayList<>();
		Map<String, Object> row = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
		row.putAll(Map.of("schema_name", "S", "table_schema", "S", "table_name", "T", "index_name", "IX",
				"column_name", "V", "index_type", "NORMAL", "data_length", 8192L));
		row.put(column, column.equals("index_options") ? new String[] { "fillfactor=70" } : value);
		row.putAll(Map.of("UNIQUERULE", "D", "COLORDER", "A", "INDEXTYPE", "REG", "type_full", "minmax", "expr", "V",
				"granularity", "1", "ORDERING", "A", "INDEX_COLUMNS", "V", "definition",
				"CREATE INDEX ix ON s.t USING btree (v)"));
		var access = TableReader.class.getDeclaredMethod("getIndexReader");
		access.setAccessible(true);
		var reader = (IndexReader) access.invoke(dialect.getCatalogReader().getSchemaReader().getTableReader());
		var indexes = reader.getAll(connection(product, major, minor, row, queries));
		assertEquals(1, indexes.size(), queries.toString());
		assertEquals(expected, indexes.getFirst().getFillFactor());
		if (sizeSource != null) {
			assertEquals(8192L, indexes.getFirst().getStatistics().getDataBytes());
			assertTrue(queries.getFirst().contains(sizeSource), queries.getFirst());
		}
	}

	private static Connection connection(String product, int major, int minor, Map<String, Object> row,
			List<String> queries) {
		DatabaseMetaData metadata = proxy(DatabaseMetaData.class, (p, m, a) -> switch (m.getName()) {
		case "getDatabaseProductName" -> product;
		case "getDatabaseProductVersion" -> major + "." + minor;
		case "getDatabaseMajorVersion" -> major;
		case "getDatabaseMinorVersion" -> minor;
		default -> none(m);
		});
		return proxy(Connection.class, (p, m, a) -> switch (m.getName()) {
		case "getMetaData" -> metadata;
		case "prepareStatement", "createStatement" -> {
			if (a != null && a[0] instanceof String sql)
				queries.add(sql);
			yield proxy(PreparedStatement.class, (p2, m2, a2) -> switch (m2.getName()) {
			// Later queries read special kinds of indexes.
			case "executeQuery", "getResultSet" -> resultSet(queries.size() > 1 ? Map.of() : row);
			case "execute" -> true;
			default -> none(m2);
			});
		}
		default -> none(m);
		});
	}

	private static ResultSet resultSet(Map<String, Object> row) {
		List<String> names = List.copyOf(row.keySet());
		int[] position = new int[1];
		Object[] last = new Object[1];
		ResultSetMetaData metadata = proxy(ResultSetMetaData.class, (p, m, a) -> switch (m.getName()) {
		case "getColumnCount" -> names.size();
		case "getColumnLabel", "getColumnName" -> names.get((Integer) a[0] - 1);
		case "getColumnType" -> java.sql.Types.VARCHAR;
		default -> none(m);
		});
		return proxy(ResultSet.class, (p, m, a) -> {
			if (m.getName().equals("next"))
				return !row.isEmpty() && position[0]++ == 0;
			if (m.getName().equals("getMetaData"))
				return metadata;
			if (m.getName().equals("wasNull"))
				return last[0] == null;
			if (!m.getName().startsWith("get") || a == null)
				return none(m);
			Object value = row.get(a[0] instanceof Integer i ? names.get(i - 1) : (String) a[0]);
			last[0] = value;
			if (value == null)
				return none(m);
			return switch (m.getName()) {
			case "getString" -> value.toString();
			case "getInt" -> Integer.valueOf(value.toString());
			case "getLong" -> Long.valueOf(value.toString());
			case "getBoolean" -> "1".equals(value) || "true".equals(value);
			case "getArray" -> proxy(java.sql.Array.class, (p2, m2, a2) -> m2.getName().equals("getArray") ? value : none(m2));
			case "getObject" -> value;
			default -> none(m);
			};
		});
	}

	private static Object none(java.lang.reflect.Method method) {
		Class<?> type = method.getReturnType();
		if (type == boolean.class)
			return false;
		if (type == int.class)
			return 0;
		if (type == long.class)
			return 0L;
		return null;
	}

	private static <T> T proxy(Class<T> type, InvocationHandler handler) {
		return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
	}
}
