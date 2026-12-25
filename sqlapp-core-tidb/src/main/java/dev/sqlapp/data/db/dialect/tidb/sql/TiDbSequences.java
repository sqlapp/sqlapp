/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.sql;

import java.math.BigInteger;

import dev.sqlapp.data.schemas.Sequence;

/** Checks shared by TiDB CREATE and ALTER SEQUENCE. */
final class TiDbSequences {
	private static final BigInteger MIN = BigInteger.valueOf(Long.MIN_VALUE);
	private static final BigInteger MAX = BigInteger.valueOf(Long.MAX_VALUE);

	private TiDbSequences() {
	}

	static void require(final Sequence sequence) {
		if (!TiDbCreateSequenceFactory.isBigint(sequence)) {
			throw new IllegalArgumentException("TiDB sequences are BIGINT; sequence " + sequence.getName()
					+ " has data type " + sequence.getDataType()
					+ ". Remove the data type and state minValue and maxValue instead.");
		}
		requireBigint(sequence, "startValue", sequence.getStartValue());
		requireBigint(sequence, "lastValue", sequence.getLastValue());
		requireBigint(sequence, "incrementBy", sequence.getIncrementBy());
		requireBigint(sequence, "minValue", sequence.getMinValue());
		requireBigint(sequence, "maxValue", sequence.getMaxValue());
		cache(sequence);
	}

	static void requireBigint(final Sequence sequence, final String property, final BigInteger value) {
		if (value != null && (value.compareTo(MIN) < 0 || value.compareTo(MAX) > 0)) {
			throw new IllegalArgumentException(
					"TiDB sequence " + sequence.getName() + " " + property + " must fit BIGINT: " + value);
		}
	}

	/**
	 * @return 0 for NOCACHE (a size of 0 or 1), otherwise the size; 0 when unset
	 */
	static int cache(final Sequence sequence) {
		final Integer size = sequence.getCacheSize();
		if (size == null) {
			return 0;
		}
		if (size < 0) {
			throw new IllegalArgumentException("TiDB sequence cache size must be nonnegative: " + sequence.getName());
		}
		return size <= 1 ? 0 : size;
	}
}
