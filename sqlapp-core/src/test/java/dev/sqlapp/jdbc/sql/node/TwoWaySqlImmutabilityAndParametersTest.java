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

package dev.sqlapp.jdbc.sql.node;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.IdentifierSyntax;
import dev.sqlapp.data.parameter.ParameterDefinition;
import dev.sqlapp.jdbc.sql.BindParameter;
import dev.sqlapp.jdbc.sql.BindParameterHolder;
import dev.sqlapp.jdbc.sql.MapSqlRegistry;
import dev.sqlapp.jdbc.sql.SqlEvaluationOptions;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;
import dev.sqlapp.jdbc.sql.SqlParser;

/**
 * Phase 3b tests for immutable nodes, concurrent multi-dialect / multi-registry
 * evaluation without cloning, and per-node declared parameter reporting
 * including unknown parameters.
 */
class TwoWaySqlImmutabilityAndParametersTest {

	private final SqlParser parser = SqlParser.getInstance();

	private static Dialect dialectWithQuote(final char open, final char close) {
		return new Dialect(() -> null) {
			@Override
			protected IdentifierSyntax createIdentifierSyntax() {
				return new IdentifierSyntax(open, close);
			}
		};
	}

	@Test
	void sharedTemplateEvaluatesConcurrentlyAcrossDialectsRegistriesAndParameters() throws Exception {
		final SqlNode shared = parser.parse(null, """
				SELECT /*#col;identifier*/
				FROM orders
				WHERE tenant_id = /*tenantId*/0
				  /*include 'extra'*/
				  /*for tag : tags*/
				    AND tag = /*tag*/'x'
				  /*end*/
				""");

		final Dialect doubleQuoteDialect = dialectWithQuote('"', '"');
		final Dialect backtickDialect = dialectWithQuote('`', '`');
		final Dialect bracketDialect = dialectWithQuote('[', ']');

		final MapSqlRegistry regA = new MapSqlRegistry();
		regA.put("extra", "AND region = /*region*/'US'");
		final MapSqlRegistry regB = new MapSqlRegistry();
		regB.put("extra", "AND env = /*env*/'PROD' AND active = 1");

		final int threads = 8;
		final int iterations = 150;
		final ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			final List<Callable<Void>> tasks = new ArrayList<>();
			for (int t = 0; t < threads; t++) {
				final int threadId = t;
				tasks.add(() -> {
					for (int i = 0; i < iterations; i++) {
						final int variant = (threadId + i) % 3;
						final Dialect dialect = variant == 0 ? doubleQuoteDialect
								: variant == 1 ? backtickDialect : bracketDialect;
						final MapSqlRegistry registry = (threadId + i) % 2 == 0 ? regA : regB;
						final String col = "col_" + threadId;
						final int tenantId = threadId * 1000 + i;
						final String tagVal = "tag_" + threadId + "_" + i;
						final Map<String, Object> ctx = (threadId + i) % 2 == 0
								? Map.of("col", col, "tenantId", tenantId, "region", "R" + i, "tags", List.of(tagVal))
								: Map.of("col", col, "tenantId", tenantId, "env", "E" + i, "tags", List.of(tagVal));

						final SqlParameterCollection result = shared.eval(ctx,
								SqlEvaluationOptions.of(dialect, registry));
						final String sql = result.getSql().replaceAll("\\s+", " ").trim();
						final String expectedQuotedCol = variant == 0 ? "\"" + col + "\""
								: variant == 1 ? "`" + col + "`" : "[" + col + "]";
						final String expectedExtra = (threadId + i) % 2 == 0
								? "AND region = ?"
								: "AND env = ? AND active = 1";
						final List<Object> expectedBinds = (threadId + i) % 2 == 0
								? List.of(tenantId, "R" + i, tagVal)
								: List.of(tenantId, "E" + i, tagVal);

						assertTrue(sql.startsWith("SELECT " + expectedQuotedCol + " FROM orders"), sql);
						assertTrue(sql.contains(expectedExtra), sql);
						assertEquals(expectedBinds, result.getBindParameters().stream()
								.flatMap(BindParameterHolder::stream)
								.map(BindParameter::getValue)
								.toList());
					}
					return null;
				});
			}
			for (final Future<Void> f : pool.invokeAll(tasks)) {
				f.get();
			}
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void nestedIncludesNestedForAndReEvalProduceExpectedResults() {
		final Dialect dialect = DialectResolver.getInstance().getDefaultDialect();
		final MapSqlRegistry registry = new MapSqlRegistry();
		registry.put("leaf", "/*item*/'x'");
		registry.put("inner", "/*for item : group*/ /*include 'leaf'*/ /*end*/");
		registry.put("outer", "SELECT /*tenant*/0, /*for group : groups*/ (/*include 'inner'*/) /*end*/");

		final SqlNode root = registry.get("outer", dialect);
		final SqlEvaluationOptions options = SqlEvaluationOptions.of(dialect, registry);
		final SqlParameterCollection evaluated = root.eval(
				Map.of("tenant", 7, "groups", List.of(List.of("a", "b"), List.of("c"))), options);
		assertEquals("SELECT ?, ( ? ? ) ( ? )", evaluated.getSql().replaceAll("\\s+", " ").trim());
		assertEquals(List.of(7, "a", "b", "c"), evaluated.getBindParameters().stream()
				.flatMap(BindParameterHolder::stream).map(BindParameter::getValue).toList());

		// Same include twice is not circular; actual cycle is rejected.
		registry.put("cycleA", "/*include 'cycleB'*/");
		registry.put("cycleB", "/*include 'cycleA'*/");
		final SqlNode cyclic = registry.get("cycleA", dialect);
		assertThrows(IllegalStateException.class, () -> cyclic.eval(Map.of(), options));

		// reEval refreshes scalar and fixed-length array values cleanly.
		final SqlNode rebind = parser.parse(dialect, "SELECT * FROM t WHERE a = /*a*/0 AND id IN /*ids*/(0)");
		final SqlParameterCollection params = rebind.eval(Map.of("a", 1, "ids", List.of(10, 20)),
				SqlEvaluationOptions.of(dialect));
		assertTrue(SqlReEvaluator.reEval(Map.of("a", 2, "ids", List.of(30, 40)), params));
		assertEquals(List.of(2, 30, 40), params.getBindParameters().stream()
				.flatMap(BindParameterHolder::stream).map(BindParameter::getValue).toList());
		assertFalse(SqlReEvaluator.reEval(Map.of("a", 3, "ids", List.of(50)), params));
	}

	private static List<Object> values(final SqlParameterCollection parameters) {
		return parameters.getBindParameters().stream().flatMap(BindParameterHolder::stream)
				.map(BindParameter::getValue).toList();
	}

	@Test
	void parseDialectIsTheDefaultAndEvaluationOptionsTakePrecedence() {
		final Dialect backtick = dialectWithQuote('`', '`');
		final Dialect bracket = dialectWithQuote('[', ']');
		final SqlNode node = parser.parse(backtick, "SELECT /*#col;identifier*/");
		final Map<String, Object> context = Map.of("col", "a b");
		assertEquals("SELECT `a b`", node.eval(context).getSql());
		assertEquals("SELECT `a b`", node.eval(context, SqlEvaluationOptions.of(null, new MapSqlRegistry())).getSql());
		assertEquals("SELECT [a b]", node.eval(context, SqlEvaluationOptions.of(bracket)).getSql());
		assertEquals("SELECT `a b`", node.eval(context).getSql());
		final SqlParameterCollection target = new SqlParameterCollection(bracket);
		node.eval(context, target);
		assertEquals("SELECT [a b]", target.getSql());
	}

	@Test
	void registryTemplatesKeepTheirRegistryAndDefaultsDoNotChangeTheOriginal() {
		final MapSqlRegistry registry = new MapSqlRegistry();
		registry.put("part", "id = /*id*/0");
		registry.put("query", "SELECT 1 WHERE /*include 'part'*/");
		assertEquals("SELECT 1 WHERE id = ?", registry.get("query").eval(Map.of("id", 1)).getSql().trim());

		final SqlNode direct = parser.parse(null, "SELECT 1 WHERE /*include 'part'*/");
		final SqlNode bound = direct.withDefaultOptions(SqlEvaluationOptions.of(null, registry));
		assertEquals(List.of(2), values(bound.eval(Map.of("id", 2))));
		assertTrue(bound.hasUnknownParameters());
		assertThrows(IllegalStateException.class, () -> direct.eval(Map.of("id", 2)));
		assertThrows(IllegalStateException.class, () -> bound.addChildNode(new SqlPartNode()));
	}

	@Test
	void reEvalRejectsArraysThatAnIncludeEvaluatesInsideALoopOrValues() {
		final MapSqlRegistry registry = new MapSqlRegistry();
		registry.put("arr", "AND id IN /*ids*/(0)");
		registry.put("nested", "/*include 'arr'*/");
		// The loop variable hides an outer value with the same name.
		final Map<String, Object> first = Map.of("ids", List.of(9), "groups", List.of(List.of(1, 2)));
		final Map<String, Object> second = Map.of("ids", List.of(7, 8), "groups", List.of(List.of(3, 4)));
		for (final String id : List.of("arr", "nested")) {
			registry.put("query", "SELECT 1 /*for ids : groups*/ /*include '" + id + "'*/ /*end*/");
			final SqlNode node = registry.get("query");
			final SqlParameterCollection parameters = node.eval(first);
			assertFalse(SqlReEvaluator.reEval(second, parameters), id);
			assertFalse(SqlReEvaluator.reEval(second, parameters.clone()), id);
			assertEquals(List.of(1, 2), values(parameters), id);
			assertEquals(List.of(3, 4), values(node.eval(second)), id);
		}
		registry.put("query", "SELECT 1 /*include 'nested'*/");
		final SqlParameterCollection outside = registry.get("query").eval(Map.of("ids", List.of(1, 2)));
		assertTrue(SqlReEvaluator.reEval(Map.of("ids", List.of(3, 4)), outside));
		assertEquals(List.of(3, 4), values(outside));
	}

	@Test
	void ambiguousOrNonAsciiParameterNamesAreNotOmitted() {
		final SqlNode property = parser.parse(null, "SELECT 1 /*if row.Address.city == null*/ A /*end*/");
		assertTrue(property.hasUnknownParameters());
		final SqlNode projection = parser.parse(null, "SELECT 1 /*if isEmpty(($.id in rows))*/ A /*end*/");
		assertTrue(projection.hasUnknownParameters());
		assertNull(projection.getParameterByName("$"));
		assertEquals("rows", projection.getParameterByName("rows").getName());
		final SqlNode japanese = parser.parse(null, "SELECT 1 /*if 顧客ID != null*/ A /*end*/");
		assertEquals(Set.of(new ParameterDefinition("顧客ID")), japanese.getParameters());
	}

	@Test
	void parsedNodesAndCollectionsCannotBeMutatedAfterParsing() {
		final SqlNode node = parser.parse(null, """
				SELECT * FROM t
				WHERE /*if a*/ x = /*b*/0
				-- else if c
				  x = /*d*/0
				-- else
				  x = 1
				/*end*/
				/*%rows columns=(id,name);mapping=(id->uid)*/
				/*%row >;columns=(id)*/
				""");
		assertThrows(UnsupportedOperationException.class, () -> node.getChildNodes().add(new SqlPartNode()));
		assertThrows(UnsupportedOperationException.class, () -> node.getParameters().add(new ParameterDefinition("z")));
		assertThrows(IllegalStateException.class, () -> node.setSql("hacked"));
		assertThrows(IllegalStateException.class, () -> node.setIndex(99));
		assertThrows(IllegalStateException.class, () -> node.addChildNode(new SqlPartNode()));

		final IfNode ifNode = node.getChildNodes().stream()
				.filter(IfNode.class::isInstance).map(IfNode.class::cast).findFirst().orElseThrow();
		assertThrows(UnsupportedOperationException.class, () -> ifNode.getElseIfNodes().clear());
		assertThrows(UnsupportedOperationException.class, () -> ifNode.getChildNodes().clear());
		assertThrows(IllegalStateException.class, () -> ifNode.setElseNode(null));

		final RowsEqualsBindVariableNode rowsNode = node.getChildNodes().stream()
				.filter(RowsEqualsBindVariableNode.class::isInstance)
				.map(RowsEqualsBindVariableNode.class::cast).findFirst().orElseThrow();
		assertThrows(UnsupportedOperationException.class, () -> rowsNode.getColumns().clear());
		assertThrows(UnsupportedOperationException.class, () -> rowsNode.getMapping().clear());

		final RowComparisonOperatorBindVariableNode rowNode = node.getChildNodes().stream()
				.filter(RowComparisonOperatorBindVariableNode.class::isInstance)
				.map(RowComparisonOperatorBindVariableNode.class::cast).findFirst().orElseThrow();
		assertThrows(UnsupportedOperationException.class, () -> rowNode.getColumns().clear());
	}

	@Test
	void parameterReportingExcludesLoopLocalsMethodsAndNewTypeNames() {
		final SqlNode node = parser.parse(null, """
				SELECT * FROM t
				WHERE created_at >= /*new java.util.Date()*/'2026-01-01'
				  AND updated_at >= /*new java.util.Date(sinceEpoch)*/'2026-01-01'
				  AND ts <= /*java.lang.System.currentTimeMillis()*/0
				  AND name = /*user.getName().trim()*/'a'
				  /*if isNotEmpty(filter)*/
				    AND code = /*filter*/'x'
				  /*end*/
				  /*for item : items*/
				    AND (v = /*item.value*/0 OR idx = /*item_index*/0 OR shared = /*outerVar*/0)
				  /*end*/
				""");
		final Set<String> names = node.getParameters().stream()
				.filter(p -> !p.isUnknown())
				.map(ParameterDefinition::getName)
				.collect(Collectors.toSet());
		assertEquals(Set.of("sinceEpoch", "user", "filter", "items", "outerVar"), names);
		assertFalse(names.contains("java"));
		assertFalse(names.contains("item"));
		assertFalse(names.contains("item_index"));
		assertFalse(names.contains("getName"));
		assertFalse(names.contains("trim"));
		assertFalse(names.contains("isNotEmpty"));
		assertFalse(node.hasUnknownParameters());
	}

	@Test
	void staticallyUndeterminableParametersAreReportedAsUnknown() {
		// IncludeNode -> unknown
		final SqlNode withInclude = parser.parse(null, "SELECT * FROM t WHERE a = /*a*/1 /*include 'extra'*/");
		assertTrue(withInclude.hasUnknownParameters());
		assertTrue(withInclude.getParameters().contains(ParameterDefinition.unknown()));
		assertEquals("a", withInclude.getParameterByName("a").getName());
		assertNull(withInclude.getParameterByName("extra"));

		// MVEL 'this' -> unknown
		final SqlNode withThis = parser.parse(null, "SELECT /*this.get(key)*/0");
		assertTrue(withThis.hasUnknownParameters());
		assertTrue(withThis.getParameters().contains(ParameterDefinition.unknown()));
		assertEquals("key", withThis.getParameterByName("key").getName());

		// Dynamic ROWS / ROW / schemaless VALUES -> unknown
		assertTrue(parser.parse(null, "SELECT * FROM t WHERE 1=1 /*%rows keyType=PRIMARY_KEY*/").hasUnknownParameters());
		assertTrue(parser.parse(null, "SELECT * FROM t WHERE 1=1 /*%row >;keyType=PRIMARY_KEY*/").hasUnknownParameters());
		assertTrue(parser.parse(null, "/*%values*/VALUES(1, 'a')/*END*/").hasUnknownParameters());

		// VALUES with explicit bind directives knows its bindings
		final SqlNode explicitValues = parser.parse(null, "/*%values*/VALUES(/*id*/0, /*name*/'a')/*END*/");
		assertFalse(explicitValues.hasUnknownParameters());
		assertEquals(Set.of("id", "name"), explicitValues.getParameters().stream()
				.map(ParameterDefinition::getName).collect(Collectors.toSet()));

		// ParameterDefinition.unknown() properties
		assertTrue(ParameterDefinition.unknown().isUnknown());
		assertNull(ParameterDefinition.unknown().getName());
	}
}
