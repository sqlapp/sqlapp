/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.metadata;

import java.util.regex.Pattern;

import dev.sqlapp.data.db.dialect.Dialect;

/**
 * Rebuilds the {@code CREATE OR REPLACE PACKAGE [BODY]} statements of an
 * openGauss package from {@code gs_package}, which has no function that returns
 * them.
 * <p>
 * The catalog stores each part in a rewritten form: the specification and the
 * body declarations as {@code PACKAGE DECLARE ... END}, and the initialization
 * block as {@code INSTANTIATION BEGIN ... END}. A part in any other form is
 * refused rather than guessed.
 * </p>
 */
final class OpenGaussPackageSources {
	private static final Pattern DECLARATIONS = Pattern.compile("(?s)\\A\\s*PACKAGE\\s+DECLARE\\s(.*?)\\s*END\\s*\\z");
	private static final Pattern INITIALIZATION = Pattern
			.compile("(?s)\\A\\s*INSTANTIATION\\s+(BEGIN\\s.*?)\\s*END\\s*\\z");

	private OpenGaussPackageSources() {
	}

	/**
	 * @param definer whether the package runs with its owner's rights
	 *                ({@code pkgsecdef})
	 */
	static String specification(final Dialect dialect, final String schema, final String name, final boolean definer,
			final String source) {
		return "CREATE OR REPLACE PACKAGE " + dialect.getObjectFullName(schema, name) + " AUTHID "
				+ (definer ? "DEFINER" : "CURRENT_USER") + " IS\n  " + part(DECLARATIONS, source, name) + "\nEND "
				+ dialect.quote(name) + ";";
	}

	/**
	 * @param initialization the initialization block, or null when the body has
	 *                       none
	 */
	static String body(final Dialect dialect, final String schema, final String name, final String declarations,
			final String initialization) {
		return "CREATE OR REPLACE PACKAGE BODY " + dialect.getObjectFullName(schema, name) + " IS\n  "
				+ part(DECLARATIONS, declarations, name)
				+ (initialization == null ? "" : "\n" + part(INITIALIZATION, initialization, name)) + "\nEND "
				+ dialect.quote(name) + ";";
	}

	private static String part(final Pattern pattern, final String source, final String name) {
		final var matcher = pattern.matcher(source == null ? "" : source);
		if (!matcher.matches()) {
			throw new IllegalStateException("Unrecognized openGauss source form of package " + name
					+ "; its CREATE PACKAGE statement cannot be rebuilt.");
		}
		return matcher.group(1).strip();
	}
}
