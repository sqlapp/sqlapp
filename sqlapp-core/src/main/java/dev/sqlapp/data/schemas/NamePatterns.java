/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import java.util.regex.Pattern;

/**
 * Name patterns of the name filters: {@code *} matches any characters and every
 * other character matches itself, including the regular expression
 * metacharacters {@code $ . ( ) + ?} that database object names may contain.
 */
final class NamePatterns {

	private NamePatterns() {
	}

	/**
	 * @param name a name, possibly with {@code *} wildcards
	 * @return the pattern of a name with a wildcard, or null for a name without
	 *         one, which is compared as it is
	 */
	static Pattern compile(final String name) {
		if (name == null || name.indexOf('*') < 0) {
			return null;
		}
		final StringBuilder builder = new StringBuilder(name.length() + 8);
		int start = 0;
		int index;
		while ((index = name.indexOf('*', start)) >= 0) {
			if (index > start) {
				builder.append(Pattern.quote(name.substring(start, index)));
			}
			builder.append(".*");
			start = index + 1;
		}
		if (start < name.length()) {
			builder.append(Pattern.quote(name.substring(start)));
		}
		return Pattern.compile(builder.toString(), Pattern.DOTALL);
	}
}
