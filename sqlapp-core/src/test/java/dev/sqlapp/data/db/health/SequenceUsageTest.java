/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.health;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.diagnostics.DiagnosticTarget;

class SequenceUsageTest {

	private static final String LONG_MAX = "9223372036854775807";
	private static final String LONG_MIN = "-9223372036854775808";

	private static SequenceUsage usage(final String start, final String min, final String max, final String increment,
			final boolean cycle, final String next, final ColumnRange... columns) {
		return SequenceUsage.of(new SequenceState(new DiagnosticTarget(null, "s", "SEQUENCE", null, "q"),
				new BigDecimal(start), new BigDecimal(min), new BigDecimal(max), new BigDecimal(increment), cycle,
				new BigDecimal(next), null, List.of(columns), false));
	}

	private static ColumnRange integer(final String name) {
		return ColumnRange.signed("s", "t", name, "integer", 32);
	}

	@Test
	void countsValuesUpToTheLimit() {
		assertEquals(BigInteger.ZERO, usage("1", "1", "100", "1", false, "1").used());
		final SequenceUsage last = usage("1", "1", "100", "1", false, "100");
		assertEquals(BigInteger.ONE, last.remaining());
		assertFalse(last.exhausted());
		final SequenceUsage none = usage("1", "1", "100", "1", false, "101");
		assertTrue(none.exhausted());
		assertEquals("100.00", none.percent().toPlainString());
	}

	@Test
	void thresholdIsHitExactly() {
		final BigDecimal seventy = BigDecimal.valueOf(70);
		assertFalse(usage("1", "1", "100", "1", false, "70").isAtLeast(seventy));
		assertTrue(usage("1", "1", "100", "1", false, "71").isAtLeast(seventy));
	}

	@Test
	void bigintLimitDoesNotOverflowOrRoundToHundred() {
		final SequenceUsage last = usage("1", "1", LONG_MAX, "1", false, LONG_MAX);
		assertFalse(last.exhausted());
		assertEquals("99.99", last.percent().toPlainString());
		assertTrue(usage("1", "1", LONG_MAX, "1", false, "9223372036854775808").exhausted());
	}

	@Test
	void narrowestColumnLimitsTheSequence() {
		final ColumnRange small = ColumnRange.signed("s", "t2", "ref", "smallint", 16);
		final SequenceUsage usage = usage("1", "1", LONG_MAX, "1", false, "32767", integer("id"), small,
				ColumnRange.unlimited("s", "t3", "code", "text"));
		assertEquals(small, usage.limitedBy());
		assertEquals(BigInteger.ONE, usage.remaining());
		assertEquals(new BigDecimal("32767"), usage.limit());
	}

	@Test
	void originIsNotTheLowerBoundOfASqlServerSequence() {
		assertEquals("0.00", usage("1", LONG_MIN, LONG_MAX, "1", false, "1").percent().toPlainString());
	}

	@Test
	void highStartValueDoesNotHideTheUsage() {
		assertTrue(usage("2000000000", "1", "2147483647", "1", false, "2000000000").isAtLeast(BigDecimal.valueOf(90)));
	}

	@Test
	void negativeStartCountsFromTheStart() {
		final SequenceUsage usage = usage("-2147483648", "-2147483648", "2147483647", "1", false, "0");
		assertEquals("50.00", usage.percent().toPlainString());
	}

	@Test
	void descendingAndSteppedSequences() {
		final SequenceUsage descending = usage("-1", "-100", "-1", "-1", false, "-100");
		assertEquals(BigInteger.ONE, descending.remaining());
		assertTrue(usage("-1", "-100", "-1", "-1", false, "-101").exhausted());
		// 1, 11, ..., 91
		final SequenceUsage stepped = usage("1", "1", "100", "10", false, "91");
		assertEquals(BigInteger.TEN, stepped.total());
		assertEquals(BigInteger.ONE, stepped.remaining());
		assertTrue(usage("1", "1", "100", "10", false, "101").exhausted());
	}

	@Test
	void cycleMattersOnlyWhenAColumnIsNarrower() {
		assertNull(usage("1", "1", "100", "1", true, "100"));
		assertNull(usage("1", "1", "2147483647", "1", true, "2147483647", integer("id")));
		final SequenceUsage usage = usage("1", "1", LONG_MAX, "1", true, "2147483647", integer("id"));
		assertNotNull(usage);
		assertEquals(BigInteger.ONE, usage.remaining());
	}
}
