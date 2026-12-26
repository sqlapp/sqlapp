/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigInteger;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Sequence;

class VerticaSequenceNextValueCreateTest {
	private static List<String> create(final Sequence sequence) {
		return DialectResolver.getInstance().getDialect("Vertica Database", 12, 0).createSqlFactoryRegistry()
				.createSql(sequence, SqlType.CREATE).stream().map(SqlOperation::getSqlText)
				.map(sql -> sql.replaceAll("\\s+", " ").trim()).toList();
	}

	/** Oracle reports no start value, only the next one. */
	@Test
	void createStartsAtTheNextValue() {
		var sequence = new Sequence("S").setNextValue(BigInteger.valueOf(42));
		assertEquals(List.of("CREATE SEQUENCE IF NOT EXISTS S START WITH 42"), create(sequence));
		assertEquals(List.of("CREATE SEQUENCE IF NOT EXISTS S START WITH 42"), create(sequence.setStartValue(BigInteger.ONE)));
		assertEquals(BigInteger.ONE, sequence.getStartValue());
	}

	@Test
	void createKeepsTheStartValueWithoutANextValue() {
		assertEquals(List.of("CREATE SEQUENCE IF NOT EXISTS S START WITH 2"), create(new Sequence("S").setStartValue(BigInteger.TWO)));
	}
}
