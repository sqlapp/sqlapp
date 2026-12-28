/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.hirdb;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class HiRDBSqlSplitterTest {
	private void assertStatements(String definition) {
		var statements = DialectHolder.defaultDialect.getSqlScriptSyntax().createSqlSplitter()
				.parse(definition + "; SELECT ID FROM APP.T;");
		assertEquals(2, statements.size());
		assertEquals(definition, statements.getFirst().getText().strip());
		assertEquals("SELECT ID FROM APP.T", statements.getLast().getText().strip());
	}

	@Test
	void keepsMultipleTypeMethodsAndNestedControlFlowTogether() {
		assertStatements("CREATE TYPE APP.TY CONSTRUCTOR PUBLIC (PUBLIC VALUE INTEGER, "
				+ "PUBLIC FUNCTION F() RETURNS INTEGER BEGIN IF 1=1 THEN RETURN 1; END IF; END, "
				+ "PUBLIC FUNCTION G() RETURNS INTEGER BEGIN RETURN CASE WHEN 1=1 THEN 2 ELSE 3 END; END)");
	}

	@Test
	void ignoresQuotedAndCommentedParenthesesAndSeparators() {
		assertStatements("CREATE TYPE APP.TY CONSTRUCTOR PUBLIC (PUBLIC \"A)\" VARCHAR(20), "
				+ "/* ) ; /* nested ) */ */ PUBLIC FUNCTION F() RETURNS VARCHAR(20) "
				+ "BEGIN RETURN 'x'');('; END, -- ) ;\n"
				+ "PUBLIC FUNCTION G() RETURNS INTEGER BEGIN RETURN 2; END)");
	}

	@Test
	void retainsAttributeOnlyTypesAndStandaloneRoutines() {
		assertStatements("CREATE TYPE APP.TY CONSTRUCTOR PUBLIC (PUBLIC VALUE DECIMAL(10,2))");
		assertStatements("CREATE TYPE APP.TY CONSTRUCTOR PUBLIC");
		assertStatements("CREATE FUNCTION APP.F() RETURNS INTEGER BEGIN IF 1=1 THEN RETURN 1; END IF; END");
	}

	@Test
	void rejectsUnclosedTypeDefinitions() {
		assertThrows(dev.sqlapp.exceptions.InvalidTextException.class, () -> DialectHolder.defaultDialect.getSqlScriptSyntax()
				.createSqlSplitter().parse("CREATE TYPE APP.TY (PUBLIC VALUE INTEGER;"));
	}
}
