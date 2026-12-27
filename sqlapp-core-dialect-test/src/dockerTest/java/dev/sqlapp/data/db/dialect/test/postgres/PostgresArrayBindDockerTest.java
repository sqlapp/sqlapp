/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.postgres;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.client.SqlappJdbcClient;
import dev.sqlapp.jdbc.sql.SqlParser;

/** Binds Java arrays and collections as PostgreSQL arrays. */
class PostgresArrayBindDockerTest {

	private static List<String> query(final Connection connection, final String sql, final Object value)
			throws Exception {
		final Dialect dialect = DialectResolver.getInstance().getDialect(connection);
		final Map<String, Object> context = new HashMap<>();
		context.put("v", value);
		final var parameters = SqlParser.getInstance().parse(dialect, sql).eval(context);
		final List<String> result = new ArrayList<>();
		try (var statement = connection.prepareStatement(parameters.getSql())) {
			parameters.setBind(statement);
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					result.add(rows.getString(1));
				}
			}
		}
		return result;
	}

	@ParameterizedTest
	@ValueSource(strings = { "postgres:10.23-bullseye", "postgres:18.4" })
	void bindsArrays(final String image) throws Exception {
		final var container = ReusableTestcontainers
				.configure(new org.testcontainers.postgresql.PostgreSQLContainer(image));
		ReusableTestcontainers.start(container);
		try (var connection = container.createConnection(""); var statement = connection.createStatement()) {
			statement.execute("SET TIME ZONE 'UTC'");
			final List<Executable> checks = new ArrayList<>();
			elementTypes().forEach((type, value) -> checks.add(() -> {
				final String name = type.substring(0, type.indexOf(' '));
				final String expected = type.substring(type.indexOf(' ') + 1);
				final String sqlType = expected.substring(0, expected.indexOf('|'));
				// The parameter has the array type itself, and equals the array written in SQL.
				final String literal = expected.substring(expected.indexOf('|') + 1);
				assertEquals(List.of(sqlType + "[] true"), query(connection, "SELECT pg_typeof(x)::text || ' ' || (x::text = '"
						+ literal + "'::" + sqlType + "[]::text)::text FROM (SELECT /*v;type=" + name + "[]*/'{}' AS x) t",
						value), type);
			}));
			Assertions.assertAll(image, checks);

			assertEquals(List.of("{{1,2},{3,4}}"),
					query(connection, "SELECT /*v;type=INT[][]*/'{}'::text", List.of(List.of(1, 2), List.of(3, 4))));
			assertEquals(List.of("{}"), query(connection, "SELECT /*v;type=INT[][]*/'{}'::text", List.of(List.of())));
			assertNull(query(connection, "SELECT /*v;type=INT[]*/'{}'::int[]::text", null).getFirst());

			statement.execute("DROP TABLE IF EXISTS array_bind");
			statement.execute("CREATE TABLE array_bind(id INT PRIMARY KEY, name VARCHAR(10), tags TEXT[], nums INT[][], "
					+ "at TIMESTAMPTZ[], data BYTEA[], spans INTERVAL[])");
			statement.execute("INSERT INTO array_bind(id, name, tags) VALUES (1, 'a', '{x}'), (2, 'b', '{x,y}'), (3, 'c', '{}')");
			final String any = "SELECT id FROM array_bind WHERE name = ANY(/*v;type=VARCHAR[]*/'{a,b}') ORDER BY id";
			assertEquals(List.of("1", "3"), query(connection, any, new LinkedHashSet<>(List.of("c", "a"))));
			assertEquals(List.of("2"), query(connection, any, new String[] { "b" }));
			assertEquals(List.of(), query(connection, any, List.of()));
			assertEquals(List.of("2"), query(connection,
					"SELECT id FROM array_bind WHERE tags @> /*v;type=LONGVARCHAR[]*/'{a}'", List.of("y")));
			assertEquals(List.of("1", "2"),
					query(connection, "SELECT id FROM array_bind WHERE tags IN /*v;type=LONGVARCHAR[]*/('{a}') ORDER BY id",
							List.of(List.of("x"), List.of("x", "y"))));
			writesSchemaColumns(connection);
			final var dataSource = new org.postgresql.ds.PGSimpleDataSource();
			dataSource.setUrl(container.getJdbcUrl());
			dataSource.setUser(container.getUsername());
			dataSource.setPassword(container.getPassword());
			assertEquals(List.of(1, 3), SqlappJdbcClient.builder(dataSource).build().sql(any)
					.param("v", new LinkedHashSet<>(List.of("a", "c"))).query(Integer.class).list());
		} finally {
			ReusableTestcontainers.stop(container);
		}
	}

	/** Columns read from the database need no declaration. */
	private static void writesSchemaColumns(final Connection connection) throws Exception {
		final Dialect dialect = DialectResolver.getInstance().getDialect(connection);
		final var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
		reader.setObjectName("array_bind");
		final Table table = reader.getAllFull(connection).getFirst();
		final Row row = table.newRow();
		table.getRows().add(row);
		row.put("id", 9);
		row.put("tags", new String[] { "a \"q\"", null, "b\\c,{}" });
		row.put("nums", new int[][] { { 1, 2 }, { 3, 4 } });
		row.put("at", new OffsetDateTime[] { OffsetDateTime.parse("2026-01-02T03:04:05+09:00") });
		row.put("data", new byte[][] { { 0, -1 } });
		row.put("spans", new String[] { "1 day" });
		final var parameters = SqlParser.getInstance().parse(dialect,
				"INSERT INTO array_bind(id, tags, nums, at, data, spans) VALUES (/*id*/0, /*tags*/'{}', /*nums*/'{}', /*at*/'{}', /*data*/'{}', /*spans*/'{}')")
				.eval(row);
		try (var statement = connection.prepareStatement(parameters.getSql())) {
			parameters.setBind(statement);
			assertEquals(1, statement.executeUpdate());
		}
		assertEquals(List.of("true"), query(connection, "SELECT (tags = ARRAY['a \"q\"', NULL, E'b\\\\c,{}'] AND nums = '{{1,2},{3,4}}'"
				+ " AND at = '{2026-01-01 18:04:05+00}' AND data = ARRAY[decode('00ff', 'hex')] AND spans = '{1 day}')::text"
				+ " FROM array_bind WHERE id = 9", null));
		assertTrue(table.getColumns().get("tags").getArrayDimension() > 0);
	}

	/** Declared type, SQL type and SQL text of the value. */
	private static Map<String, Object> elementTypes() {
		final Map<String, Object> result = new LinkedHashMap<>();
		result.put("VARCHAR character varying|{\"a b\",NULL,\"\",\"NULL\"}", Arrays.asList("a b", null, "", "NULL"));
		result.put("CHAR character|{a,b}", List.of("a", "b"));
		result.put("LONGVARCHAR text|{a,b}", List.of("a", "b"));
		result.put("SMALLINT smallint|{1,2}", new short[] { 1, 2 });
		result.put("INT integer|{1,2}", List.of(1, "2"));
		result.put("BIGINT bigint|{1,2}", new long[] { 1, 2 });
		result.put("DECIMAL numeric|{1.50,0.00000001}", List.of(new BigDecimal("1.50"), new BigDecimal("1E-8")));
		result.put("NUMERIC numeric|{1.5}", List.of(new BigDecimal("1.5")));
		result.put("REAL real|{1.5}", new float[] { 1.5f });
		result.put("DOUBLE double precision|{1.5,NaN}", new double[] { 1.5, Double.NaN });
		result.put("BOOLEAN boolean|{t,f}", new boolean[] { true, false });
		result.put("UUID uuid|{00000000-0000-0001-0000-000000000002}", List.of(new UUID(1, 2)));
		result.put("DATE date|{2026-01-02}", List.of(LocalDate.of(2026, 1, 2)));
		result.put("TIME time without time zone|{03:04:05.000001}", List.of(LocalTime.of(3, 4, 5, 1000)));
		result.put("TIMESTAMP timestamp without time zone|{\"2026-01-02 03:04:05.123456\"}",
				List.of(LocalDateTime.of(2026, 1, 2, 3, 4, 5, 123456000)));
		result.put("TIMESTAMP_WITH_TIMEZONE timestamp with time zone|{\"2026-01-02 03:04:05+09\",\"2026-01-02 03:04:05+09\"}",
				List.of(OffsetDateTime.parse("2026-01-02T03:04:05+09:00"),
						ZonedDateTime.parse("2026-01-02T03:04:05+09:00[Asia/Tokyo]")));
		result.put("VARBINARY bytea|{\"\\\\x00ff\",\"\\\\x\"}", List.of(new byte[] { 0, -1 }, new byte[0]));
		result.put("JSONB jsonb|{\"{\\\"a\\\": 1}\"}", List.of("{\"a\": 1}"));
		result.put("JSON json|{\"{\\\"a\\\": 1}\"}", List.of("{\"a\": 1}"));
		result.put("CLOB text|{a}", List.of("a"));
		result.put("BIT bit|{1,0}", List.of("1", "0"));
		result.put("VARBIT bit varying|{101}", List.of("101"));
		result.put("INET inet|{10.0.0.1}", List.of("10.0.0.1"));
		result.put("POINT point|{\"(1,2)\"}", List.of("(1,2)"));
		result.put("INTERVAL interval|{\"1 day\"}", List.of("1 day"));
		return result;
	}
}
