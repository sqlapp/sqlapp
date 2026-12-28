package dev.sqlapp.data.db.dialect.hirdb;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import dev.sqlapp.jdbc.sql.SqlLexicalSettings;

class HiRDBLexicalSettingsTest {

	@Test
	void exposesHiRDBLexicalSettings() {
		assertEquals(SqlLexicalSettings.builder().nestedBlockComments(true).build(),
				DialectHolder.defaultDialect.getSqlLexicalSettings());
	}
}
