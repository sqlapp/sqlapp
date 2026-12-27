package dev.sqlapp.data.db.dialect.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;

/**
 * String literal output of Oracle.
 */
class OracleStringLiteralTest {
	@Test
	void backslashIsAnOrdinaryCharacter() {
		final Dialect dialect = new Oracle(() -> null);
		assertEquals("'C:\\tmp'", dialect.toStringLiteral("C:\\tmp"));
		// a\' OR 1=1 -- stays inside the literal
		assertEquals("'a\\'' OR 1=1 --'", dialect.toStringLiteral("a\\' OR 1=1 --"));
		assertEquals("'O''Reilly'", dialect.toStringLiteral("O'Reilly"));
		assertThrows(IllegalArgumentException.class, () -> dialect.toStringLiteral("a\0b"));
	}
}
