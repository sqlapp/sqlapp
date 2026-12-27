package dev.sqlapp.data.db.dialect.clickhouse;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import dev.sqlapp.jdbc.sql.SqlLexicalSettings;

class ClickHouseLexicalSettingsTest {

	@Test
	void exposesClickHouseLexicalSettings() {
		assertEquals(SqlLexicalSettings.builder()
				.backslashEscapes(true)
				.doubleQuoteBackslashEscapes(true)
				.backtickBackslashEscapes(true)
				.backtickQuotedIdentifiers(true)
				.hashLineComments(true)
				.build(), DialectHolder.clickhouse248.getSqlLexicalSettings());
	}
}
