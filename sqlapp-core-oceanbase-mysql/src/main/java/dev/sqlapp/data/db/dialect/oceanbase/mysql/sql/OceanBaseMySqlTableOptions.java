/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.sql;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import dev.sqlapp.data.schemas.Table;

/**
 * OceanBase MySQL-mode table storage options, kept in the table specifics.
 * <p>
 * Only values that differ from the OceanBase built-in defaults are stored, so a
 * table without them follows the defaults of the tenant it is created in. The
 * keys carry an {@code OB_} prefix: specifics share one case-insensitive
 * difference map with the Schema properties, and {@code COMPRESSION} would
 * collide with the boolean compression property.
 */
public final class OceanBaseMySqlTableOptions {
	/** {@code COMPRESSION}, for example {@code lz4_1.0}; default {@code zstd_1.3.8}. */
	public static final String COMPRESSION = "OB_COMPRESSION";
	/** {@code BLOCK_SIZE} in bytes; default 16384. */
	public static final String BLOCK_SIZE = "OB_BLOCK_SIZE";
	/** {@code TABLEGROUP} name; default none. */
	public static final String TABLEGROUP = "OB_TABLEGROUP";
	/** {@code TABLE_MODE}: QUEUING, MODERATE, SUPER or EXTREME; default NORMAL. */
	public static final String TABLE_MODE = "OB_TABLE_MODE";
	/** {@code DUPLICATE_SCOPE}: CLUSTER for a replicated table; default NONE. */
	public static final String DUPLICATE_SCOPE = "OB_DUPLICATE_SCOPE";
	/**
	 * {@code WITH COLUMN GROUP(...)} of OceanBase 4.3: {@code all columns},
	 * {@code each column} or {@code all columns, each column}; default none (row
	 * store).
	 */
	public static final String COLUMN_GROUP = "OB_COLUMN_GROUP";
	/** {@code ORGANIZATION} of OceanBase 4.3: HEAP; default INDEX. */
	public static final String ORGANIZATION = "OB_ORGANIZATION";

	/** The OceanBase built-in {@code default_compress_func}. */
	public static final String DEFAULT_COMPRESSION = "zstd_1.3.8";
	/** The OceanBase default block size. */
	public static final int DEFAULT_BLOCK_SIZE = 16384;
	/** The OceanBase default table mode. */
	public static final String DEFAULT_TABLE_MODE = "NORMAL";
	/** The OceanBase default duplicate scope. */
	public static final String DEFAULT_DUPLICATE_SCOPE = "NONE";
	/** The OceanBase default table organization. */
	public static final String DEFAULT_ORGANIZATION = "INDEX";

	/** {@code __all_table.table_mode} low byte; index is the code, 2 is internal. */
	private static final List<String> TABLE_MODES = java.util.Arrays.asList("NORMAL", "QUEUING", null, "MODERATE",
			"SUPER", "EXTREME");
	/** {@code __all_table.table_mode} bit of {@code ORGANIZATION HEAP}. */
	private static final long HEAP_BIT = 1L << 30;
	private static final Set<String> DUPLICATE_SCOPES = Set.of("NONE", "CLUSTER");
	private static final Set<String> COLUMN_GROUPS = Set.of("all columns", "each column", "all columns, each column");
	private static final Pattern COMPRESSION_VALUE = Pattern.compile("[a-z0-9_.]+");

	private OceanBaseMySqlTableOptions() {
	}

	/**
	 * Decodes the OceanBase table mode from {@code __all_table.table_mode}.
	 *
	 * @param tableMode {@code __all_table.table_mode}
	 * @return the table mode name
	 * @throws IllegalStateException for a mode this module does not know
	 */
	public static String tableMode(final long tableMode) {
		final int code = (int) (tableMode & 0xFF);
		final String mode = code < TABLE_MODES.size() ? TABLE_MODES.get(code) : null;
		if (mode == null)
			throw new IllegalStateException("Unknown OceanBase table mode code " + code + " in " + tableMode);
		return mode;
	}

	/**
	 * Decodes the OceanBase table organization from {@code __all_table.table_mode}.
	 *
	 * @param tableMode {@code __all_table.table_mode}
	 * @return {@code HEAP} or {@code INDEX}
	 */
	public static String organization(final long tableMode) {
		return (tableMode & HEAP_BIT) != 0 ? "HEAP" : "INDEX";
	}

	/**
	 * Decodes the OceanBase duplicate scope from {@code __all_table.duplicate_scope}.
	 *
	 * @param code {@code __all_table.duplicate_scope}
	 * @return the duplicate scope name
	 * @throws IllegalStateException for a scope this module does not know
	 */
	public static String duplicateScope(final int code) {
		return switch (code) {
		case 0 -> "NONE";
		case 1 -> "CLUSTER";
		default -> throw new IllegalStateException("Unknown OceanBase duplicate scope code " + code);
		};
	}

	/**
	 * Formats the OceanBase {@code WITH COLUMN GROUP} specification from catalog counts.
	 *
	 * @param allColumns  number of {@code all columns} groups (type 1)
	 * @param eachColumn  number of single-column groups (type 3)
	 * @param otherGroups number of groups of other types
	 * @return the {@code WITH COLUMN GROUP} list, or null for a row store
	 * @throws IllegalStateException for column groups this module cannot model
	 */
	public static String columnGroup(final long allColumns, final long eachColumn, final long otherGroups) {
		if (otherGroups > 0)
			throw new IllegalStateException("Unsupported OceanBase column groups: " + otherGroups + " of other types");
		if (allColumns > 0 && eachColumn > 0)
			return "all columns, each column";
		if (allColumns > 0)
			return "all columns";
		return eachColumn > 0 ? "each column" : null;
	}

	static String compression(final String value) {
		if (value == null)
			return null;
		final String normalized = value.trim().toLowerCase(Locale.ROOT);
		if (!COMPRESSION_VALUE.matcher(normalized).matches())
			throw new IllegalArgumentException("Invalid OceanBase compression: " + value);
		return normalized;
	}

	static Integer blockSize(final String value) {
		if (value == null)
			return null;
		try {
			final int size = Integer.parseInt(value.trim());
			if (size > 0)
				return size;
		} catch (final NumberFormatException e) {
			// reported below
		}
		throw new IllegalArgumentException("Invalid OceanBase block size: " + value);
	}

	static String tableMode(final String value) {
		return choice(value, TABLE_MODES.stream().filter(java.util.Objects::nonNull).toList(), "table mode");
	}

	static String duplicateScope(final String value) {
		return choice(value, DUPLICATE_SCOPES, "duplicate scope");
	}

	static String organization(final String value) {
		return choice(value, Set.of("INDEX", "HEAP"), "organization");
	}

	static String columnGroup(final String value) {
		if (value == null)
			return null;
		final String normalized = value.trim().toLowerCase(Locale.ROOT).replaceAll("\\s*,\\s*", ", ")
				.replaceAll("\\s+", " ");
		if (!COLUMN_GROUPS.contains(normalized))
			throw new IllegalArgumentException(
					"Unsupported OceanBase column group: " + value + ". Expected one of " + COLUMN_GROUPS);
		return normalized;
	}

	private static String choice(final String value, final java.util.Collection<String> allowed, final String what) {
		if (value == null)
			return null;
		final String normalized = value.trim().toUpperCase(Locale.ROOT);
		if (!allowed.contains(normalized))
			throw new IllegalArgumentException(
					"Invalid OceanBase " + what + ": " + value + ". Expected one of " + allowed);
		return normalized;
	}

	static String value(final Table table, final String key) {
		return table == null ? null : table.getSpecifics().get(key);
	}

	/**
	 * Fails for options OceanBase 4.2 does not have.
	 *
	 * @param table the table to create or change
	 */
	static void requireRelease43(final Table table) {
		if (columnGroup(value(table, COLUMN_GROUP)) != null)
			throw new IllegalArgumentException(
					"OceanBase 4.2 has no column groups; OceanBase 4.3 or later is required: " + table.getName());
		if ("HEAP".equals(organization(value(table, ORGANIZATION))))
			throw new IllegalArgumentException(
					"OceanBase 4.2 has no ORGANIZATION HEAP; OceanBase 4.3 or later is required: " + table.getName());
	}

	static String literal(final String value) {
		return "'" + value.replace("'", "''") + "'";
	}
}
