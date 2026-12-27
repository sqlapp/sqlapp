package dev.sqlapp.jdbc.sql.node;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.jdbc.sql.MapSqlRegistry;
import dev.sqlapp.jdbc.sql.SqlComparisonOperator;
import dev.sqlapp.jdbc.sql.SqlEvaluationOptions;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;
import dev.sqlapp.jdbc.sql.SqlParser;

class NodeRegressionTest {

	private final Dialect dialect = DialectResolver.getInstance().getDefaultDialect();

	@Test
	void includePreservesRegisteredSqlAcrossEvaluations() {
		SqlNode included = SqlParser.getInstance().parse(dialect, "id=/*id*/0");
		MapSqlRegistry registry = new MapSqlRegistry() {
			@Override
			public SqlNode get(String sqlId, Dialect requestedDialect) {
				assertEquals("part", sqlId);
				assertSame(dialect, requestedDialect);
				return included;
			}
		};
		SqlNode node = SqlParser.getInstance().parse(dialect, "SELECT * FROM t WHERE /*include 'part'*/");
		SqlEvaluationOptions options = SqlEvaluationOptions.of(dialect, registry);
		for (int value : new int[] { 1, 2 }) {
			SqlParameterCollection parameters = node.eval(Map.of("id", value), options);
			assertEquals("SELECT * FROM t WHERE id = ?", parameters.getSql().trim());
			assertEquals(1, parameters.getParameterSize());
			assertEquals(value, parameters.getBindParameters().get(0).getBindParameter().getValue());
			assertFalse(included.getChildNodes().isEmpty());
		}
	}

	@Test
	void parsedNodeAndChildrenAreImmutable() {
		SqlNode original = SqlParser.getInstance().parse(dialect, "/*for a:b*/ x=/*a*/0 /*end*/");
		assertFalse(original.getChildNodes().isEmpty());
		assertThrows(UnsupportedOperationException.class, () -> original.getChildNodes().clear());
		assertThrows(UnsupportedOperationException.class, () -> original.getParameters().clear());
		assertFalse(original.getChildNodes().isEmpty());
	}

	@Test
	void loopBindsEveryElement() {
		assertLoopBindings(new HashMap<>(Map.of("b", List.of(1, 2, 3))));
	}

	@Test
	void loopShadowsMapVariableWithoutChangingInput() {
		Map<String, Object> context = new HashMap<>(Map.of("a", 99, "a_index", 42, "b", List.of(1, 2, 3)));
		assertLoopBindings(context);
		assertEquals(99, context.get("a"));
		assertEquals(42, context.get("a_index"));
	}

	@Test
	void loopBindsEveryElementInParametersContext() {
		ParametersContext context = new ParametersContext();
		context.put("a", 99);
		context.put("b", List.of(1, 2, 3));
		assertLoopBindings(context);
		assertEquals(99, context.get("a"));
	}

	private void assertLoopBindings(Object context) {
		Node node = SqlParser.getInstance().parse(dialect, "/*for a:b*/ x=/*a*/0 /*end*/");
		SqlParameterCollection parameters = node.eval(context);
		assertEquals("x = ? x = ? x = ?", parameters.getSql().trim().replaceAll("\\s+", " "));
		assertEquals(3, parameters.getParameterSize());
		assertEquals(List.of(1, 2, 3),
				parameters.getBindParameters().stream().map(holder -> holder.getBindParameter().getValue()).toList());
		assertNotSame(parameters.getBindParameters().get(0).getBindParameter(),
				parameters.getBindParameters().get(1).getBindParameter());
	}

	@Test
	void inSplitsAtBoundaryWithoutEmptyGroups() {
		assertArrayConditions("IN", " OR ");
	}

	@Test
	void notInSplitsWithAndWithoutEmptyGroups() {
		assertArrayConditions("NOT IN", " AND ");
	}

	@Test
	void groupedConditionsKeepParenthesesBalancedWhenRepeated() {
		final List<Integer> values = IntStream.rangeClosed(1, 2001).boxed().toList();
		final String marks = String.join(",", java.util.Collections.nCopies(1000, "?"));
		for (String[] parts : new String[][] { { "(", "id" }, { "((", "id" }, { "AND(", "t.id" },
				{ "(", "\"a(b\"" } }) {
			final String column = parts[1];
			final String sql = parts[0] + column + " IN /*ids*/(0) OR x=1"
					+ ")".repeat(parts[0].replace("AND", "").length());
			final ParametersContext context = new ParametersContext();
			context.put("ids", values);
			final String expected = parts[0] + "(" + column + " IN (" + marks + ") OR " + column + " IN (" + marks
					+ ") OR " + column + " IN (?)) OR x=1" + ")".repeat(parts[0].replace("AND", "").length());
			assertEquals(compact(expected),
					compact(SqlParser.getInstance().parse(dialect, sql).eval(context).getSql()));
		}
	}

	@Test
	@Disabled("Phase 4: non-column left side (such as UPPER(id)) with over 1,000 values must fail with guidance")
	void functionLeftHandSideOver1000ValuesFailsWithGuidance() {
		final List<Integer> values = IntStream.rangeClosed(1, 2001).boxed().toList();
		for (final String sql : List.of("UPPER(id) IN /*ids*/(0) OR x=1", "(UPPER(id) IN /*ids*/(0) OR x=1)")) {
			final ParametersContext context = new ParametersContext();
			context.put("ids", values);
			assertThrows(IllegalArgumentException.class,
					() -> SqlParser.getInstance().parse(dialect, sql).eval(context), sql);
		}
	}

	@Test
	void groupedLikeConditionsKeepParenthesesBalanced() {
		final ParametersContext context = new ParametersContext();
		context.put("names", List.of("a", "b"));
		context.putOperator("names", SqlComparisonOperator.LIKE);
		assertEquals(compact("((name LIKE ? OR name LIKE ?) OR x=1)"), compact(
				SqlParser.getInstance().parse(dialect, "(name IN /*names*/('%') OR x=1)").eval(context).getSql()));
	}

	private String compact(String sql) {
		return sql.replaceAll("\\s+", "");
	}

	private void assertArrayConditions(String operator, String conjunction) {
		for (int size : new int[] { 1, 999, 1000, 1001, 1999, 2000, 2001, 3000 }) {
			Node node = SqlParser.getInstance().parse(dialect, "id IN /*ids*/(0)");
			List<Integer> values = IntStream.rangeClosed(1, size).boxed().toList();
			ParametersContext context = new ParametersContext();
			context.put("ids", values);
			context.putOperator("ids",
					"NOT IN".equals(operator) ? SqlComparisonOperator.NOT_IN : SqlComparisonOperator.IN);
			SqlParameterCollection parameters = node.eval(context);
			String expected = IntStream.range(0, (size + 999) / 1000).mapToObj(group -> {
				int count = Math.min(1000, size - group * 1000);
				return "id " + operator + " (" + String.join(",", java.util.Collections.nCopies(count, "?")) + ")";
			}).collect(java.util.stream.Collectors.joining(conjunction));
			if (size > 1000) {
				expected = "( " + expected + " )";
			}
			assertEquals(expected, parameters.getSql().trim(), operator + " size=" + size);
			assertEquals(size, parameters.getParameterSize());
			assertEquals(values, parameters.getBindParameters().stream()
					.map(holder -> holder.getBindParameter().getValue()).toList());
		}
	}
}
