/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.health;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.health.ColumnRange;
import dev.sqlapp.data.db.health.ConstraintState;
import dev.sqlapp.data.db.health.IndexState;
import dev.sqlapp.data.db.health.SequenceUsage;
import dev.sqlapp.data.diagnostics.DiagnosticTarget;

class OracleHealthCatalogReaderTest {

	private static final DiagnosticTarget TARGET = new DiagnosticTarget(null, "APP", "SEQUENCE", null, "S");

	@Test
	void supportedFrom12c() {
		for (final int major : new int[] { 12, 18, 19, 21, 23 }) {
			assertInstanceOf(OracleHealthCatalogReader.class,
					DialectResolver.getInstance().getDialect("Oracle", major, 0, null).createHealthCatalogReader());
		}
		assertNull(DialectResolver.getInstance().getDialect("Oracle", 11, 2, null).createHealthCatalogReader());
	}

	@Test
	void columnsOf18cAreNotReadOn12c() {
		assertFalse(OracleHealthCatalogReader.sequenceSql("ALL_", 12).contains("SESSION_FLAG"));
		assertTrue(OracleHealthCatalogReader.sequenceSql("DBA_", 18).contains("SESSION_FLAG"));
	}

	@Test
	void sequencesOfADefault() {
		assertEquals(Set.of(List.of("APP", "S")), OracleHealthCatalogReader.sequences("\"APP\".\"S\".\"NEXTVAL\"", "X"));
		assertEquals(Set.of(List.of("APP", "S$1")), OracleHealthCatalogReader.sequences(" app.s$1.nextval ", "X"));
		assertEquals(Set.of(List.of("X", "lower s")), OracleHealthCatalogReader.sequences("\"lower s\".NextVal+1", "X"));
		assertEquals(Set.of(List.of("APP", "ISEQ$$_1")),
				OracleHealthCatalogReader.sequences("\"APP\".\"ISEQ$$_1\".nextval", "X"));
		assertTrue(OracleHealthCatalogReader.sequences("s.currval", "X").isEmpty());
		assertTrue(OracleHealthCatalogReader.sequences("SYSDATE", "X").isEmpty());
		assertTrue(OracleHealthCatalogReader.sequences(null, "X").isEmpty());
	}

	private static ColumnRange number(final Integer precision, final Integer scale) {
		return OracleHealthCatalogReader.column("APP", "T", "C", "NUMBER",
				precision == null ? null : BigDecimal.valueOf(precision),
				scale == null ? null : BigDecimal.valueOf(scale));
	}

	@Test
	void columnRanges() {
		assertEquals(BigDecimal.valueOf(999), number(5, 2).max());
		assertEquals("NUMBER(5,2)", number(5, 2).typeName());
		assertEquals("NUMBER(5)", number(5, 0).typeName());
		assertEquals(new BigDecimal("999999999999"), number(10, -2).max());
		assertNull(number(null, 0).max(), "INTEGER");
		assertNull(OracleHealthCatalogReader.column("APP", "T", "C", "FLOAT", BigDecimal.valueOf(126), null).max());
	}

	private static SequenceUsage usage(final String max, final String next, final boolean scale, final boolean extend,
			final ColumnRange... columns) {
		return SequenceUsage.of(OracleHealthCatalogReader.sequence(TARGET, BigDecimal.ONE, new BigDecimal(max),
				BigDecimal.ONE, false, new BigDecimal(next), scale, extend, List.of(columns)));
	}

	@Test
	void scalableSequences() {
		assertEquals(new BigDecimal("999"), usage("9999999999", "5", false, false, number(3, 0)).limit());
		assertEquals(new BigDecimal("9999"), usage("9999999999", "5", true, false, number(3, 0)).limit());
		assertTrue(usage("9999999999", "10000", true, false).exhausted());
		assertFalse(usage("9999999999", "9999", true, false).exhausted());
		assertEquals(new BigDecimal("9999"), usage("9999", "5", true, true, number(3, 0)).limit());
		assertTrue(usage("99999", "1", true, false).exhausted(), "no digit is left for the value");
	}

	@Test
	void descendingSequence() {
		final SequenceUsage usage = SequenceUsage.of(OracleHealthCatalogReader.sequence(TARGET, BigDecimal.valueOf(-100),
				BigDecimal.valueOf(-1), BigDecimal.valueOf(-1), false, BigDecimal.valueOf(-91), false, false, List.of()));
		assertEquals("90.00", usage.percent().toPlainString());
	}

	@Test
	void indexStates() {
		assertEquals(IndexState.Status.USABLE,
				OracleHealthCatalogReader.index(TARGET, false, false, List.of()).status());
		assertTrue(OracleHealthCatalogReader.index(TARGET, true, false, List.of()).action().contains("REBUILD"));
		assertTrue(OracleHealthCatalogReader.index(TARGET, false, true, List.of()).action().contains("ENABLE"));
		assertTrue(OracleHealthCatalogReader.index(TARGET, false, false, List.of("A", "B", "C")).detail()
				.startsWith("Unusable partitions: A, B, C."));
		assertTrue(OracleHealthCatalogReader.index(TARGET, false, false, List.of("A", "B", "C", "D")).detail()
				.startsWith("Unusable partitions: A, B, C and 1 more."));
	}

	@Test
	void constraintStates() {
		assertEquals(ConstraintState.Status.VALID, OracleHealthCatalogReader.status(true, true));
		assertEquals(ConstraintState.Status.NOT_VALIDATED, OracleHealthCatalogReader.status(true, false));
		assertEquals(ConstraintState.Status.NOT_ENFORCED, OracleHealthCatalogReader.status(false, false));
		assertEquals(ConstraintState.Status.VALID, OracleHealthCatalogReader.status(false, true));
		assertEquals("not-null", OracleHealthCatalogReader.kind("C", "\"N\" IS NOT NULL"));
		assertEquals("check", OracleHealthCatalogReader.kind("C", "\"N\" IS NOT NULL OR \"M\" > 1"));
		assertEquals("foreign key", OracleHealthCatalogReader.kind("R", null));
	}
}
