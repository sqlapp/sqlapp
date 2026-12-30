/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mariadb.DialectHolder;
import dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.jdbc.sql.SqlEvaluationOptions;

class MariadbSequenceNextValuesFactoryTest {
	private static Dialect dialect(final int major, final int minor, final int patch) {
		return DialectResolver.getInstance().getDialect("MariaDB", major, minor, patch);
	}

	@Test
	void enablesOnlyTheSequenceCapableBranchIncludingNumericVariants() {
		for (final int[] v : new int[][] { {10,3,0}, {10,5,0}, {11,4,0}, {11,8,0}, {12,1,0} }) {
			final var resolved = dialect(v[0], v[1], v[2]);
			for (final var d : List.of(resolved, DialectHolder.getDialect(resolved, MySqlTinyInt1Mapping.NUMERIC))) {
				assertTrue(d.supportsSequencePreallocation());
				assertFalse(d.supportsIdentitySequencePreallocation());
				assertEquals(1000, d.getSequenceQueryBatchSize());
				assertInstanceOf(MariadbSequenceNextValuesFactory.class,
						d.createSqlFactoryRegistry().getSqlFactory(new Sequence("s"), SqlType.SEQUENCE_NEXT_VALUES));
			}
		}
		for (final var d : List.of(dialect(10,0,0), dialect(10,2,7))) {
			assertFalse(d.supportsSequencePreallocation());
			assertThrows(UnsupportedOperationException.class,
					() -> d.createSqlFactoryRegistry().createSqlRequired(new Sequence("s"), SqlType.SEQUENCE_NEXT_VALUES));
		}
	}

	@Test
	void bindsOneCountAndQuotesSchemaAndSequenceWithoutChangingTheModel() throws Exception {
		final var d = dialect(11,8,0);
		final var sequence = new Sequence("select`sequence").setSchemaName("other`schema");
		final String xml = sequence.asXml();
		final Sequence restored = SchemaUtils.readXml(new StringReader(xml));
		final var node = d.createSqlFactoryRegistry().createSqlNodes(restored, SqlType.SEQUENCE_NEXT_VALUES).getFirst();
		for (final int count : new int[] {0,1,1000,1001,Integer.MAX_VALUE}) {
			final String sql = node.eval(Map.of("context",count), SqlEvaluationOptions.of(d)).getSql();
			assertTrue(sql.contains("NEXT VALUE FOR `other``schema`.`select``sequence`"));
			assertEquals(1, sql.chars().filter(c -> c=='?').count());
			assertFalse(sql.contains("RECURSIVE"));
			assertFalse(sql.contains("seq_1_to_"));
			assertEquals(10, sql.split("STRAIGHT_JOIN", -1).length-1);
			assertTrue(sql.contains("d9.n * 1000000000"));
			assertTrue(sql.contains("ORDER BY"));
			assertTrue(sql.contains("ORDER BY n LIMIT 18446744073709551615) SEQ_N"));
		}
		assertEquals(xml, sequence.asXml());
		assertEquals(xml, restored.asXml());
	}

	@Test
	void requiresAValidIdentifierAndAllowsTheConnectionDefaultSchema() {
		final var registry = dialect(10,3,0).createSqlFactoryRegistry();
		for (final String invalid : new String[] {null,""," ","a\0b"}) {
			assertThrows(IllegalArgumentException.class,
					() -> registry.createSqlRequired(new Sequence(invalid), SqlType.SEQUENCE_NEXT_VALUES));
			if (invalid != null) assertThrows(IllegalArgumentException.class,
					() -> registry.createSqlRequired(new Sequence("s").setSchemaName(invalid), SqlType.SEQUENCE_NEXT_VALUES));
		}
		assertTrue(registry.createSqlRequired(new Sequence("s"), SqlType.SEQUENCE_NEXT_VALUES)
				.getFirst().getSqlText().contains("NEXT VALUE FOR `s`"));
	}

	@Test
	void retainsActualValuesIncludingCyclesAndRejectsIncompleteResults() {
		final var d = dialect(12,1,0);
		final var sequence = new Sequence("s").setIncrementBy(999);
		final List<Object> actual = new ArrayList<>(List.of(10L,7L,4L,10L));
		assertSame(actual, d.expandSequenceValues(sequence,actual,4));
		assertTrue(d.expandSequenceValues(sequence,List.of(),0).isEmpty());
		assertThrows(IllegalStateException.class, () -> d.expandSequenceValues(sequence,actual,5));
		actual.set(1,null);
		assertThrows(IllegalStateException.class, () -> d.expandSequenceValues(sequence,actual,4));
		assertThrows(IllegalArgumentException.class, () -> d.expandSequenceValues(sequence,List.of(),-1));
	}
}
