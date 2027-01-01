/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.metadata;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.postgres.DialectHolder;
import dev.sqlapp.data.db.metadata.MetadataReader;
import dev.sqlapp.data.db.metadata.ReaderOptions;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;

class PostgresRoutineQueryCountTest {

	@Test
	void functionsFamiliesAndPrivilegesUseOneTypeQueryForTheWholeRead() {
		for (int count : new int[] { 1, 25 }) {
			for (int version : new int[] { 0, 84, 110 }) {
				Fixture fixture = new Fixture(count);
				var reader = version == 0 ? new PostgresFunctionReader(DialectHolder.postgreSQL150)
						: version == 84 ? new Postgres84FunctionReader(DialectHolder.postgreSQL150)
								: new Postgres110FunctionReader(DialectHolder.postgreSQL150);
				reader.setReaderOptions(new ReaderOptions());
				var functions = reader.doGetAll(fixture.connection(), new ParametersContext(), version());
				assertEquals(count, functions.size());
				assertEquals(2, fixture.queries.size(), "function reader " + version + ", rows=" + count);
				for (var function : functions) {
					assertEquals(dev.sqlapp.data.db.datatype.DataType.INT, function.getArguments().getFirst().getDataType());
					assertEquals(1, function.getArguments().get(1).getArrayDimension());
					assertTrue(function.getSpecificName().contains("[]"));
				}
			}
			Fixture families = new Fixture(count);
			assertEquals(count, configured(new Postgres83FunctionFamilyReader(DialectHolder.postgreSQL150))
					.doGetAll(families.connection(), new ParametersContext(), version()).size());
			assertEquals(1, families.queries.size(), "families, rows=" + count);
			Fixture privileges = new Fixture(count);
			assertEquals(count, configured(new PostgresRoutinePrivilegeReader(DialectHolder.postgreSQL150))
					.doGetAll(privileges.connection(), new ParametersContext(), version()).size());
			assertEquals(2, privileges.queries.size(), "privileges, rows=" + count);
		}
	}

	@Test
	void tableReturnsVariadicDefaultsAndRepeatedTypesRemainIndependent() {
		Fixture fixture = new Fixture(2);
		for (var row : fixture.rows) {
			row.put("pronargs", 2);
			row.put("proallargtypes", new String[] { "23", "1007", "23" });
			row.put("proargnames", new String[] { "x", "items", "out_value" });
			row.put("proargmodes", new String[] { "i", "v", "t" });
			row.put("argument_defaults", "ARRAY[1, 2]");
			row.put("function_result", "TABLE(out_value integer)");
		}
		var functions = configured(new Postgres84FunctionReader(DialectHolder.postgreSQL84))
				.doGetAll(fixture.connection(), new ParametersContext(), version());
		assertEquals(2, fixture.queries.size());
		var first = functions.getFirst();
		assertEquals(List.of("x", "items"), first.getArguments().stream().map(a -> a.getName()).toList());
		assertNull(first.getArguments().getFirst().getDefaultValue());
		assertEquals("ARRAY[1, 2]", first.getArguments().get(1).getDefaultValue());
		assertEquals("true", String.valueOf(first.getArguments().get(1).getSpecifics().get("VARIADIC")));
		assertEquals(dev.sqlapp.data.db.datatype.DataType.INT,
				first.getReturning().getTable().getColumns().get("out_value").getDataType());
		first.getArguments().getFirst().setName("changed");
		assertEquals("x", functions.get(1).getArguments().getFirst().getName());
		int previous = fixture.queries.size();
		configured(new Postgres84FunctionReader(DialectHolder.postgreSQL84))
				.doGetAll(fixture.connection(), new ParametersContext(), version());
		assertEquals(previous + 2, fixture.queries.size(), "no cross-invocation cache");
	}

	@Test
	void emptyReadsDoNotQueryTypesAndFailuresArePropagated() {
		Fixture empty = new Fixture(0);
		assertTrue(configured(new PostgresFunctionReader(DialectHolder.postgreSQL150))
				.doGetAll(empty.connection(), new ParametersContext(), version()).isEmpty());
		assertEquals(1, empty.queries.size());
		Fixture denied = new Fixture(2);
		denied.denyTypes = true;
		assertThrows(RuntimeException.class, () -> configured(new PostgresFunctionReader(DialectHolder.postgreSQL150))
				.doGetAll(denied.connection(), new ParametersContext(), version()));
	}

	@Test
	void bulkLookupPreservesDuplicatesOrderAndIndependentArgumentState() {
		Fixture fixture = new Fixture(0);
		var args = PostgresUtils.getTypeInfoById(fixture.connection(), DialectHolder.postgreSQL150,
				new String[] { "1007", "23", "1007", "4294967295" });
		assertEquals(1, fixture.queries.size());
		assertEquals(List.of(1, 0, 1, 0), args.stream().map(a -> a.getArrayDimension()).toList());
		args.getFirst().setName("changed");
		assertNull(args.get(2).getName());
		assertTrue(args.getLast().getDataTypeName().contains("State.Type"));
		assertTrue(PostgresUtils.getTypeInfoById(null, DialectHolder.postgreSQL150, new String[0]).isEmpty());
		assertThrows(IllegalArgumentException.class, () -> PostgresUtils.getTypeInfoById(
				fixture.connection(), DialectHolder.postgreSQL150, new String[] { "23", "-1" }));
		assertThrows(IllegalArgumentException.class, () -> PostgresUtils.getTypeInfoById(
				fixture.connection(), DialectHolder.postgreSQL150, new String[] { "23", "9999" }));
	}

	private static ProductVersionInfo version() {
		return new ProductVersionInfo().setMajorVersion(15).setMinorVersion(0);
	}

	private static <T extends MetadataReader<?, ?>> T configured(T reader) {
		reader.setReaderOptions(new ReaderOptions());
		return reader;
	}

	private static final class Fixture {
		final List<String> queries = new ArrayList<>();
		final List<Map<String, Object>> rows = new ArrayList<>();
		final List<Map<String, Object>> types = new ArrayList<>(List.of(
				Map.of("oid", "23", "type_name", "integer", "array_dimension", 0),
				Map.of("oid", "1007", "type_name", "integer", "array_dimension", 1),
				Map.of("oid", "4294967295", "type_name", "\"Other.Schema\".\"State.Type\"", "array_dimension", 0)));
		boolean denyTypes;

		Fixture(int count) {
			for (int i = 0; i < count; i++) {
				Map<String, Object> row = new LinkedHashMap<>();
				row.put("function_name", "f" + i);
				row.put("function_schema", "app");
				row.put("schema_name", "app");
				row.put("operator_class_name", "op" + i);
				row.put("routine_name", "f" + i);
				row.put("routine_schema", "app");
				row.put("routine_kind", "FUNCTION");
				row.put("oid", i + 1000);
				row.put("amprocnum", 1);
				row.put("pronargs", 3);
				row.put("prorettype", "23");
				row.put("proargtypes", "23 1007 " + (4294967000L + i));
				row.put("proargnames", "{a,b,c}");
				types.add(Map.of("oid", Long.toString(4294967000L + i), "type_name",
						"\"Other.Schema\".\"State.Type" + i + "\"", "array_dimension", 0));
				rows.add(row);
			}
		}

		Connection connection() {
			return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] { Connection.class },
					(c, method, args) -> {
						if (!method.getName().equals("prepareStatement"))
							return defaultValue(method.getReturnType());
						String sql = (String) args[0];
						return Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),
								new Class<?>[] { PreparedStatement.class }, (statement, m, a) -> {
									if (m.getName().equals("getConnection"))
										return c;
									if (!m.getName().equals("executeQuery"))
										return defaultValue(m.getReturnType());
									queries.add(sql);
									boolean types = sql.contains("FROM pg_catalog.pg_type t") && !sql.contains("pg_amproc");
									if (types && denyTypes)
										throw new SQLException("catalog permission denied");
									return resultSet(types ? this.types
											: rows, (PreparedStatement) statement);
								});
					});
		}

		private ResultSet resultSet(List<Map<String, Object>> data, PreparedStatement statement) {
			List<String> columns = data.isEmpty() ? List.of() : List.copyOf(data.getFirst().keySet());
			ResultSetMetaData metadata = (ResultSetMetaData) Proxy.newProxyInstance(ResultSetMetaData.class.getClassLoader(),
					new Class<?>[] { ResultSetMetaData.class }, (p, m, a) -> switch (m.getName()) {
					case "getColumnCount" -> columns.size();
					case "getColumnLabel", "getColumnName" -> columns.get((int) a[0] - 1);
					default -> defaultValue(m.getReturnType());
					});
			int[] index = { -1 };
			boolean[] wasNull = { false };
			return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[] { ResultSet.class },
					(p, m, a) -> {
						if (m.getName().equals("next")) return ++index[0] < data.size();
						if (m.getName().equals("getMetaData")) return metadata;
						if (m.getName().equals("getStatement")) return statement;
						if (m.getName().equals("wasNull")) return wasNull[0];
						if (a != null && a.length == 1 && a[0] instanceof String key) {
							Object value = data.get(index[0]).get(key.toLowerCase(java.util.Locale.ROOT));
							wasNull[0] = value == null;
							return switch (m.getName()) {
							case "getObject" -> value;
							case "getString" -> value == null ? null : value.toString();
							case "getInt" -> value == null ? 0 : Integer.parseInt(value.toString());
							case "getLong" -> value == null ? 0L : Long.parseLong(value.toString());
							case "getArray" -> value instanceof Object[] array ? sqlArray(array) : null;
							default -> defaultValue(m.getReturnType());
							};
						}
						return defaultValue(m.getReturnType());
					});
		}
	}

	private static java.sql.Array sqlArray(Object[] values) {
		return (java.sql.Array) Proxy.newProxyInstance(java.sql.Array.class.getClassLoader(),
				new Class<?>[] { java.sql.Array.class }, (p, m, a) ->
					m.getName().equals("getArray") ? values : defaultValue(m.getReturnType()));
	}

	private static Object defaultValue(Class<?> type) {
		if (type == boolean.class) return false;
		if (type == int.class) return 0;
		if (type == long.class) return 0L;
		return null;
	}
}
