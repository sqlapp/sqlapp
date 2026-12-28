/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core.
 */
package dev.sqlapp.data.db.dialect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;

/**
 * {@link LiteralSyntax} and its creation through
 * {@link Dialect#createLiteralSyntax()}.
 */
class LiteralSyntaxTest {

	private static final Dialect DIALECT = new Dialect(null) {
		private static final long serialVersionUID = 1L;
	};

	@Test
	void defaultRulesRefuseBackslashesAndNul() {
		final LiteralSyntax syntax = DIALECT.getLiteralSyntax();
		assertEquals(LiteralSyntax.Backslash.REJECTED, syntax.getBackslash());
		assertEquals("'it''s'", syntax.toStringLiteral("it's"));
		assertNull(syntax.toStringLiteral(null));
		assertThrows(IllegalArgumentException.class, () -> syntax.toStringLiteral("a\\b"));
		assertThrows(IllegalArgumentException.class, () -> syntax.toStringLiteral("a\0b"));
	}

	@Test
	void ordinaryBackslashIsWrittenAsItIs() {
		final LiteralSyntax syntax = new LiteralSyntax(DIALECT, LiteralSyntax.Backslash.ORDINARY);
		assertEquals("'a\\b''c'", syntax.toStringLiteral("a\\b'c"));
		assertThrows(IllegalArgumentException.class, () -> syntax.toStringLiteral("a\0b"));
	}

	@Test
	void columnValuesUseTheDataTypeLiteral() {
		final Column column = new Column("NAME").setDataType(DataType.VARCHAR).setLength(10);
		assertEquals("'it''s'", DIALECT.getSqlValueDefinition(column, "it's"));
		assertEquals("NULL", DIALECT.getSqlValueDefinition(column, null));
		column.setNotNull(true).setDefaultValue("'x'");
		assertEquals("'x'", DIALECT.getSqlValueDefinition(column, null));
		assertEquals("12", DIALECT.getSqlValueDefinition(new Column("N").setDataType(DataType.INT), 12));
	}

	@Test
	void dialectCreatesItsSyntaxOnceAndDelegatesToIt() {
		final int[] created = { 0 };
		final Dialect dialect = new Dialect(null) {
			private static final long serialVersionUID = 1L;

			@Override
			protected LiteralSyntax createLiteralSyntax() {
				created[0]++;
				return new LiteralSyntax(this, LiteralSyntax.Backslash.ORDINARY) {
					@Override
					public String getSqlValueDefinition(final Column column, final Object value) {
						return value == null ? "NULL" : "<" + value + ">";
					}
				};
			}
		};
		assertSame(dialect.getLiteralSyntax(), dialect.getLiteralSyntax());
		assertEquals("'a\\b'", dialect.toStringLiteral("a\\b"));
		assertEquals("<1>", dialect.getSqlValueDefinition(new Column("N").setDataType(DataType.INT), 1));
		assertEquals(1, created[0]);
	}
}
