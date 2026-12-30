/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.converter;

import java.util.Set;

/** String conversion with consistent trim characters (U+0000 through U+0020). */
public class TrimModeStringConverter extends StringConverter {
	private final String mode;
	public TrimModeStringConverter(String mode) {
		if (mode == null || !Set.of("NONE", "START", "END", "BOTH").contains(mode)) {
			throw new IllegalArgumentException("trim must be NONE, START, END or BOTH");
		}
		this.mode = mode;
	}
	/** Returns NONE, START, END or BOTH. */
	public String getTrimMode() {
		return mode;
	}

	private String trimValue(String value) {
		if (value == null) return null;
		int start = 0, end = value.length();
		if (mode.equals("START") || mode.equals("BOTH")) while (start < end && value.charAt(start) <= ' ') start++;
		if (mode.equals("END") || mode.equals("BOTH")) while (end > start && value.charAt(end - 1) <= ' ') end--;
		return value.substring(start, end);
	}
	@Override public String convertObject(Object value) { return super.format(trimValue(super.convertObject(value))); }
	@Override public String format(String value) { return super.format(trimValue(value)); }
	@Override
	public boolean equals(Object other) {
		return other instanceof TrimModeStringConverter converter && super.equals(other)
				&& mode.equals(converter.mode);
	}

}
