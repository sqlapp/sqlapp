/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.client;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Optional settings of one object write. The defaults need no configuration:
 * database-generated values, every mapped column, zero or unknown affected
 * counts reported rather than raised, and the primary key as match key for
 * merge and insertNotExists. Instances are immutable; every method returns a
 * copy.
 */
public final class WriteOptions {

	/** Default JDBC batch size of batch operations. */
	public static final int DEFAULT_BATCH_SIZE = 500;

	private static final WriteOptions DEFAULTS = new WriteOptions(DEFAULT_BATCH_SIZE, false, Set.of(), Set.of(), false,
			List.of(), false, Set.of(), false);

	private final int batchSize;
	private final boolean expectOne;
	private final Set<String> useDatabaseDefault;
	private final Set<String> defaultWhenNull;
	private final boolean preserveGeneratedValues;
	private final List<String> matchKey;
	private final boolean identityInsertInitiallyOff;
	private final Set<String> updateColumns;
	private final boolean returnGeneratedValues;

	private WriteOptions(final int batchSize, final boolean expectOne, final Set<String> useDatabaseDefault,
			final Set<String> defaultWhenNull, final boolean preserveGeneratedValues, final List<String> matchKey,
			final boolean identityInsertInitiallyOff, final Set<String> updateColumns,
			final boolean returnGeneratedValues) {
		this.batchSize = batchSize;
		this.expectOne = expectOne;
		this.useDatabaseDefault = Set.copyOf(useDatabaseDefault);
		this.defaultWhenNull = Set.copyOf(defaultWhenNull);
		this.preserveGeneratedValues = preserveGeneratedValues;
		this.matchKey = List.copyOf(matchKey);
		this.identityInsertInitiallyOff = identityInsertInitiallyOff;
		this.updateColumns = Set.copyOf(updateColumns);
		this.returnGeneratedValues = returnGeneratedValues;
	}

	/** The defaults. */
	public static WriteOptions defaults() {
		return DEFAULTS;
	}

	/**
	 * Maximum inputs per JDBC batch. It never changes the transaction boundary: one
	 * operation commits once.
	 */
	public WriteOptions batchSize(final int batchSize) {
		if (batchSize < 1) {
			throw new IllegalArgumentException("batchSize must be positive: " + batchSize);
		}
		return new WriteOptions(batchSize, expectOne, useDatabaseDefault, defaultWhenNull, preserveGeneratedValues,
				matchKey, identityInsertInitiallyOff, updateColumns, returnGeneratedValues);
	}

	/**
	 * Requires exactly one known affected row per input. Zero, more than one or an
	 * unknown count fails the operation and rolls back an owned transaction. It is
	 * a count assertion, not optimistic locking; see {@link DbVersion} for that.
	 */
	public WriteOptions expectOne() {
		return new WriteOptions(batchSize, true, useDatabaseDefault, defaultWhenNull, preserveGeneratedValues, matchKey,
				identityInsertInitiallyOff, updateColumns, returnGeneratedValues);
	}

	/**
	 * Omits these properties from INSERT so the database default applies, for every
	 * input (fixed SQL shape).
	 */
	public WriteOptions useDatabaseDefault(final String... properties) {
		return new WriteOptions(batchSize, expectOne, union(useDatabaseDefault, properties), defaultWhenNull,
				preserveGeneratedValues, matchKey, identityInsertInitiallyOff, updateColumns, returnGeneratedValues);
	}

	/**
	 * Omits these properties from INSERT only for inputs whose value is null, so
	 * the database default applies; other inputs insert their value. Batches flush
	 * when the resulting SQL shape changes (dynamic shape). Without this option a
	 * null property inserts SQL NULL.
	 */
	public WriteOptions defaultWhenNull(final String... properties) {
		return new WriteOptions(batchSize, expectOne, useDatabaseDefault, union(defaultWhenNull, properties),
				preserveGeneratedValues, matchKey, identityInsertInitiallyOff, updateColumns, returnGeneratedValues);
	}

	/**
	 * Inserts supplied values of database-generated properties instead of rejecting
	 * them. On SQL Server the client enables {@code IDENTITY_INSERT} for the target
	 * table only while such inputs run; a connection it does not own also needs
	 * {@link #identityInsertInitiallyOff()}.
	 */
	public WriteOptions preserveGeneratedValues() {
		return new WriteOptions(batchSize, expectOne, useDatabaseDefault, defaultWhenNull, true, matchKey,
				identityInsertInitiallyOff, updateColumns, returnGeneratedValues);
	}

	/**
	 * Match key for merge or insertNotExists, as property names. It must map
	 * exactly the columns of the primary key or of one unique constraint of the
	 * Schema table.
	 */
	public WriteOptions matchKey(final String... properties) {
		Objects.requireNonNull(properties, "properties");
		if (properties.length == 0) {
			throw new IllegalArgumentException("matchKey requires at least one property");
		}
		if (new HashSet<>(Arrays.asList(properties)).size() != properties.length) {
			throw new IllegalArgumentException("matchKey names a property twice: " + Arrays.toString(properties));
		}
		return new WriteOptions(batchSize, expectOne, useDatabaseDefault, defaultWhenNull, preserveGeneratedValues,
				Arrays.asList(properties), identityInsertInitiallyOff, updateColumns, returnGeneratedValues);
	}

	/**
	 * Declares that SQL Server {@code IDENTITY_INSERT} is OFF for every table in
	 * the session of a caller- or Spring-managed connection. Explicit identity
	 * values need that setting, only one table per session can have it enabled, and
	 * the client cannot see the caller's setting. It is not needed for connections
	 * the client owns, and ignored by dialects without the setting.
	 */
	public WriteOptions identityInsertInitiallyOff() {
		return new WriteOptions(batchSize, expectOne, useDatabaseDefault, defaultWhenNull, preserveGeneratedValues,
				matchKey, true, updateColumns, returnGeneratedValues);
	}

	/**
	 * Limits the matched branch of merge/batchMerge to these mapped properties.
	 * Inserts still supply every mapped insertable property. Keys and generated
	 * properties cannot be selected. An empty selection is rejected.
	 */
	public WriteOptions updateColumns(final String... properties) {
		Objects.requireNonNull(properties, "properties");
		if (properties.length == 0 || new HashSet<>(Arrays.asList(properties)).size() != properties.length) {
			throw new IllegalArgumentException("updateColumns requires distinct properties");
		}
		return new WriteOptions(batchSize, expectOne, useDatabaseDefault, defaultWhenNull, preserveGeneratedValues,
				matchKey, identityInsertInitiallyOff, Set.copyOf(Arrays.asList(properties)), returnGeneratedValues);
	}

	/**
	 * Requests returning database-generated column values (such as a generated
	 * surrogate primary key) from {@code merge} and {@code batchMerge} when the
	 * dialect supports a native returning result set. Fails before DML with
	 * {@link WriteException.Reason#UNSUPPORTED} on dialects without support.
	 */
	public WriteOptions returnGeneratedValues() {
		return new WriteOptions(batchSize, expectOne, useDatabaseDefault, defaultWhenNull, preserveGeneratedValues,
				matchKey, identityInsertInitiallyOff, updateColumns, true);
	}

	/**
	 * Whether {@code merge} and {@code batchMerge} return database-generated column
	 * values.
	 */
	public boolean isReturnGeneratedValues() {
		return returnGeneratedValues;
	}

	/**
	 * Merge update properties; empty means every mapped non-key writable property.
	 */
	public Set<String> getUpdateColumns() {
		return updateColumns;
	}

	public int getBatchSize() {
		return batchSize;
	}

	public boolean isExpectOne() {
		return expectOne;
	}

	public Set<String> getUseDatabaseDefault() {
		return useDatabaseDefault;
	}

	public Set<String> getDefaultWhenNull() {
		return defaultWhenNull;
	}

	public boolean isPreserveGeneratedValues() {
		return preserveGeneratedValues;
	}

	public boolean isIdentityInsertInitiallyOff() {
		return identityInsertInitiallyOff;
	}

	/**
	 * Match-key properties for merge or insertNotExists; empty means the primary
	 * key.
	 */
	public List<String> getMatchKey() {
		return matchKey;
	}

	private static Set<String> union(final Set<String> current, final String... properties) {
		Objects.requireNonNull(properties, "properties");
		final Set<String> set = new LinkedHashSet<>(current);
		for (final String property : properties) {
			set.add(Objects.requireNonNull(property, "property"));
		}
		return set;
	}
}
