/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.converter;

import java.util.Objects;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.datatype.StandardIntervalCodec;
import dev.sqlapp.data.interval.IntervalValue;

/**
 * Converter for interval columns. Values are {@link IntervalValue}. Text may be
 * canonical ({@code P14M}), a qualified SQL literal, or, for a standard column
 * qualifier such as YEAR TO MONTH, the bare SQL payload ({@code 1-2}). Output
 * is always the canonical format. Database ranges and precisions are enforced
 * by the dialect JDBC handlers, not here.
 */
public final class IntervalColumnConverter extends AbstractConverter<IntervalValue> {
	private static final IntervalValueConverter INTERVAL_CONVERTER = new IntervalValueConverter();
	private final DataType type;
	private final StandardIntervalCodec codec;

	public IntervalColumnConverter(final DataType type) {
		this.type = Objects.requireNonNull(type, "type");
		this.codec = standardCodec(type);
	}

	private static StandardIntervalCodec standardCodec(final DataType type) {
		if (!type.name().startsWith("INTERVAL_")) {
			return null;
		}
		try {
			return new StandardIntervalCodec(type, 18, 9);
		} catch (final IllegalArgumentException e) {
			// Non-standard qualifiers such as YEAR TO DAY accept canonical text only.
			return null;
		}
	}

	public DataType getDataType() {
		return type;
	}

	@Override
	public IntervalValue convertObject(final Object value) {
		if (value == null || "".equals(value))
			return getDefaultValue();
		if (isSupplier(value))
			return convertObject(getSupplierValue(value));
		if (value instanceof String text) {
			final String trimmed = text.trim();
			if (codec != null && !trimmed.isEmpty() && trimmed.charAt(0) != 'P' && trimmed.charAt(0) != 'p') {
				return codec.parse(trimmed);
			}
			return IntervalValueConverter.parse(trimmed);
		}
		return INTERVAL_CONVERTER.convertObject(value);
	}

	@Override
	public String format(final IntervalValue value) {
		return value == null ? null : value.toString();
	}

	@Override
	public IntervalValue copy(final Object value) {
		return convertObject(value);
	}

	@Override
	public boolean equals(final Object obj) {
		return obj instanceof IntervalColumnConverter other && type == other.type && super.equals(obj);
	}

	@Override
	public int hashCode() {
		return type.hashCode();
	}
}
