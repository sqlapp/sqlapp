package dev.sqlapp.data.db.dialect.db2.i;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import dev.sqlapp.jdbc.sql.SqlLexicalSettings;

class Db2ILexicalSettingsTest {

	@Test
	void inheritsDb2NestedBlockCommentsAndMatchesCountSqlSyntax() {
		final Db2I75 dialect = new Db2I75();
		final SqlLexicalSettings expected = SqlLexicalSettings.builder().nestedBlockComments(true).build();
		assertEquals(expected, dialect.getSqlLexicalSettings());
		assertEquals(expected, dialect.getCountSqlSyntax().toLexicalSettings());
	}
}
