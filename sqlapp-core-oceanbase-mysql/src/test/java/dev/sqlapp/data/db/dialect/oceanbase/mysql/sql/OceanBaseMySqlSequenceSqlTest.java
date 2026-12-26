/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigInteger;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql42;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import dev.sqlapp.data.schemas.Sequence;

class OceanBaseMySqlSequenceSqlTest {
	private final Dialect dialect = new OceanBaseMySql42();

	private String create(final Sequence sequence) {
		var sql = dialect.createSqlFactoryRegistry().createSql(sequence, SqlType.CREATE);
		assertEquals(1, sql.size(), sql.toString());
		return sql.getFirst().getSqlText();
	}

	@Test
	void dialectSupportsSequencesWithOracleNextValue() {
		assertTrue(dialect.supportsSequence());
		assertEquals("`s`.NEXTVAL", dialect.getSequenceNextValString("`s`"));
	}

	@Test
	void createUsesOracleStyleClausesAndStartsAtTheNextValue() {
		var sequence = new Sequence("Seq").setStartValue(BigInteger.ONE).setNextValue(BigInteger.valueOf(42))
				.setIncrementBy(BigInteger.valueOf(5)).setMinValue(BigInteger.ONE)
				.setMaxValue(BigInteger.valueOf(1000)).setCycle(true).setOrder(true);
		sequence.setCacheSize(20);
		assertEquals("CREATE SEQUENCE IF NOT EXISTS `Seq` START WITH 42 INCREMENT BY 5 MAXVALUE 1000 MINVALUE 1 CYCLE CACHE 20 ORDER",
				create(sequence));
		var plain = new Sequence("plain").setStartValue(BigInteger.valueOf(7));
		assertEquals("CREATE SEQUENCE IF NOT EXISTS plain START WITH 7 NOCYCLE", create(plain));
	}

	@Test
	void cacheOfZeroOrOneIsNocacheBecauseOceanBaseRejectsCacheOne() {
		for (int size : new int[] { 0, 1 }) {
			var sequence = new Sequence("s");
			sequence.setCacheSize(size);
			assertTrue(create(sequence).endsWith(" NOCACHE"), create(sequence));
		}
		var negative = new Sequence("s");
		negative.setCacheSize(-1);
		assertThrows(IllegalArgumentException.class, () -> create(negative));
	}

	@Test
	void valuesOutsideBigintFailInsteadOfBeingClamped() {
		var big = BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE);
		assertThrows(IllegalArgumentException.class, () -> create(new Sequence("s").setMaxValue(big)));
		assertThrows(IllegalArgumentException.class, () -> create(new Sequence("s").setNextValue(big)));
		assertThrows(IllegalArgumentException.class,
				() -> create(new Sequence("s").setMinValue(BigInteger.valueOf(Long.MIN_VALUE).subtract(BigInteger.ONE))));
		assertTrue(create(new Sequence("s").setMaxValue(BigInteger.valueOf(Long.MAX_VALUE)))
				.contains("MAXVALUE 9223372036854775807"));
	}

	@Test
	void alterUsesOracleSpellingAndRestartStartWith() {
		var original = new Sequence("s").setMaxValue(BigInteger.TEN).setCycle(true);
		original.setCacheSize(20);
		var target = original.clone().setMaxValue((BigInteger) null).setCycle(false);
		target.setCacheSize(0);
		var difference = original.diff(target, new DefaultSchemaEqualsHandler());
		var sql = dialect.createSqlFactoryRegistry().getSqlFactory(difference).createDiffSql(difference);
		assertEquals("ALTER SEQUENCE s NOMAXVALUE NOCYCLE NOCACHE", sql.getFirst().getSqlText());
		var restart = original.diff(original.clone().setNextValue(BigInteger.valueOf(42)),
				new DefaultSchemaEqualsHandler().setCompareSequenceValues(true));
		assertEquals("ALTER SEQUENCE s RESTART START WITH 42",
				dialect.createSqlFactoryRegistry().getSqlFactory(restart).createDiffSql(restart).getFirst().getSqlText());
		var tooBig = original.diff(original.clone().setMaxValue(BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE)),
				new DefaultSchemaEqualsHandler());
		assertThrows(IllegalArgumentException.class,
				() -> dialect.createSqlFactoryRegistry().getSqlFactory(tooBig).createDiffSql(tooBig));

		var ordered = original.diff(original.clone().setOrder(true), new DefaultSchemaEqualsHandler());
		assertEquals("ALTER SEQUENCE s ORDER",
				dialect.createSqlFactoryRegistry().getSqlFactory(ordered).createDiffSql(ordered).getFirst().getSqlText());
		var unordered = original.clone().setOrder(true).diff(original, new DefaultSchemaEqualsHandler());
		assertEquals("ALTER SEQUENCE s NOORDER",
				dialect.createSqlFactoryRegistry().getSqlFactory(unordered).createDiffSql(unordered).getFirst().getSqlText());
	}

	@Test
	void dropUsesTheGenericStatement() {
		var sql = dialect.createSqlFactoryRegistry().createSql(new Sequence("Order Seq"), SqlType.DROP);
		assertEquals("DROP SEQUENCE `Order Seq`", sql.getFirst().getSqlText());
	}

	@Test
	void nextValuesUsesRecursiveCteAndOracleNextval() {
		var seq = new Sequence("ob_seq");
		var sql = dialect.createSqlFactoryRegistry().createSql(seq, SqlType.SEQUENCE_NEXT_VALUES).getFirst().getSqlText();
		assertTrue(sql.contains("WITH RECURSIVE SEQ_N(n, max_n)") && sql.contains("ob_seq.NEXTVAL"), sql);
	}
}
