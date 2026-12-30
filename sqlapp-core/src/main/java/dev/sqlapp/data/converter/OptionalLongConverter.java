/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.converter;

import static dev.sqlapp.util.CommonUtils.isEmpty;

import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;

/**
 * OptionalInt Converter
 * 
 * @author SATOH
 *
 */
public class OptionalLongConverter extends AbstractNumberConverter<OptionalLong> {

	private static LongConverter INTERNAL_CONVERTER = new LongConverter();

	@Override
	public OptionalLong convertObject(final Object value) {
		if (isSupplier(value)) {
			return convertObject(getSupplierValue(value));
		} else if (isEmpty(value)) {
			return getDefaultValue();
		} else if (value instanceof OptionalLong) {
			return (OptionalLong) value;
		} else if (value instanceof OptionalDouble) {
			final OptionalDouble op = ((OptionalDouble) value);
			if (!op.isPresent()) {
				return getDefaultValue();
			}
			return OptionalLong.of(IntegralNumbers.toLong(op.getAsDouble(), value, "Long", Long.MIN_VALUE, Long.MAX_VALUE));
		} else if (value instanceof OptionalInt) {
			final OptionalInt op = (OptionalInt) value;
			if (!op.isPresent()) {
				return getDefaultValue();
			}
			return OptionalLong.of(op.getAsInt());
		} else if (value instanceof Optional<?>) {
			final Optional<?> op = (Optional<?>) value;
			if (!op.isPresent()) {
				return getDefaultValue();
			}
			return convertObject(op.get());
		}
		final Long val;
		if (value instanceof String str && getNumberFormatInternal() != null) {
			final String trimmed = trim(str);
			if (isEmpty(trimmed)) {
				return getDefaultValue();
			}
			val = IntegralNumbers.toLong(parse(trimmed), value, "Long", Long.MIN_VALUE, Long.MAX_VALUE);
		} else {
			val = INTERNAL_CONVERTER.convertObject(value);
		}
		return val == null ? getDefaultValue() : OptionalLong.of(val);
	}

	@Override
	public OptionalLong getDefaultValue() {
		return OptionalLong.empty();
	}

	@Override
	public String format(final OptionalLong value) {
		if (value == null) {
			return null;
		}
		if (value.isEmpty()) {
			return null;
		}
		if (getNumberFormatInternal() == null) {
			return value.toString();
		}
		return format(value.getAsLong());
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see java.lang.Object#equals(java.lang.Object)
	 */
	@Override
	public boolean equals(final Object obj) {
		if (obj == this) {
			return true;
		}
		if (!super.equals(obj)) {
			return false;
		}
		if (!(obj instanceof OptionalLongConverter)) {
			return false;
		}
		return true;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.converter.Converter#copy(java.lang.Object)
	 */
	@Override
	public OptionalLong copy(final Object obj) {
		if (obj == null) {
			return null;
		}
		return convertObject(obj);
	}

	@Override
	protected boolean getParseIntegerOnly() {
		return true;
	}
}