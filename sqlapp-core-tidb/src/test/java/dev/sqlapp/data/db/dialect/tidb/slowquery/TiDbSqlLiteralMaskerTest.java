/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.slowquery;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class TiDbSqlLiteralMaskerTest {
	@Test
	void preservesQuotedIdentifiersWhileRemovingLiteralsAndEveryCommentForm() {
		var masked = TiDbSqlLiteralMasker.mask("SELECT `t``ab`, `id2`, 'secret', \"private\", 0x1234, 4.5 "
				+ "FROM `orders` # password\nWHERE id=3 /* token */ -- hidden\nAND flag=b'101'");
		assertTrue(masked.maskable());
		assertTrue(masked.maskedText().contains("\"t`ab\""), masked.maskedText());
		assertTrue(masked.maskedText().contains("\"id2\""), masked.maskedText());
		for (String value : java.util.List.of("secret", "private", "1234", "4.5", "password", "token", "hidden", "101"))
			assertFalse(masked.maskedText().contains(value), masked.maskedText());
		assertNotNull(masked.fingerprint());
	}

	@Test
	void rejectsUnknownEscapeModesAndUnclosedTokens() {
		for (String sql : java.util.List.of("SELECT 'a\\'secret'", "SELECT `a\\b`", "SELECT 'secret", "SELECT `table", "SELECT /* secret")) {
			var result = TiDbSqlLiteralMasker.mask(sql);
			assertFalse(result.maskable());
			assertNull(result.maskedText());
			assertNull(result.fingerprint());
		}
	}
}
