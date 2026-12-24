/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.converter;

import dev.sqlapp.data.interval.IntervalValue;

/** Converts arrays of {@link IntervalValue}. */
public class IntervalValueArrayConverter extends AbstractArrayConverter<IntervalValue[], IntervalValue> {

	private static final long serialVersionUID = 1L;

	protected IntervalValueArrayConverter(final Converter<IntervalValue> unitConverter) {
		super(unitConverter);
	}

	@Override
	protected IntervalValue[] newArrayInstance(final int size) {
		return new IntervalValue[size];
	}

	@Override
	protected void setArray(final IntervalValue[] array, final int i, final IntervalValue value) {
		array[i] = value;
	}
}
