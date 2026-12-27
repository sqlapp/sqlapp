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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.util.SqlSplitter;
import dev.sqlapp.data.db.dialect.util.SqlSplitter.SplitResult;
import dev.sqlapp.data.db.sql.RowComparisonOperator;
import dev.sqlapp.exceptions.SqlParseException;
import dev.sqlapp.jdbc.sql.node.RowComparisonOperatorBindVariableNode;
import dev.sqlapp.jdbc.sql.node.RowsEqualsBindVariableNode;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/** The {@code /*%name*&#47;} directives. */
class TwoWaySqlDirectiveTest {

	private static SqlNode parse(final String sql) {
		return SqlParser.getInstance().parse(null, sql);
	}

	private static String parseError(final String sql) {
		return assertThrows(SqlParseException.class, () -> parse(sql), sql).getMessage();
	}

	@Test
	void removedSpellingsNameTheNewForm() {
		final Map<String, String> removed = Map.of("/*VALUES*/VALUES (1)/*end*/", "/*%values*/",
				"/*ROWS=(target=ROOT)*/", "/*%rows ", "/*ROW>=(columns=(A))*/", "/*%row ",
				"/*query(generatedKey=RETURN_GENERATED_KEYS)*/", "/*%statement ", "/*@name=x;type=int@*/",
				"/*%param ", "/*@in x*/", "/*%in ", "/*@out x*/", "/*%out ");
		removed.forEach((sql, replacement) -> {
			final String message = parseError(sql);
			assertTrue(message.contains(replacement), message);
		});
		// Ordinary comments and binds with similar text are unaffected.
		assertEquals("/*@author x*/ SELECT ?", parse("/*@author x*/ SELECT /*VALUES*/0").eval(Map.of("VALUES", 1)).getSql());
	}

	@Test
	void statementSetsOnlyTheGivenOptions() {
		final SqlParameterCollection keys = parse("/*%statement generatedKeys=true*/\nINSERT INTO t VALUES (1)")
				.eval(Map.of());
		assertEquals(GeneratedKey.RETURN_GENERATED_KEYS, keys.getGeneratedKey());
		assertNull(keys.getFetchSize());
		assertNull(keys.getResultSetType());
		assertEquals("INSERT INTO t VALUES (1)", keys.getSql().trim());

		final SqlParameterCollection query = parse(
				"/*%statement resultSetType=TYPE_SCROLL_INSENSITIVE; fetchSize=10;fetchDirection=fetch_reverse;"
						+ "resultSetConcurrency=CONCUR_UPDATABLE;resultSetHoldability=HOLD_CURSORS_OVER_COMMIT*/SELECT 1")
				.eval(Map.of());
		assertEquals(10, query.getFetchSize());
		assertEquals(ResultSetType.TYPE_SCROLL_INSENSITIVE, query.getResultSetType());
		assertEquals(ResultSetConcurrency.CONCUR_UPDATABLE, query.getResultSetConcurrency());
		assertEquals(ResultSetHoldability.HOLD_CURSORS_OVER_COMMIT, query.getResultSetHoldability());
		assertEquals(FetchDirection.FETCH_REVERSE, query.getFetchDirection());
		assertNull(query.getGeneratedKey());
	}

	@Test
	void statementRejectsInvalidSettings() {
		for (final String options : List.of("", "fetchSzie=10", "fetchSize=x", "generatedKeys=yes",
				"resultSetType=SCROLL", "fetchSize=1;fetchSize=2", "fetchSize",
				"generatedKeys=true;resultSetType=TYPE_FORWARD_ONLY")) {
			parseError("/*%statement " + options + "*/SELECT 1");
		}
		parseError("/*%statement fetchSize=1*/SELECT 1/*%statement fetchSize=2*/");
		parseError("/*if a*//*%statement fetchSize=1*/SELECT 1/*end*/");
		parseError("/*for a : b*//*%statement fetchSize=1*/SELECT 1/*end*/");
		parseError("/*%values*/VALUES (/*%statement fetchSize=1*/1)/*end*/");
	}

	@Test
	void rowsAndRowReadTheirOptions() {
		final RowsEqualsBindVariableNode rows = (RowsEqualsBindVariableNode) parse(
				"/*%rows mapping=(A->B, C->D);columns=(A,C);prefix=c.;target=ROOT;keyType=PRIMARY_KEY*/").getChildNodes()
				.get(0);
		assertEquals(List.of("A", "C"), rows.getColumns());
		assertEquals("D", rows.getMapping().get("C"));
		assertEquals("c.", rows.getPrefix());
		assertEquals("ROOT", rows.getTarget());
		for (final RowComparisonOperator operator : RowComparisonOperator.values()) {
			final var row = (RowComparisonOperatorBindVariableNode) parse(
					"/*%row " + operator.getSymbol() + ";columns=(A)*/").getChildNodes().get(0);
			assertEquals(operator, row.getRowComparisonOperator());
		}
		for (final String directive : List.of("row columns=(A)", "row", "row <>;columns=(A)", "rows column=(A)",
				"rows columns=A", "rows columns=()", "rows mapping=(A)", "rows target=CHILD", "rows keyType=X")) {
			parseError("/*%" + directive + "*/");
		}
	}

	@Test
	void otherDirectivesRejectUnexpectedText() {
		for (final String sql : List.of("/*%unknown*/", "/*%*/", "/*%count x*/", "/*%values x*/VALUES (1)/*end*/",
				"/*%values*/SELECT 1/*end*/", "/*%param*/", "/*%param x;type=int*/", "/*%param x;size=1*/", "/*%in*/",
				"/*%out */")) {
			parseError(sql);
		}
	}

	@Test
	void splittingKeepsLeadingDirectivesWithTheirStatement() {
		final List<SplitResult> results = new SqlSplitter().parse("""
				-- parent
				/*%statement generatedKeys=true*/
				INSERT INTO orders (name) VALUES (/*name*/'x');
				/* child */
				INSERT INTO order_lines (order_id) VALUES (/*ID*/0);
				""");
		final List<SqlNode> nodes = results.stream().filter(r -> !r.getTextType().isComment())
				.map(r -> parse(r.getText())).toList();
		assertEquals(2, nodes.size());
		assertTrue(nodes.get(0).returnsGeneratedKeys());
		assertFalse(nodes.get(1).returnsGeneratedKeys());
		assertEquals(2, results.stream().filter(r -> r.getTextType().isComment()).count());
		assertThrows(IllegalArgumentException.class,
				() -> new SqlSplitter().parse("SELECT 1;\n/*%statement fetchSize=1*/\n"));
	}
}
