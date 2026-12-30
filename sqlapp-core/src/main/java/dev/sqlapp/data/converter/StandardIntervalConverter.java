/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.converter;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.datatype.StandardIntervalCodec;
import dev.sqlapp.data.interval.IntervalValue;

/**
 * Destination text converter; column limits are enforced by JDBC/literal
 * preparation.
 */
public final class StandardIntervalConverter extends AbstractConverter<IntervalValue> {
	private static final IntervalValueConverter INTERVAL_CONVERTER = new IntervalValueConverter();
	private final DataType type;
	private final StandardIntervalCodec codec;

	public StandardIntervalConverter(DataType type) {
		this.type = java.util.Objects.requireNonNull(type, "type");
		this.codec = new StandardIntervalCodec(type, 18, 9);
	}

	@Override
	public IntervalValue convertObject(Object value) {
		if (value == null || "".equals(value))
			return getDefaultValue();
		if (isSupplier(value))
			return convertObject(getSupplierValue(value));
		if (value instanceof String text) {
			final String trimmed = text.trim();
			if (trimmed.isEmpty()) {
				return getDefaultValue();
			}
			if (trimmed.charAt(0) != 'P' && trimmed.charAt(0) != 'p') {
				return codec.parse(trimmed);
			}
			return IntervalValueConverter.parse(trimmed);
		}
		return INTERVAL_CONVERTER.convertObject(value);
	}

	@Override
	public String format(IntervalValue value) {
		return value == null ? null : codec.convert(value).text();
	}

	@Override
	public IntervalValue copy(Object value) {
		return convertObject(value);
	}

	@Override
	public boolean equals(final Object obj) {
		return obj instanceof StandardIntervalConverter other && type == other.type && super.equals(obj);
	}

	@Override
	public int hashCode() {
		return type.hashCode();
	}
}
