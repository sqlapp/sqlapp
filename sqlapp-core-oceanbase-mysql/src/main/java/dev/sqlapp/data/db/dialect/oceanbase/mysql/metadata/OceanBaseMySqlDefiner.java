/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.metadata;

import java.util.Map;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.dialect.mysql.util.MySqlDefiner;

/**
 * Normalizes OceanBase routine definers to the MySQL catalog form.
 * <p>
 * OceanBase 4.x reports {@code INFORMATION_SCHEMA.ROUTINES.DEFINER} as a quoted
 * account ({@code 'root'@'%'}), whereas MySQL, and OceanBase for views,
 * triggers and events, report {@code root@%}. The quoted form is converted so
 * that the MySQL factories do not quote it a second time.
 */
final class OceanBaseMySqlDefiner {
	private static final Pattern QUOTED = Pattern.compile("'((?:[^']|'')*)'@'((?:[^']|'')*)'");

	private OceanBaseMySqlDefiner() {
	}

	static void normalize(final Map<String, String> specifics) {
		final String raw = specifics.get(MySqlDefiner.RAW_DEFINER);
		if (raw == null) {
			return;
		}
		final var matcher = QUOTED.matcher(raw);
		if (matcher.matches()) {
			specifics.put(MySqlDefiner.RAW_DEFINER,
					matcher.group(1).replace("''", "'") + "@" + matcher.group(2).replace("''", "'"));
		}
	}
}
