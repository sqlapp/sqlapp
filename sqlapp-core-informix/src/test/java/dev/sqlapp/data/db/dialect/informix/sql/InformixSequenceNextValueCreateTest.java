/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigInteger;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Sequence;

class InformixSequenceNextValueCreateTest {
	private static List<String> create(final Sequence sequence) {
		return DialectResolver.getInstance().getDialect("Informix Dynamic Server", 14, 10).createSqlFactoryRegistry()
				.createSql(sequence, SqlType.CREATE).stream().map(SqlOperation::getSqlText)
				.map(sql -> sql.replaceAll("\\s+", " ").trim()).toList();
	}

	/** Oracle reports no start value, only the next one. */
	@Test
	void createStartsAtTheNextValue() {
		var sequence = new Sequence("S").setNextValue(BigInteger.valueOf(42));
		assertEquals(List.of("CREATE SEQUENCE S START WITH 42 NOORDER"), create(sequence));
		assertEquals(List.of("CREATE SEQUENCE S START WITH 42 NOORDER"), create(sequence.setStartValue(BigInteger.ONE)));
		assertEquals(BigInteger.ONE, sequence.getStartValue());
	}

	@Test
	void createKeepsTheStartValueWithoutANextValue() {
		assertEquals(List.of("CREATE SEQUENCE S START WITH 2 NOORDER"), create(new Sequence("S").setStartValue(BigInteger.TWO)));
	}
}
