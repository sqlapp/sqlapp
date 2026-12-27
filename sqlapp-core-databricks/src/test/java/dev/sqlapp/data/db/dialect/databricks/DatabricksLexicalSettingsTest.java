package dev.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import dev.sqlapp.jdbc.sql.SqlLexicalSettings;

class DatabricksLexicalSettingsTest {

	@Test
	void exposesDatabricksLexicalSettingsAndMatchesCountSqlSyntax() {
		final Databricks dialect = new Databricks();
		final SqlLexicalSettings expected = SqlLexicalSettings.builder()
				.backslashEscapes(true)
				.doubleQuoteBackslashEscapes(true)
				.dollarQuotedStrings(true)
				.backtickQuotedIdentifiers(true)
				.nestedBlockComments(true)
				.build();
		assertEquals(expected, dialect.getSqlLexicalSettings());
		assertEquals(expected, dialect.getCountSqlSyntax().toLexicalSettings());
	}
}
