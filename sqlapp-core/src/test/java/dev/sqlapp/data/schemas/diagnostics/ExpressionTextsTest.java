/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import dev.sqlapp.data.schemas.Difference;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.SchemaProperties;
import dev.sqlapp.data.schemas.diagnostics.ExpressionTexts.Comparison;
import dev.sqlapp.data.schemas.diagnostics.ExpressionTexts.Outcome;
import dev.sqlapp.data.schemas.diagnostics.ExpressionTexts.Target;

class ExpressionTextsTest {

	@Test
	void targetsNameTheExpressionProperties() {
		assertTrue(Target.COLUMN.contains(SchemaProperties.DEFAULT_VALUE.getLabel()));
		assertTrue(Target.COLUMN.contains(SchemaProperties.ON_UPDATE.getLabel()));
		assertTrue(Target.COLUMN.contains(SchemaProperties.FORMULA.getLabel()));
		assertTrue(Target.COLUMN.contains(SchemaProperties.CHECK.getLabel()));
		assertTrue(Target.CONSTRAINT.contains(SchemaProperties.EXPRESSION.getLabel()));
		assertTrue(Target.INDEX.contains(SchemaProperties.WHERE.getLabel()));
		assertTrue(Target.VIEW.contains(SchemaProperties.STATEMENT.getLabel()));
		assertTrue(Target.VIEW.contains(SchemaProperties.DEFINITION.getLabel()));
		assertTrue(Target.INDEX.contains(SchemaProperties.WHERE.getLabel().toUpperCase(java.util.Locale.ROOT)));
		assertFalse(Target.INDEX.contains(SchemaProperties.UNIQUE.getLabel()));
		assertFalse(Target.INDEX.contains(null));
	}

	@Test
	void trivialNormalizationKeepsMeaningfulText() {
		assertTrue(ExpressionTexts.sameText("((status  >=   0))", "status >= 0"));
		assertTrue(ExpressionTexts.sameText("f( a , b )", "f(a,b)"));
		assertTrue(ExpressionTexts.sameText("SELECT id,  name\nFROM t", "SELECT id, name FROM t"));
		assertEquals("a = 'x  y'", ExpressionTexts.normalize("( a  =  'x  y' )"));
		assertFalse(ExpressionTexts.sameText("x = 'a  b'", "x = 'a b'"));
		assertFalse(ExpressionTexts.sameText("\"A  B\" = 1", "\"A B\" = 1"));
		assertFalse(ExpressionTexts.sameText("(a) + (b)", "a) + (b"));
		assertFalse(ExpressionTexts.sameText("STATUS >= 0", "status >= 0"));
		assertFalse(ExpressionTexts.sameText("([salary]>=(0))", "salary >= 0"));
	}

	@Test
	void indexPredicateDifferences() {
		final Comparison same = only(Target.INDEX,
				new Index("ix").setWhere("deleted_at IS NULL").diff(new Index("ix").setWhere("(deleted_at  IS NULL)"),
						DefaultSchemaEqualsHandler.DEFAULT_INSTANCE));
		assertEquals(Outcome.SAME_TEXT, same.outcome());

		final Comparison rewritten = only(Target.INDEX, new Index("ix").setWhere("deleted_at IS NULL")
				.diff(new Index("ix").setWhere("([deleted_at] IS NULL)"), DefaultSchemaEqualsHandler.DEFAULT_INSTANCE));
		assertEquals(Outcome.TEXT_DIFFERENT, rewritten.outcome());
		assertEquals("deleted_at IS NULL", rewritten.expected());
		assertEquals("([deleted_at] IS NULL)", rewritten.actual());

		final Comparison cleared = only(Target.INDEX, new Index("ix").setWhere("deleted_at IS NULL")
				.diff(new Index("ix"), DefaultSchemaEqualsHandler.DEFAULT_INSTANCE));
		assertEquals(Outcome.NOT_EXPRESSION, cleared.outcome(), "a removed predicate is a decided change");
		assertNull(cleared.expected());
	}

	@Test
	void checkAndColumnDifferences() {
		final Comparison check = only(Target.CONSTRAINT, new CheckConstraint("ck", "salary >= 0")
				.diff(new CheckConstraint("ck", "([salary]>=(0))"), DefaultSchemaEqualsHandler.DEFAULT_INSTANCE));
		assertEquals(Outcome.TEXT_DIFFERENT, check.outcome());

		final DbObjectDifference column = new Column("status").setDefaultValue("0")
				.diff(new Column("status").setDefaultValue("((0))"), DefaultSchemaEqualsHandler.DEFAULT_INSTANCE);
		assertEquals(Outcome.SAME_TEXT, only(Target.COLUMN, column).outcome());
		assertEquals(Outcome.NOT_EXPRESSION, only(Target.CONSTRAINT, column).outcome(),
				"a default is not an expression of a constraint");
		assertEquals(Outcome.NOT_EXPRESSION, only(null, column).outcome());
	}

	@Test
	void textOfValues() {
		assertEquals("a", ExpressionTexts.text("a"));
		assertEquals("SELECT 1\nFROM t", ExpressionTexts.text(List.of("SELECT 1", "FROM t")));
		assertNull(ExpressionTexts.text(List.of()));
		assertNull(ExpressionTexts.text(List.of(1)));
		assertNull(ExpressionTexts.text(1));
		assertNull(ExpressionTexts.text(null));
	}

	private static Comparison only(final Target target, final DbObjectDifference difference) {
		final Map<String, Difference<?>> changed = difference.getChangedProperties();
		assertEquals(1, changed.size(), changed::toString);
		final Map.Entry<String, Difference<?>> entry = changed.entrySet().iterator().next();
		return ExpressionTexts.compare(target, entry.getKey(), entry.getValue());
	}
}
