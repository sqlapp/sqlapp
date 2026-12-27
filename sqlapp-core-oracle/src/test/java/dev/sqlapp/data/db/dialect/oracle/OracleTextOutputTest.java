/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.oracle.metadata.OracleMetadataUtils;
import dev.sqlapp.data.db.metadata.SqlNodeCache;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.exceptions.SqlSecurityException;
import dev.sqlapp.jdbc.sql.SqlParser;

/** SQL text output of two-way SQL. */
class OracleTextOutputTest {

	private static String sql(final Dialect dialect, final String template, final Object value) {
		return SqlParser.getInstance().parse(dialect, template).eval(Map.of("v", value)).getSql();
	}

	@Test
	void dictionaryViewsFollowThePrivilege() {
		final var cache = SqlNodeCache.getInstance(OracleMetadataUtils.class);
		final ParametersContext dba = new ParametersContext();
		dba.putAll(Map.of("dbaOrAll", "DBA", "dbaOrUser", "DBA"));
		final ParametersContext user = new ParametersContext();
		user.putAll(Map.of("dbaOrAll", "ALL", "dbaOrUser", "USER"));
		for (final String name : java.util.List.of("publicSynonyms", "synonyms", "triggers", "users", "schemas",
				"roleMembers")) {
			assertFrom("DBA_", cache.getString(name + ".sql").eval(dba).getSql(), name);
			assertFrom("roleMembers".equals(name) ? "USER_" : "ALL_",
					cache.getString(name + ".sql").eval(user).getSql(), name);
		}
	}

	private static void assertFrom(final String prefix, final String sql, final String name) {
		assertTrue(java.util.regex.Pattern.compile("FROM \"?" + prefix + "(SYNONYMS|TRIGGERS|USERS|ROLE_PRIVS)\"?\\s")
				.matcher(sql).find(), name + ": " + sql);
	}

	@Test
	void datesAreWrittenWithTheirFormat() {
		assertEquals("TO_DATE('2026-01-02 00:00:00', 'YYYY-MM-DD HH24:MI:SS')",
				sql(DialectHolder.defaultDialect, "/*#v;literal*/", java.time.LocalDate.of(2026, 1, 2)));
	}

	@Test
	void timesWithoutALiteralFormAreRefused() {
		assertThrows(SqlSecurityException.class,
				() -> sql(DialectHolder.defaultDialect, "/*#v;literal*/", java.time.LocalTime.of(3, 4, 5)));
	}
}
