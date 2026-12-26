/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.metadata;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql43;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.jdbc.ExResultSet;

class OceanBaseMySqlColumnReaderTest {

	private static ExResultSet row(final Map<String, Object> values) {
		final Map<String, Object> upper = new HashMap<>();
		final List<String> names = new ArrayList<>();
		values.forEach((k, v) -> {
			final String key = k.toUpperCase(Locale.ROOT);
			upper.put(key, v);
			names.add(key);
		});
		final ResultSetMetaData metadata = (ResultSetMetaData) Proxy.newProxyInstance(
				ResultSetMetaData.class.getClassLoader(), new Class<?>[] { ResultSetMetaData.class },
				(proxy, method, args) -> switch (method.getName()) {
				case "getColumnCount" -> names.size();
				case "getColumnLabel", "getColumnName" -> names.get(((Integer) args[0]) - 1);
				case "getColumnType" -> Types.VARCHAR;
				case "getColumnTypeName" -> "VARCHAR";
				case "getPrecision", "getScale", "getColumnDisplaySize" -> 0;
				case "isNullable" -> ResultSetMetaData.columnNullable;
				case "isAutoIncrement", "isCaseSensitive", "isSearchable", "isCurrency", "isSigned", "isReadOnly",
						"isWritable", "isDefinitelyWritable" -> false;
				default -> "";
				});
		final ResultSet delegate = (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(),
				new Class<?>[] { ResultSet.class }, (proxy, method, args) -> {
					final String name = method.getName();
					if ("getMetaData".equals(name))
						return metadata;
					if ("wasNull".equals(name))
						return false;
					if (args != null && args.length == 1 && args[0] instanceof String column) {
						final Object value = upper.get(column.toUpperCase(Locale.ROOT));
						return switch (name) {
						case "getString" -> value == null ? null : value.toString();
						case "getObject" -> value;
						case "getLong" -> value == null ? 0L : ((Number) value).longValue();
						case "getInt" -> value == null ? 0 : ((Number) value).intValue();
						case "getBigDecimal" -> value == null ? null : (java.math.BigDecimal) value;
						default -> throw new AssertionError("Unexpected ResultSet call: " + name);
						};
					}
					throw new AssertionError("Unexpected ResultSet call: " + name);
				});
		return new ExResultSet(delegate);
	}

	@Test
	void restoresCurrentTimestampPrecisionFromDatetimePrecision() throws SQLException {
		final var reader = new OceanBaseMySqlColumnReader(new OceanBaseMySql43());
		final Map<String, Object> values = new HashMap<>();
		values.put("COLUMN_NAME", "created");
		values.put("TABLE_CATALOG", "def");
		values.put("TABLE_SCHEMA", "db");
		values.put("TABLE_NAME", "t");
		values.put("DATA_TYPE", "datetime");
		values.put("COLUMN_TYPE", "datetime(6)");
		values.put("IS_NULLABLE", "YES");
		values.put("COLUMN_DEFAULT", "CURRENT_TIMESTAMP");
		values.put("DATETIME_PRECISION", 6);
		final Column column = reader.createColumn(null, row(values));
		assertEquals("CURRENT_TIMESTAMP(6)", column.getDefaultValue());
	}

	@Test
	void clearsDefaultValueOnGeneratedColumns() throws SQLException {
		final var reader = new OceanBaseMySqlColumnReader(new OceanBaseMySql43());
		final Map<String, Object> values = new HashMap<>();
		values.put("COLUMN_NAME", "doubled");
		values.put("TABLE_CATALOG", "def");
		values.put("TABLE_SCHEMA", "db");
		values.put("TABLE_NAME", "t");
		values.put("DATA_TYPE", "int");
		values.put("COLUMN_TYPE", "int(11)");
		values.put("IS_NULLABLE", "YES");
		values.put("EXTRA", "STORED GENERATED");
		values.put("COLUMN_DEFAULT", "`amount` * 2");
		values.put("GENERATION_EXPRESSION", "`amount` * 2");
		final Column column = reader.createColumn(null, row(values));
		assertEquals("`amount` * 2", column.getFormula());
		assertTrue(column.isFormulaPersisted());
		assertNull(column.getDefaultValue(), "Generated columns must not keep COLUMN_DEFAULT");
	}

	@Test
	void sequenceReaderRejectsCacheSizeOverflowingIntWithClearMessage() {
		final var reader = new OceanBaseMySqlSequenceReader(new OceanBaseMySql43());
		final Map<String, Object> values = new HashMap<>();
		values.put("SEQUENCE_CATALOG", "def");
		values.put("SEQUENCE_OWNER", "db");
		values.put("SEQUENCE_NAME", "huge_cache_seq");
		values.put("MIN_VALUE", java.math.BigDecimal.ONE);
		values.put("MAX_VALUE", java.math.BigDecimal.valueOf(Long.MAX_VALUE));
		values.put("INCREMENT_BY", java.math.BigDecimal.ONE);
		values.put("LAST_NUMBER", java.math.BigDecimal.ONE);
		values.put("CYCLE_FLAG", "N");
		values.put("ORDER_FLAG", "N");
		values.put("CACHE_SIZE", new java.math.BigDecimal("5000000000"));
		final var error = assertThrows(IllegalStateException.class, () -> reader.createSequence(row(values)));
		assertTrue(error.getMessage().contains("huge_cache_seq") && error.getMessage().contains("5000000000"),
				error.getMessage());
	}
}
