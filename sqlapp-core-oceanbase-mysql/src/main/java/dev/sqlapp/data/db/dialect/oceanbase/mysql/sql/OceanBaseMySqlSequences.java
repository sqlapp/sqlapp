/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.sql;

import java.math.BigInteger;

import dev.sqlapp.data.schemas.Sequence;

/** Value checks shared by OceanBase CREATE and ALTER SEQUENCE. */
final class OceanBaseMySqlSequences {
	private static final BigInteger MIN = BigInteger.valueOf(Long.MIN_VALUE);
	private static final BigInteger MAX = BigInteger.valueOf(Long.MAX_VALUE);

	private OceanBaseMySqlSequences() {
	}

	/**
	 * OceanBase MySQL mode silently clamps sequence values outside BIGINT, so they
	 * fail here instead of being changed.
	 */
	static BigInteger requireBigint(final Sequence sequence, final String property, final BigInteger value) {
		if (value != null && (value.compareTo(MIN) < 0 || value.compareTo(MAX) > 0))
			throw new IllegalArgumentException("OceanBase sequence " + sequence.getName() + " " + property
					+ " must fit BIGINT; OceanBase would silently clamp it: " + value);
		return value;
	}

	static void requireBigint(final Sequence sequence) {
		requireBigint(sequence, "startValue", sequence.getStartValue());
		requireBigint(sequence, "nextValue", sequence.getNextValue());
		requireBigint(sequence, "incrementBy", sequence.getIncrementBy());
		requireBigint(sequence, "minValue", sequence.getMinValue());
		requireBigint(sequence, "maxValue", sequence.getMaxValue());
	}

	/** @return {@code null} for the default, 0 for NOCACHE, otherwise the size */
	static Integer cache(final Sequence sequence) {
		final Integer size = sequence.getCacheSize();
		if (size != null && size < 0)
			throw new IllegalArgumentException("OceanBase sequence cache size must be nonnegative: " + sequence.getName());
		return size == null ? null : size <= 1 ? 0 : size;
	}
}
