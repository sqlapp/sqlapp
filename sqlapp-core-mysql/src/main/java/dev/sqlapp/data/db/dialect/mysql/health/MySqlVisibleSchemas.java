/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.health;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * On which databases the user has {@code SELECT}, taken from {@code SHOW GRANTS}.
 * Unlike the views of the information schema it includes the active roles.
 */
final class MySqlVisibleSchemas {

	/** Privileges on every table of a database; the name is quoted. */
	private static final Pattern GRANT = Pattern
			.compile("(GRANT|REVOKE) (.+?) ON (\\*|([`\"])((?:(?!\\4).|\\4\\4)+)\\4)\\.\\* (?:TO|FROM) .*", Pattern.DOTALL);

	private final boolean wildcards;
	private boolean global;
	private final List<String> granted = new ArrayList<>();
	private final Set<String> revoked = new TreeSet<>();

	/**
	 * @param grants         rows of {@code SHOW GRANTS}
	 * @param partialRevokes whether {@code partial_revokes} is on; {@code _} and
	 *                       {@code %} are then no wildcards
	 */
	MySqlVisibleSchemas(final Collection<String> grants, final boolean partialRevokes) {
		wildcards = !partialRevokes;
		for (final String grant : grants) {
			final Matcher matcher = GRANT.matcher(grant);
			if (!matcher.matches() || !includesSelect(matcher.group(2))) {
				continue;
			}
			final String quote = matcher.group(4);
			final String schema = quote == null ? null : matcher.group(5).replace(quote + quote, quote);
			if ("REVOKE".equals(matcher.group(1))) {
				revoked.add(schema);
			} else if (schema == null) {
				global = true;
			} else {
				granted.add(schema);
			}
		}
	}

	private static boolean includesSelect(final String privileges) {
		final List<String> names = List.of(privileges.split(", "));
		return names.contains("SELECT") || names.contains("ALL PRIVILEGES");
	}

	/** Whether no user database can be hidden. */
	boolean isEverySchema(final Set<String> systemSchemas) {
		return global && systemSchemas.containsAll(revoked);
	}

	/** Whether every table of the database is visible. */
	boolean includes(final String schema) {
		return global && !revoked.contains(schema) || granted.stream().anyMatch(pattern -> matches(pattern, schema));
	}

	private boolean matches(final String pattern, final String schema) {
		if (!wildcards) {
			return pattern.equals(schema);
		}
		final StringBuilder regex = new StringBuilder();
		for (int i = 0; i < pattern.length(); i++) {
			final char c = pattern.charAt(i);
			if (c == '\\' && i + 1 < pattern.length()) {
				regex.append(Pattern.quote(String.valueOf(pattern.charAt(++i))));
			} else {
				regex.append(c == '%' ? ".*" : c == '_' ? "." : Pattern.quote(String.valueOf(c)));
			}
		}
		return Pattern.compile(regex.toString(), Pattern.DOTALL).matcher(schema).matches();
	}
}
