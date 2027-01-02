/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.jdbc.bulk.GeneratedKeyCounterProvider;

class Firebird20SequenceNextValuesTest {

	private static Dialect dialect(int major, int minor) {
		return DialectResolver.getInstance().getDialect("Firebird", major, minor);
	}

	@ParameterizedTest
	@CsvSource({ "2,0", "2,5", "3,0", "4,0", "5,0" })
	void fetchesValuesInOneBlock(int major, int minor) {
		var dialect = dialect(major, minor);
		String sql = dialect.createSqlFactoryRegistry()
				.createSqlRequired(new Sequence("s \"1"), SqlType.SEQUENCE_NEXT_VALUES).getFirst().getSqlText();
		assertTrue(sql.startsWith("EXECUTE BLOCK (requested INTEGER = /*"), sql);
		assertTrue(sql.contains("NEXT VALUE FOR \"s \"\"1\";"), sql);
		assertTrue(dialect.supportsSequence());
		assertTrue(dialect.supportsSequencePreallocation());
		assertEquals(major >= 3, dialect.supportsIdentity());
		assertEquals(major >= 3, GeneratedKeyCounterProvider.find(dialect).isPresent());
	}

	@Test
	void rejectsUnsupportedInput() {
		assertThrows(IllegalArgumentException.class, () -> dialect(5, 0).createSqlFactoryRegistry()
				.createSqlRequired(new Sequence(), SqlType.SEQUENCE_NEXT_VALUES));
		assertFalse(dialect(1, 5).supportsSequencePreallocation());
	}
}
