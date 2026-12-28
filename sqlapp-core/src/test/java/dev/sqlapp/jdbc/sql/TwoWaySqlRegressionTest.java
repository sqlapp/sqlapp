/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.exceptions.SqlSecurityException;
import dev.sqlapp.jdbc.sql.count.CountSqlConverter;
import dev.sqlapp.jdbc.sql.node.SqlNode;
import dev.sqlapp.jdbc.sql.node.SqlReEvaluator;

/**
 * Phase 1 baseline regression tests for 2-way SQL behavior to keep across the
 * v1.0 parser replacement. Every test checks both evaluated SQL text and
 * ordered bind values/metadata.
 */
class TwoWaySqlRegressionTest {

	private final SqlParser parser = SqlParser.getInstance();
	private final Dialect dialect = DialectResolver.getInstance().getDefaultDialect();

	private static String normalize(final String sql) {
		return sql.replaceAll("\\s+", " ").trim();
	}

	private static List<BindParameter> binds(final SqlParameterCollection evaluated) {
		return evaluated.getBindParameters().stream().flatMap(BindParameterHolder::stream).toList();
	}

	private static List<Object> bindValues(final SqlParameterCollection evaluated) {
		return binds(evaluated).stream().map(BindParameter::getValue).toList();
	}

	@Test
	void scalarBindsAndTypedSamplesPreserveSqlAndOrderedValues() {
		final String sql = """
				SELECT /*num*/1, /*str*/'a', /*nstr*/N'b', /*boolT*/TRUE, /*boolF*/FALSE, /*nil*/NULL,
				       /*dt*/DATE '2026-01-01', /*tm*/TIME '12:34:56',
				       /*ts*/TIMESTAMP '2026-01-01 00:00:00',
				       /*tstz*/TIMESTAMP WITH TIME ZONE '2026-01-01 00:00:00+09:00',
				       /*iv*/INTERVAL '1 2:3:4.5' DAY TO SECOND(3),
				       /*now*/CURRENT_TIMESTAMP, /*q*/?
				FROM t
				""";
		final Map<String, Object> context = new LinkedHashMap<>();
		context.put("num", 42);
		context.put("str", "hello");
		context.put("nstr", "world");
		context.put("boolT", Boolean.TRUE);
		context.put("boolF", Boolean.FALSE);
		context.put("nil", null);
		context.put("dt", "d1");
		context.put("tm", "t1");
		context.put("ts", "ts1");
		context.put("tstz", "tstz1");
		context.put("iv", "iv1");
		context.put("now", "now1");
		context.put("q", 99);

		final SqlParameterCollection evaluated = parser.parse(dialect, sql).eval(context);
		assertEquals("SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ? FROM t",
				normalize(evaluated.getSql()).replaceAll(",\\s*", ", "));
		assertEquals(List.of(42, "hello", "world", true, false, "d1", "t1", "ts1", "tstz1", "iv1", "now1", 99),
				bindValues(evaluated).stream().filter(v -> v != null).toList());
		assertEquals(13, binds(evaluated).size());
		assertEquals(null, binds(evaluated).get(5).getValue());
	}

	@Test
	void scalarBindOptionsPreserveTypeAndDirection() {
		final String sql = "CALL proc(/*inVal;type=VARCHAR*/'a', /*outVal;direction=Output;type=INT*/0, /*ioVal;direction=Inout;type=BIGINT*/1)";
		final Map<String, Object> context = Map.of("inVal", "abc", "outVal", 0, "ioVal", 7L);

		final SqlParameterCollection evaluated = parser.parse(dialect, sql).eval(context);
		assertEquals("CALL proc(?, ?, ?)", normalize(evaluated.getSql()).replaceAll(",\\s*", ", "));

		final List<BindParameter> params = binds(evaluated);
		assertEquals(3, params.size());
		assertEquals("abc", params.get(0).getValue());
		assertEquals(DataType.VARCHAR, params.get(0).getDataType());
		assertEquals(ParameterDirection.Input, params.get(0).getDirection());

		assertEquals(DataType.INT, params.get(1).getDataType());
		assertEquals(ParameterDirection.Output, params.get(1).getDirection());

		assertEquals(7L, params.get(2).getValue());
		assertEquals(DataType.BIGINT, params.get(2).getDataType());
		assertEquals(ParameterDirection.Inout, params.get(2).getDirection());
	}

	@Test
	void listBindExpandsSingleMultipleScalarAndSplitsOver1000() {
		final SqlNode node = parser.parse(dialect, "SELECT * FROM t WHERE id IN /*ids*/(1, 2)");

		final SqlParameterCollection one = node.eval(Map.of("ids", List.of(10)));
		assertEquals("SELECT * FROM t WHERE id IN (?)", normalize(one.getSql()));
		assertEquals(List.of(10), bindValues(one));

		final SqlParameterCollection scalar = node.eval(Map.of("ids", 10));
		assertEquals("SELECT * FROM t WHERE id IN (?)", normalize(scalar.getSql()));
		assertEquals(List.of(10), bindValues(scalar));

		final SqlParameterCollection three = node.eval(Map.of("ids", List.of(1, 2, 3)));
		assertEquals("SELECT * FROM t WHERE id IN (?, ?, ?)",
				normalize(three.getSql()).replaceAll(",\\s*", ", "));
		assertEquals(List.of(1, 2, 3), bindValues(three));

		final List<Integer> many = new ArrayList<>(1001);
		for (int i = 1; i <= 1001; i++) {
			many.add(i);
		}
		final Dialect limited = new Dialect(null) {
			@Override
			public int getMaxInListSize() {
				return 1000;
			}
		};
		final SqlParameterCollection split = node.eval(Map.of("ids", many), SqlEvaluationOptions.of(limited));
		final String splitSql = normalize(split.getSql());
		assertTrue(splitSql.startsWith("SELECT * FROM t WHERE ( id IN (?"), splitSql);
		assertTrue(splitSql.contains(") OR id IN (?) )"), splitSql);
		assertEquals(1001, binds(split).size());
		assertEquals(1, binds(split).get(0).getValue());
		assertEquals(1001, binds(split).get(1000).getValue());
	}

	@Test
	void conditionalBranchesWithLineElseIfAndInlineElseEvaluateSelectedBranchOnly() {
		final SqlNode node = parser.parse(dialect, """
				SELECT * FROM t WHERE 1 = 1
				/*if mode == 1*/
				  AND a = /*a*/0
				-- else if mode == 2
				  AND b = /*b*/0
				-- else AND c = /*c*/0
				/*end*/
				""");

		final SqlParameterCollection r1 = node.eval(Map.of("mode", 1, "a", 10, "b", 20, "c", 30));
		assertEquals("SELECT * FROM t WHERE 1 = 1 AND a = ?", normalize(r1.getSql()));
		assertEquals(List.of(10), bindValues(r1));

		final SqlParameterCollection r2 = node.eval(Map.of("mode", 2, "a", 10, "b", 20, "c", 30));
		assertEquals("SELECT * FROM t WHERE 1 = 1 AND b = ?", normalize(r2.getSql()));
		assertEquals(List.of(20), bindValues(r2));

		final SqlParameterCollection r3 = node.eval(Map.of("mode", 3, "a", 10, "b", 20, "c", 30));
		assertEquals("SELECT * FROM t WHERE 1 = 1 AND c = ?", normalize(r3.getSql()));
		assertEquals(List.of(30), bindValues(r3));
	}

	@Test
	void forLoopEvaluatesItemsWithIndexAndDoesNotMutateImmutableContext() {
		final SqlNode node = parser.parse(dialect, """
				SELECT * FROM t WHERE
				/*for item : items*/
				  /*if item_index > 0*/OR /*end*/ code = /*item*/'x'
				/*end*/
				""");
		final Map<String, Object> immutable = Map.of("items", List.of("A", "B", "C"), "item", "outer");

		final SqlParameterCollection evaluated = node.eval(immutable);
		assertEquals("SELECT * FROM t WHERE code = ? OR code = ? OR code = ?", normalize(evaluated.getSql()));
		assertEquals(List.of("A", "B", "C"), bindValues(evaluated));
		assertEquals("outer", immutable.get("item"));
	}

	@Test
	void includeExpandsFromRegistryAndDetectsCycles() {
		final MapSqlRegistry registry = new MapSqlRegistry();
		registry.put("filter", "AND tenant_id = /*tenantId*/0");
		registry.put("self", "/*include 'self'*/");

		final SqlNode node = parser.parse(dialect, "SELECT * FROM t WHERE 1 = 1 /*include 'filter'*/");
		final SqlEvaluationOptions options = SqlEvaluationOptions.of(dialect, registry);

		final SqlParameterCollection evaluated = node.eval(Map.of("tenantId", 7), options);
		assertEquals("SELECT * FROM t WHERE 1 = 1 AND tenant_id = ?", normalize(evaluated.getSql()));
		assertEquals(List.of(7), bindValues(evaluated));

		final SqlNode cyclic = parser.parse(dialect, "/*include 'self'*/");
		assertThrows(IllegalStateException.class, () -> cyclic.eval(Map.of(), options));
	}

	@Test
	void explicitOutputModesAndCountMarkerWorkAsDocumented() {
		final SqlNode node = parser.parse(dialect,
				"WITH c AS (SELECT 1 AS id) /*%count*/ SELECT /*#col;identifier*/ FROM t WHERE label = /*#lbl;literal*/ AND /*#expr;raw*/");
		final SqlParameterCollection evaluated = node
				.eval(Map.of("col", "user_name", "lbl", "O'Brien", "expr", "active = 1"));
		assertEquals(
				"WITH c AS (SELECT 1 AS id) /*%count*/ SELECT \"user_name\" FROM t WHERE label = 'O''Brien' AND active = 1",
				normalize(evaluated.getSql()));
		assertEquals(List.of(), bindValues(evaluated));
		assertTrue(evaluated.getSql().contains(CountSqlConverter.COUNT_MARKER));

		final SqlNode unsafe = parser.parse(dialect, "SELECT /*#x;orderBy*/ FROM t");
		assertThrows(SqlSecurityException.class, () -> unsafe.eval(Map.of("x", "a; DROP TABLE t")));
	}

	@Test
	void opaqueVendorCommentsAndStandaloneCommentsArePreserved() {
		final String sql = "SELECT /*+ INDEX(t idx) */ /** doc */ /* plain note */ /*date*/\n /*val*/1 FROM t";
		final SqlParameterCollection evaluated = parser.parse(dialect, sql).eval(Map.of("val", 5));
		assertEquals("SELECT /*+ INDEX(t idx) */ /** doc */ /* plain note */ /*date*/ ? FROM t",
				normalize(evaluated.getSql()));
		assertEquals(List.of(5), bindValues(evaluated));
	}

	@Test
	void streamAndSchemaDirectivesEvaluateInCurrentForm() {
		final ByteArrayInputStream in = new ByteArrayInputStream(new byte[] { 1, 2 });
		final ByteArrayOutputStream out = new ByteArrayOutputStream();
		final SqlParameterCollection streamEval = parser.parse(dialect, "/*%in src*/ /*%out dst*/ SELECT 1")
				.eval(Map.of("src", in, "dst", out));
		assertEquals("SELECT 1", normalize(streamEval.getSql()));
		assertSame(in, streamEval.getInputStream());
		assertSame(out, streamEval.getOutputStream());

		final Table table = new Table("t");
		table.getColumns().add(c -> c.setName("id").setDataType(DataType.INT));
		table.getColumns().add(c -> c.setName("name").setDataType(DataType.VARCHAR));
		table.setPrimaryKey(table.getColumns().get("id"));
		final Row row1 = table.newRow();
		row1.put("id", 1);
		row1.put("name", "Alice");
		table.getRows().add(row1);
		final Row row2 = table.newRow();
		row2.put("id", 2);
		row2.put("name", "Bob");
		table.getRows().add(row2);

		final SqlParameterCollection valuesEval = parser
				.parse(dialect, "INSERT INTO t (id, name) /*%values*/VALUES (/*id*/0, /*name*/'a')/*END*/")
				.eval(table, SqlEvaluationOptions.of(dialect));
		assertEquals("INSERT INTO t (id, name) SELECT ?, ? FROM (VALUES(0)) UNION ALL SELECT ?, ? FROM (VALUES(0))",
				normalize(valuesEval.getSql()).replaceAll(",\\s*", ", "));
		assertEquals(List.of(1, "Alice", 2, "Bob"), bindValues(valuesEval));

		final SqlParameterCollection rowsEval = parser
				.parse(dialect, "SELECT * FROM t WHERE 1 = 1 /*%rows keyType=PRIMARY_KEY*/")
				.eval(table, SqlEvaluationOptions.of(dialect));
		assertTrue(normalize(rowsEval.getSql()).contains("id"), rowsEval.getSql());
		assertEquals(List.of(1, 2), bindValues(rowsEval));
	}

	@Test
	void reEvalRefreshesFixedScalarAndFixedLengthArrayValues() {
		final SqlNode node = parser.parse(dialect, "SELECT * FROM t WHERE a = /*a*/0 AND id IN /*ids*/(1, 2)");
		final ParametersContext first = new ParametersContext();
		first.put("a", 10);
		first.put("ids", List.of(1, 2));
		final SqlParameterCollection evaluated = node.eval(first);
		assertEquals(List.of(10, 1, 2), bindValues(evaluated));

		final ParametersContext second = new ParametersContext();
		second.put("a", 20);
		second.put("ids", List.of(3, 4));
		assertTrue(SqlReEvaluator.reEval(second, evaluated));
		assertEquals(List.of(20, 3, 4), bindValues(evaluated));

		final ParametersContext third = new ParametersContext();
		third.put("a", 30);
		third.put("ids", List.of(5, 6, 7));
		assertFalse(SqlReEvaluator.reEval(third, evaluated));
		assertEquals(List.of(20, 3, 4), bindValues(evaluated));
	}
}
