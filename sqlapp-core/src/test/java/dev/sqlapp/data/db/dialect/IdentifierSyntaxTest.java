/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core.
 */
package dev.sqlapp.data.db.dialect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * {@link IdentifierSyntax} and its creation through
 * {@link Dialect#createIdentifierSyntax()}.
 */
class IdentifierSyntaxTest {

	@Test
	void standardRulesQuoteNamesThatAreNotUnquotedUpperCase() {
		final IdentifierSyntax syntax = new IdentifierSyntax();
		assertEquals('"', syntax.getOpenQuote());
		assertEquals(DefaultCase.UpperCase, syntax.getDefaultCase());
		assertFalse(syntax.needQuote("CUSTOMER"));
		assertTrue(syntax.needQuote("Customer"));
		assertTrue(syntax.needQuote("A B"));
		assertFalse(syntax.needQuote("\"A B\""));
		assertEquals("\"A\"\"B\"", syntax.quoteIdentifier("A\"B"));
		assertEquals("\"CUSTOMER\"", syntax.quoteIdentifier("CUSTOMER"));
	}

	@Test
	void caseSettingsDecideQuotingAndStoredCase() {
		final IdentifierSyntax upper = new IdentifierSyntax();
		assertEquals("ABC", upper.nativeCaseString("abc"));

		final IdentifierSyntax lower = new IdentifierSyntax('`', '`', DefaultCase.LowerCase, false);
		assertFalse(lower.needQuote("customer"));
		assertTrue(lower.needQuote("CUSTOMER"));
		assertEquals("abc", lower.nativeCaseString("ABC"));
		assertEquals("`ABC`", lower.nativeCaseString("`ABC`"));

		final IdentifierSyntax mixed = new IdentifierSyntax('[', ']', DefaultCase.NonConvert, true);
		assertFalse(mixed.needQuote("Customer"));
		assertEquals("Abc", mixed.nativeCaseString("Abc"));
		assertEquals("[A]]B]", mixed.quote("A]B"));
		assertEquals("A]B", mixed.unquote("[A]]B]"));
	}

	@Test
	void fullNamesQuoteEachNonEmptyPart() {
		final IdentifierSyntax syntax = new IdentifierSyntax();
		assertEquals("C.\"s\".T", syntax.getObjectFullName("C", "s", "T"));
		assertEquals("S.T", syntax.getObjectFullName("S", "T"));
		assertEquals("T", syntax.getObjectFullName(null, "", "T"));
		assertEquals("\"t\"", syntax.getObjectFullName("t"));
	}

	@Test
	void dialectCreatesItsSyntaxOnceAndDelegatesToIt() {
		final int[] created = { 0 };
		final Dialect dialect = new Dialect(null) {
			private static final long serialVersionUID = 1L;

			@Override
			protected IdentifierSyntax createIdentifierSyntax() {
				created[0]++;
				return new IdentifierSyntax('[', ']') {
					@Override
					public boolean needQuote(final String target) {
						return target != null && !target.isEmpty() && !isQuoted(target);
					}
				};
			}
		};
		assertSame(dialect.getIdentifierSyntax(), dialect.getIdentifierSyntax());
		assertEquals("[ID]", dialect.quote("ID"));
		assertEquals("ID", dialect.unquote("[ID]"));
		assertEquals("[ID]", dialect.quoteIdentifier("ID"));
		assertEquals("[S].[T]", dialect.getObjectFullName("S", "T"));
		assertEquals(1, created[0]);
	}
}
