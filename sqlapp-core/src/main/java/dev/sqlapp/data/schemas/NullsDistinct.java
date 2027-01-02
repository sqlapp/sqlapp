/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import java.util.Locale;

/**
 * How a unique index or constraint compares {@code NULL} keys. An unset
 * ({@code null}) value means the default of the database, which differs: SQL
 * Server treats nulls as equal, most other databases as distinct.
 */
public enum NullsDistinct implements EnumProperties {
	/** Rows with a null key part never conflict. */
	Distinct("NULLS DISTINCT"),
	/** Nulls are equal, so a second row with the same null key conflicts. */
	NotDistinct("NULLS NOT DISTINCT"),
	/** Rows conflict unless every key part is null. */
	AllDistinct("NULLS ALL DISTINCT");

	private final String sqlValue;

	NullsDistinct(final String sqlValue) {
		this.sqlValue = sqlValue;
	}

	@Override
	public String getDisplayName() {
		return sqlValue;
	}

	@Override
	public String getDisplayName(final Locale locale) {
		return sqlValue;
	}

	@Override
	public String getSqlValue() {
		return sqlValue;
	}

	/**
	 * @param value enum name or SQL clause, with or without {@code NULLS}
	 * @return the value, or null for a null or blank text
	 * @throws IllegalArgumentException for an unknown text
	 */
	public static NullsDistinct parse(final String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		final String text = value.toUpperCase(Locale.ROOT).replaceAll("[\\s_]+", "").replaceFirst("^NULLS", "");
		for (final NullsDistinct candidate : values()) {
			if (candidate.name().toUpperCase(Locale.ROOT).equals(text)) {
				return candidate;
			}
		}
		throw new IllegalArgumentException("nullsDistinct must be Distinct, NotDistinct or AllDistinct: " + value);
	}
}
