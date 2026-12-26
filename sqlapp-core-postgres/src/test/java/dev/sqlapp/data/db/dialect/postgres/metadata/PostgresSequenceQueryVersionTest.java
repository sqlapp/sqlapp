/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.metadata;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.ProductVersionInfo;

class PostgresSequenceQueryVersionTest {
	/** pg_sequences.last_value is NULL after RESTART WITH until the first nextval. */
	@Test
	void unissuedNextValuesComeFromTheSequenceRelationsInBatches() throws Exception {
		var queries = new java.util.ArrayList<String>();
		var next = new java.util.TreeMap<Integer, java.math.BigDecimal>();
		var unissued = new java.util.ArrayList<PostgresUtils.UnissuedSequence>();
		for (int i = 0; i < 101; i++) {
			int id = i;
			unissued.add(new PostgresUtils.UnissuedSequence("\"S\".s" + i, java.math.BigDecimal.TEN, null, null, false,
					value -> next.put(id, value)));
		}
		PostgresUtils.readUnissuedNextValues(connection(queries), unissued);
		assertEquals(2, queries.size());
		assertTrue(queries.get(1).equals("SELECT 0 AS position, last_value, is_called FROM \"S\".s100"));
		assertEquals(101, next.size());
		assertEquals(java.math.BigDecimal.valueOf(42), next.get(0));
		// A value taken in the meantime moves the sequence on.
		assertEquals(java.math.BigDecimal.valueOf(52), next.get(1));
		PostgresUtils.readUnissuedNextValues(connection(queries), java.util.List.of());
		assertEquals(2, queries.size());
	}

	/** Every relation holds 42; those at odd positions are already called. */
	private static java.sql.Connection connection(java.util.List<String> queries) {
		return proxy(java.sql.Connection.class, (method, args) -> proxy(java.sql.Statement.class, (m, a) -> {
			if (!m.equals("executeQuery"))
				return null;
			queries.add((String) a[0]);
			int size = ((String) a[0]).split(" UNION ALL ").length;
			int[] row = { -1 };
			return proxy(java.sql.ResultSet.class, (r, column) -> switch (r) {
			case "next" -> ++row[0] < size;
			case "getInt" -> row[0];
			case "getBigDecimal" -> java.math.BigDecimal.valueOf(42);
			case "getBoolean" -> row[0] % 2 == 1;
			default -> null;
			});
		}));
	}

	private interface Call {
		Object invoke(String method, Object[] args);
	}

	private static <T> T proxy(Class<T> type, Call call) {
		return type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type },
				(self, method, args) -> call.invoke(method.getName(), args)));
	}

	@Test
	void isolatesPgSequencesToPostgres10AndLater() {
		for (int major : new int[] { 8, 9, 10, 11, 15, 18 }) {
			var reader = new PostgresSequenceReader(
					DialectResolver.getInstance().getDialect("postgres", major, major < 10 ? 4 : 0, null));
			String sql = reader.getSqlSqlNode(new ProductVersionInfo().setMajorVersion(major)).toString();
			assertEquals(major >= 10, sql.contains("pg_catalog.pg_sequences"));
			assertEquals(major < 10, sql.contains("information_schema.sequences"));
		}
	}

	@Test
	void pre10ColumnsDoNotReadIdentityCatalogs() {
		for (int minor : new int[] { 3, 4, 5, 6 }) {
			var dialect = DialectResolver.getInstance().getDialect("postgres", 9, minor, null);
			var reader = new Postgres93ColumnReader(dialect);
			String sql = reader.getSqlSqlNode(new ProductVersionInfo().setMajorVersion(9).setMinorVersion(minor))
					.toString();
			assertFalse(sql.contains("pg_sequence"));
			assertTrue(sql.contains("quote_ident(n.nspname)"));
		}
	}
}
