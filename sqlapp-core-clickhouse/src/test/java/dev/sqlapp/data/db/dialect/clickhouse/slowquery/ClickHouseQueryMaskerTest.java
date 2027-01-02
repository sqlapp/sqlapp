/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.slowquery;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;

class ClickHouseQueryMaskerTest {
	@Test
	void masksBareAndStructuredSettingsValuesAndKeepsTheOuterQuery() {
		var masked = ClickHouseQueryMasker.mask("SELECT * FROM (SELECT 1 SETTINGS param_value=unquoted_secret, "
				+ "param_list=['secret', 'second']) WHERE id=42 FORMAT JSON");
		assertTrue(masked.maskable());
		assertFalse(masked.maskedText().contains("secret"));
		assertFalse(masked.maskedText().contains("second"));
		assertTrue(masked.maskedText().contains("WHERE id=? FORMAT JSON"));
		assertTrue(ClickHouseQueryMasker.mask("SELECT 1 SETTINGS param_value=unquoted_secret FORMAT JSON")
				.maskedText().contains("param_value= ? FORMAT JSON"));
		assertTrue(ClickHouseQueryMasker.mask("SELECT settings, `settings` FROM t WHERE settings = 'secret'").maskable());
		assertFalse(ClickHouseQueryMasker.mask("SELECT 1 SETTINGS param_value=").maskable());
	}
	@Test
	void masksNativeStringsHeredocsNumbersAndEveryCommentStyle() {
		var result = ClickHouseQueryMasker.mask("/* outer /* secret */ hidden */ SELECT 'sec\\'ret', 'a''secret', "
				+ "$tag$secret /* not a comment */$tag$, $$secret$$, 0xDEADBEEF, 0b101010, 0o123, 1.23e-7, "
				+ "`quoted column`, \"MixedCase\" FROM db.t -- secret\n WHERE id = 123 // secret\n #!secret\n # secret\n");
		assertTrue(result.maskable());
		assertFalse(result.maskedText().contains("secret"));
		assertFalse(result.maskedText().contains("ret"));
		assertFalse(result.maskedText().contains("123"));
		assertFalse(result.maskedText().contains("DEADBEEF"));
		assertFalse(result.maskedText().contains("101010"));
		assertTrue(result.maskedText().contains("`quoted column`"));
		assertTrue(result.maskedText().contains("\"MixedCase\""));
		assertNotNull(result.fingerprint());
	}

	@Test
	void withholdsPayloadsTruncationAmbiguousNamesAndMultipleStatements() {
		for (String sql : List.of("INSERT INTO t FORMAT CSV\nsecret,123", "INSERT INTO t VALUES ('secret')",
				"WITH 1 AS x INSERT INTO t FORMAT RawBLOB secret", "CREATE USER u IDENTIFIED BY 'secret'",
				"SELECT 'unterminated secret", "SELECT $tag$secret", "SELECT 1 /* secret",
				"SELECT 1; SELECT secret", "SELECT `ambiguous\\` secret`, 1", "SELECT 1 \\ secret")) {
			var masked = ClickHouseQueryMasker.mask(sql);
			assertFalse(masked.maskable());
			assertNull(masked.maskedText());
			assertNull(masked.fingerprint());
		}
	}

	@Test
	void fingerprintsEquivalentLiteralsAndSupportsCtes() {
		assertEquals(ClickHouseQueryMasker.mask("SELECT 'first', 123").fingerprint(),
				ClickHouseQueryMasker.mask("SELECT 'second', 456").fingerprint());
		assertTrue(ClickHouseQueryMasker.mask("WITH 'secret' AS value SELECT value; -- trailing comment").maskable());
		assertFalse(ClickHouseQueryMasker.mask("WITH 'secret' AS value SELECT value").maskedText().contains("secret"));
	}
}
