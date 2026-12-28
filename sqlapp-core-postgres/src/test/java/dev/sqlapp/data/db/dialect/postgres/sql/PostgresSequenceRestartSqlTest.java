/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigInteger;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.postgres.DialectHolder;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import dev.sqlapp.data.schemas.Sequence;

class PostgresSequenceRestartSqlTest {
	@Test
	void createKeepsStartAndRestartsAtTheNextValue() {
		var registry = DialectHolder.postgreSQL180.createSqlFactoryRegistry();
		var sequence = new Sequence("s").setStartValue(BigInteger.ONE).setNextValue(BigInteger.valueOf(42));
		var sql = registry.createSql(sequence, SqlType.CREATE);
		assertTrue(sql.get(0).getSqlText().contains("START WITH 1"), sql.toString());
		assertEquals("ALTER SEQUENCE s RESTART WITH 42", sql.get(sql.size() - 1).getSqlText());
	}

	@Test
	void differenceUsesPostgresSpelling() {
		var registry = DialectHolder.postgreSQL180.createSqlFactoryRegistry();
		var original = new Sequence("s").setMaxValue(BigInteger.TEN);
		original.setCacheSize(20);
		var target = original.clone().setMaxValue((java.math.BigInteger) null).setNextValue(BigInteger.valueOf(9));
		target.setCacheSize((Integer) null);
		target.setRemarks(null);
		original.setRemarks("old");
		var difference = original.diff(target, new DefaultSchemaEqualsHandler().setCompareSequenceValues(true));
		var sql = registry.getSqlFactory(difference).createDiffSql(difference);
		assertEquals("ALTER SEQUENCE s NO MAXVALUE CACHE 1 RESTART WITH 9", sql.get(0).getSqlText());
		assertEquals("COMMENT ON SEQUENCE s IS NULL", sql.get(1).getSqlText());
	}

	@Test
	void noCacheIsCacheOneAndNegativeSizesFail() {
		var registry = DialectHolder.postgreSQL180.createSqlFactoryRegistry();
		var sequence = new Sequence("s");
		assertFalse(registry.createSql(sequence, SqlType.CREATE).get(0).getSqlText().contains("CACHE"));
		sequence.setCacheSize(0);
		assertTrue(registry.createSql(sequence, SqlType.CREATE).get(0).getSqlText().endsWith(" CACHE 1"));
		sequence.setCacheSize(20);
		assertTrue(registry.createSql(sequence, SqlType.CREATE).get(0).getSqlText().endsWith(" CACHE 20"));
		var difference = sequence.diff(sequence.clone().setCacheSize(0), new DefaultSchemaEqualsHandler());
		assertEquals("ALTER SEQUENCE s CACHE 1",
				registry.getSqlFactory(difference).createDiffSql(difference).get(0).getSqlText());
		sequence.setCacheSize(-1);
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(sequence, SqlType.CREATE));
	}
}
