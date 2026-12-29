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

import static dev.sqlapp.util.CommonUtils.cast;
import static dev.sqlapp.util.CommonUtils.eq;
import static dev.sqlapp.util.CommonUtils.isEmpty;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.function.Supplier;

import dev.sqlapp.util.BinaryUtils;

/**
 * UUIDType Converter
 * 
 * @author SATOH
 *
 */
public class UUIDConverter extends AbstractConverter<UUID> implements Supplier<UUID> {


	@Override
	public UUID convertObject(Object value) {
		if (isSupplier(value)) {
			return convertObject(getSupplierValue(value));
		} else if (isEmpty(value)) {
			return getDefaultValue();
		} else if (value instanceof UUID) {
			return (UUID) value;
		} else if (value instanceof String) {
			if ("random".equalsIgnoreCase((String) value)) {
				return UUID.randomUUID();
			}
			return parse((String) value);
		} else if (value instanceof byte[]) {
			final byte[] bytes = (byte[]) value;
			if (bytes.length == 16) {
				return BinaryUtils.toUUID(bytes);
			}
			final UUID parsed = tryParseAsciiBytes(bytes);
			if (parsed != null) {
				return parsed;
			}
			throw new ConverterException("Cannot convert " + bytes.length + " bytes to UUID (16 bytes expected)");
		} else if (value instanceof long[]) {
			long[] vals = cast(value);
			if (vals.length > 1) {
				UUID uuid = new UUID(vals[0], vals[1]);
				return uuid;
			}
		}
		throw new ConverterException(value.getClass().getCanonicalName() + " can't convert UUID.");
	}

	private static UUID tryParseAsciiBytes(final byte[] bytes) {
		if (bytes.length < 32 || bytes.length > 64) {
			return null;
		}
		for (final byte b : bytes) {
			if (b < 0x20 || b > 0x7E) {
				return null;
			}
		}
		try {
			return parse(new String(bytes, StandardCharsets.US_ASCII));
		} catch (final ConverterException e) {
			return null;
		}
	}

	/**
	 * Reads the canonical form, Microsoft GUID text in braces ({@code {...}}),
	 * {@code urn:uuid:...} and 32 hexadecimal digits without hyphens (Oracle
	 * RAW(16), MySQL HEX()).
	 */
	private static UUID parse(final String value) {
		String text = value.trim();
		if (text.length() > 2 && text.charAt(0) == '{' && text.charAt(text.length() - 1) == '}') {
			text = text.substring(1, text.length() - 1);
		} else if (text.regionMatches(true, 0, "urn:uuid:", 0, 9)) {
			text = text.substring(9);
		}
		if (text.length() == 32 && text.chars().allMatch(c -> Character.digit(c, 16) >= 0)) {
			return new UUID(Long.parseUnsignedLong(text.substring(0, 16), 16),
					Long.parseUnsignedLong(text.substring(16), 16));
		}
		try {
			return UUID.fromString(text);
		} catch (final IllegalArgumentException e) {
			throw new ConverterException("Invalid UUID text: " + value, e);
		}
	}

	@Override
	public String format(UUID value) {
		if (value == null) {
			return null;
		}
		return value.toString();
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see java.lang.Object#equals(java.lang.Object)
	 */
	@Override
	public boolean equals(Object obj) {
		if (obj == this) {
			return true;
		}
		if (!(obj instanceof UUIDConverter)) {
			return false;
		}
		UUIDConverter con = cast(obj);
		if (!eq(this.getDefaultValue(), con.getDefaultValue())) {
			return false;
		}
		return true;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.converter.Converter#copy(java.lang.Object)
	 */
	public UUID copy(Object obj) {
		if (obj == null) {
			return null;
		}
		return (UUID) convertObject(obj);
	}

	@Override
	public UUID get() {
		return UUID.randomUUID();
	}
}
