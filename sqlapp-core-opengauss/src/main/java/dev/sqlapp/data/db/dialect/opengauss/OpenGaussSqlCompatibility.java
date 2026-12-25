/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss;

import java.util.Locale;

/**
 * The {@code sql_compatibility} of an openGauss database, fixed by
 * {@code CREATE DATABASE ... DBCOMPATIBILITY}. Only the modes sqlapp has been
 * verified against are listed; the MySQL ({@code B}), Teradata ({@code C}) and
 * other modes are rejected.
 */
public enum OpenGaussSqlCompatibility {
	/** PostgreSQL compatibility. */
	PG,
	/** Oracle compatibility, the default of {@code CREATE DATABASE}. */
	A;

	/** Dialect option that selects the mode without a connection. */
	public static final String OPTION_NAME = "opengauss.sqlCompatibility";

	/**
	 * Parses a {@code sql_compatibility} value or option value.
	 *
	 * @param value {@code PG} or {@code A}, case-insensitive
	 * @return the mode
	 * @throws IllegalArgumentException for any other value
	 */
	public static OpenGaussSqlCompatibility parse(final String value) {
		final String normalized = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
		for (final OpenGaussSqlCompatibility mode : values()) {
			if (mode.name().equals(normalized)) {
				return mode;
			}
		}
		throw new IllegalArgumentException("Unsupported openGauss sql_compatibility: " + value
				+ ". sqlapp supports PG and A databases; B, C and other modes are unverified.");
	}
}
