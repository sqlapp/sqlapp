package dev.sqlapp.data.db.dialect.postgres.metadata;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.ResultSet;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.postgres.DialectHolder;
import dev.sqlapp.data.schemas.Column;

class PostgresColumnPrecisionMetadataTest {
	@Test
	void preservesFractionalPrecisionIncludingZeroForScalarAndArrayColumns() throws Exception {
		for (String type : new String[] { "timestamp", "timestamptz", "time", "timetz" }) {
			for (int dimension : new int[] { 0, 1, 2 }) {
				for (int precision : new int[] { 0, 3, 6 }) {
					var values = values(type, dimension);
					values.put("datetime_scale", precision);
					Column column = read(values);
					assertEquals((long) precision, column.getLength(), type);
					assertNull(column.getScale(), type);
					assertEquals(dimension, column.getArrayDimension());
				}
			}
		}
	}

	@Test
	void keepsNumericPrecisionAndScaleSeparateFromDatetimePrecision() throws Exception {
		for (int dimension : new int[] { 0, 1, 2 }) {
			for (int scale : new int[] { 0, 3 }) {
				var values = values("numeric", dimension);
				values.put("numeric_precision", 12L);
				values.put("numeric_scale", scale);
				Column column = read(values);
				assertEquals(12L, column.getLength());
				assertEquals(scale, column.getScale());
				assertEquals(dimension, column.getArrayDimension());
			}
		}
	}

	@Test
	void preservesCharacterLengthAndIntervalFractionalPrecision() throws Exception {
		var text = values("varchar", 2);
		text.put("max_length", 7L);
		assertEquals(7L, read(text).getLength());
		for (int precision : new int[] { 0, 3, 6 }) {
			var interval = values("interval", 2);
			interval.put("interval_scale", precision);
			assertEquals((long) precision, read(interval).getLength());
		}
	}

	/** The proxy has no statement, so a query for the type of a column would fail. */
	@Test
	void readsNamedTypesFromTheColumnQueryOnly() throws Exception {
		for (int dimension : new int[] { 0, 1 }) {
			for (String kind : new String[] { "e", "d", "c", "r", "m" }) {
				var values = values("Mood", dimension);
				values.put("atttypid", 16400L);
				values.put("typtype", dimension == 0 ? kind : "b");
				values.put("type_name", "\"Sales\".\"Mood\"");
				Column column = read(values);
				assertEquals("\"Sales\".\"Mood\"", column.getDataTypeName(), kind);
				assertEquals(DataType.OTHER, column.getDataType(), kind);
				assertEquals(dimension, column.getArrayDimension(), kind);
			}
		}
	}

	@Test
	void reportsAColumnQueryWithoutTheTypeName() {
		var values = values("mood", 0);
		values.put("atttypid", 16400L);
		values.put("typtype", "e");
		var exception = assertThrows(IllegalArgumentException.class, () -> read(values));
		assertTrue(exception.getMessage().contains("value"), exception.getMessage());
	}

	@Test
	void everyColumnQueryNamesTheType() throws Exception {
		for (String name : new String[] { "columns.sql", "columns100.sql", "columns120.sql", "columns180.sql" }) {
			try (var input = PostgresUtils.class.getResourceAsStream(name)) {
				String sql = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
				assertTrue(sql.contains("AS type_name"), name);
			}
		}
	}

	private Map<String, Object> values(String type, int dimension) {
		Map<String, Object> values = new HashMap<>();
		values.put("attname", "value");
		values.put("nspname", "public");
		values.put("typname", (dimension == 0 ? "" : "_") + type);
		values.put("attndims", dimension);
		return values;
	}

	private Column read(Map<String, Object> values) throws Exception {
		boolean[] wasNull = { false };
		ResultSet rows = (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { ResultSet.class }, (proxy, method, args) -> {
					if (method.getName().equals("wasNull"))
						return wasNull[0];
					Object value = values.get(args[0]);
					wasNull[0] = value == null;
					return switch (method.getName()) {
					case "getString" -> value == null ? null : value.toString();
					case "getLong" -> value == null ? 0L : ((Number) value).longValue();
					case "getInt" -> value == null ? 0 : ((Number) value).intValue();
					case "getBoolean" -> value == null ? false : (Boolean) value;
					case "getObject" -> value;
					default -> throw new UnsupportedOperationException(method.getName());
					};
				});
		Column column = new Column();
		PostgresUtils.setColumnMetadata(rows, DialectHolder.postgreSQL150, column);
		return column;
	}
}
