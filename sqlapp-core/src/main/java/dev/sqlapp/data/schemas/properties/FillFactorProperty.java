/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas.properties;

/**
 * Percentage of an index page that is filled when the index is built; null
 * means the default of the database. A database that configures the free space
 * instead, such as {@code PCTFREE}, uses {@code 100 - fillFactor}.
 */
public interface FillFactorProperty<T> {

	Integer getFillFactor();

	/**
	 * @param value 1 to 100, or null for the default of the database
	 * @throws IllegalArgumentException when the value is out of range
	 */
	T setFillFactor(Integer value);

	/**
	 * Converts the free space percentage of a catalog.
	 *
	 * @param percentFree   the free space, or null when unknown
	 * @param databaseDefault the free space the database uses without a clause
	 * @return the fill factor, or null for the default, an unknown or an invalid
	 *         value
	 */
	static Integer ofPercentFree(final Integer percentFree, final int databaseDefault) {
		return percentFree == null || percentFree < 0 || percentFree > 99 || percentFree == databaseDefault ? null
				: Integer.valueOf(100 - percentFree);
	}

	/**
	 * Converts the fill factor of a catalog that uses 0 or a negative value for the
	 * default.
	 *
	 * @param value the value of the catalog
	 * @return the fill factor, or null for the default or an unknown value
	 */
	static Integer ofCatalog(final Integer value) {
		return value == null || value < 1 || value > 100 ? null : value;
	}

	/** Checks a value for {@link #setFillFactor(Integer)}. */
	static Integer check(final Integer value) {
		if (value != null && (value < 1 || value > 100)) {
			throw new IllegalArgumentException("fillFactor must be between 1 and 100: " + value);
		}
		return value;
	}
}
