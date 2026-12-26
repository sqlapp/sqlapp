/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss;

import java.util.Locale;

/**
 * The {@code sql_compatibility} of an openGauss database, fixed by
 * {@code CREATE DATABASE ... DBCOMPATIBILITY}. Only the modes sqlapp has been
 * verified against are listed. The SQL Server ({@code D}) mode and any other
 * mode are rejected: on 7.0.0-RC3 a {@code D} database fails transactions that
 * used a savepoint with
 * {@code ReleaseCurrentSubTransaction: unexpected state STARTED} and closes the
 * connection.
 */
public enum OpenGaussSqlCompatibility {
	/** PostgreSQL compatibility. */
	PG,
	/** Oracle compatibility, the default of {@code CREATE DATABASE}. */
	A,
	/**
	 * MySQL compatibility through the {@code dolphin} extension: backquoted
	 * identifiers, {@code ||} as logical OR and MySQL data types.
	 */
	B,
	/**
	 * Teradata compatibility. Identifiers, empty strings, {@code ||}, division,
	 * {@code date} and casts behave as in {@code PG}, so it uses the {@code PG}
	 * dialect behavior.
	 */
	C;

	/**
	 * @return whether the mode keeps the PostgreSQL semantics of the {@code PG}
	 *         dialect
	 */
	public boolean isPostgresCompatible() {
		return this == PG || this == C;
	}

	/** Dialect option that selects the mode without a connection. */
	public static final String OPTION_NAME = "opengauss.sqlCompatibility";

	/**
	 * Parses a {@code sql_compatibility} value or option value.
	 *
	 * @param value {@code PG}, {@code A}, {@code B} or {@code C},
	 *              case-insensitive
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
				+ ". sqlapp supports PG, A, B and C databases; D databases end transactions with savepoints"
				+ " in a server error on openGauss 7.0.0-RC3, and other modes are unverified.");
	}
}
