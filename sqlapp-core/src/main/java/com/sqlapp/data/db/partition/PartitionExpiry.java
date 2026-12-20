package com.sqlapp.data.db.partition;

import java.time.Period;
import java.util.Objects;

/**
 * What a policy does with expired partitions. Without it, expired partitions are
 * only reported. An expiry operation also needs to be allowed by the apply
 * ({@link PartitionApplyOptions#allowedExpiryOperations()}).
 *
 * @param action    operation
 * @param mode      how to detach
 * @param maxPerRun most expired partitions of one table to start in one run,
 *                  1 or more; {@code null} means 1. A finish of a pending detach
 *                  counts as one.
 * @param finalizePending {@code true} to finish, before anything else, a
 *                  concurrent detach of this table that sqlapp started and that
 *                  was interrupted: the apply must allow
 *                  {@link Action#FINALIZE} and a start record of the run must
 *                  match the database, the table and the partition
 * @param archive   moves tables that sqlapp detached in earlier runs to another
 *                  schema, or {@code null}; the apply must allow
 *                  {@link Action#ARCHIVE}
 * @param drop      drops tables that sqlapp detached in earlier runs, or
 *                  {@code null}; the apply must allow {@link Action#DROP}. With
 *                  {@code archive}, only archived tables are dropped.
 */
public record PartitionExpiry(Action action, Mode mode, Integer maxPerRun, boolean finalizePending, Archive archive,
		Drop drop, String targetTable) {

	/** Operation on an expired partition. */
	public enum Action {
		/** Detach the partition; it stays as an ordinary table. */
		DETACH,
		/** Drop an active expired partition directly. */
		DROP_PARTITION,
		/** Move an active expired partition directly into an existing archive table. */
		MOVE,
		/**
		 * Finish a pending concurrent detach with {@code DETACH PARTITION ...
		 * FINALIZE}. Only the apply allows it; a policy asks for it with
		 * {@link PartitionExpiry#finalizePending()}.
		 */
		FINALIZE,
		/**
		 * Move a table that sqlapp detached to the archive schema with
		 * {@code ALTER TABLE ... SET SCHEMA}. Only the apply allows it; a policy asks
		 * for it with {@link PartitionExpiry#archive()}.
		 */
		ARCHIVE,
		/**
		 * Drop a table that sqlapp detached with {@code DROP TABLE ... RESTRICT}. Only
		 * the apply allows it; a policy asks for it with {@link PartitionExpiry#drop()}.
		 */
		DROP
	}

	/**
	 * Moves detached tables to another schema.
	 *
	 * @param schemaName schema to move them to; it must exist
	 * @param maxPerRun  most tables of one partitioned table to move in one run, 1
	 *                   or more; {@code null} means 1
	 */
	public record Archive(String schemaName, Integer maxPerRun) {
		public Archive {
			if (schemaName == null || schemaName.isBlank()) {
				throw new IllegalArgumentException("The archive schema is required");
			}
			maxPerRun = limit(maxPerRun);
		}
	}

	/**
	 * Drops detached tables.
	 *
	 * @param after     time from the detach, as sqlapp first confirmed it, to the
	 *                  drop: a positive number of days or of months
	 * @param maxPerRun most tables of one partitioned table to drop in one run, 1
	 *                  or more; {@code null} means 1
	 */
	public record Drop(Period after, Integer maxPerRun) {
		public Drop {
			Objects.requireNonNull(after, "after");
			boolean days = after.getYears() == 0 && after.getMonths() == 0 && after.getDays() > 0;
			boolean months = after.getYears() == 0 && after.getDays() == 0 && after.getMonths() > 0;
			if (!days && !months) {
				throw new IllegalArgumentException("drop.after must be a positive number of days or of months: " + after);
			}
			maxPerRun = limit(maxPerRun);
		}
	}

	private static int limit(Integer value) {
		if (value == null) {
			return DEFAULT_MAX_PER_RUN;
		}
		if (value < 1) {
			throw new IllegalArgumentException("maxPerRun must be 1 or more: " + value);
		}
		return value;
	}

	/** How a partition is detached. */
	public enum Mode {
		/** {@code DETACH PARTITION} in a transaction. */
		NORMAL,
		/**
		 * {@code DETACH PARTITION ... CONCURRENTLY}, outside a transaction
		 * (PostgreSQL 14 or later). It is not used while the table has a default
		 * partition, and it never falls back to {@link #NORMAL}. An interrupted
		 * detach stays pending and needs {@code FINALIZE}.
		 */
		CONCURRENTLY
	}

	/** Default of {@link #maxPerRun()}. */
	public static final int DEFAULT_MAX_PER_RUN = 1;

	/** @return the mode of the DDL */
	public PartitionDdlFactory.DetachMode detachMode() {
		return mode == Mode.CONCURRENTLY ? PartitionDdlFactory.DetachMode.CONCURRENTLY
				: PartitionDdlFactory.DetachMode.NORMAL;
	}

	/**
	 * An expiry that does not finish pending detaches.
	 */
	public PartitionExpiry(Action action, Mode mode, Integer maxPerRun) {
		this(action, mode, maxPerRun, false);
	}

	/**
	 * An expiry that neither archives nor drops.
	 */
	public PartitionExpiry(Action action, Mode mode, Integer maxPerRun, boolean finalizePending) {
		this(action, mode, maxPerRun, finalizePending, null, null);
	}

	/**
	 * @return {@code true} when detached tables are archived or dropped
	 */
	public boolean retires() {
		return archive != null || drop != null;
	}

	/**
	 * An expiry without a target table.
	 */
	public PartitionExpiry(Action action, Mode mode, Integer maxPerRun, boolean finalizePending, Archive archive,
			Drop drop) {
		this(action, mode, maxPerRun, finalizePending, archive, drop, null);
	}

	/**
	 * Direct {@link Action#DROP_PARTITION} expiry.
	 */
	public static PartitionExpiry dropPartition(Integer maxPerRun) {
		return new PartitionExpiry(Action.DROP_PARTITION, Mode.NORMAL, maxPerRun, false, null, null, null);
	}

	/**
	 * Direct {@link Action#MOVE} expiry into an existing archive table.
	 */
	public static PartitionExpiry move(String targetTable, Integer maxPerRun) {
		return new PartitionExpiry(Action.MOVE, Mode.NORMAL, maxPerRun, false, null, null, targetTable);
	}

	/**
	 * Splits a validated {@code targetTable} ({@code table} or {@code schema.table},
	 * with optional SQL double-quoted identifiers for names containing dots or
	 * quotes) into {@code [schemaName, tableName]}, using {@code defaultSchema}
	 * when unqualified.
	 */
	public static String[] splitTargetTable(String defaultSchema, String targetTable) {
		Objects.requireNonNull(targetTable, "targetTable");
		String s = targetTable.trim();
		if (s.isEmpty()) {
			throw new IllegalArgumentException("targetTable must be 'table' or 'schema.table': " + targetTable);
		}
		int dot = -1;
		boolean inQuote = false;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '"') {
				if (inQuote && i + 1 < s.length() && s.charAt(i + 1) == '"') {
					i++;
				} else {
					inQuote = !inQuote;
				}
			} else if (c == '.' && !inQuote) {
				if (dot >= 0) {
					throw new IllegalArgumentException(
							"targetTable must be 'table' or 'schema.table': " + targetTable);
				}
				dot = i;
			}
		}
		if (inQuote) {
			throw new IllegalArgumentException("targetTable has an unclosed double quote: " + targetTable);
		}
		if (dot >= 0) {
			String schema = unquoteTargetPart(s.substring(0, dot), targetTable);
			String table = unquoteTargetPart(s.substring(dot + 1), targetTable);
			return new String[] { schema, table };
		}
		return new String[] { defaultSchema, unquoteTargetPart(s, targetTable) };
	}

	private static String unquoteTargetPart(String raw, String original) {
		if (raw.isBlank()) {
			throw new IllegalArgumentException("targetTable must be 'table' or 'schema.table': " + original);
		}
		if (raw.startsWith("\"")) {
			if (!raw.endsWith("\"") || raw.length() < 2) {
				throw new IllegalArgumentException("targetTable has malformed double quotes: " + original);
			}
			String inner = raw.substring(1, raw.length() - 1);
			for (int i = 0; i < inner.length(); i++) {
				if (inner.charAt(i) == '"') {
					if (i + 1 < inner.length() && inner.charAt(i + 1) == '"') {
						i++;
					} else {
						throw new IllegalArgumentException("targetTable has unescaped double quote: " + original);
					}
				}
			}
			String unquoted = inner.replace("\"\"", "\"");
			if (unquoted.isBlank()) {
				throw new IllegalArgumentException("targetTable must be 'table' or 'schema.table': " + original);
			}
			return unquoted;
		}
		if (raw.indexOf('"') >= 0) {
			throw new IllegalArgumentException("targetTable has unexpected double quote: " + original);
		}
		return raw;
	}

	/**
	 * @return stable fingerprint text; matches the pre-1.0 record format when
	 *         {@code targetTable} is {@code null}
	 */
	public String fingerprintText() {
		String base = "PartitionExpiry[action=" + action + ", mode=" + mode + ", maxPerRun=" + maxPerRun
				+ ", finalizePending=" + finalizePending + ", archive=" + archive + ", drop=" + drop + "]";
		return targetTable == null ? base : base + "|targetTable=" + targetTable;
	}

	public PartitionExpiry {
		Objects.requireNonNull(action, "action");
		if (action != Action.DETACH && action != Action.DROP_PARTITION && action != Action.MOVE) {
			throw new IllegalArgumentException(
					"The action of a policy must be DETACH, DROP_PARTITION or MOVE: " + action);
		}
		if (action == Action.DETACH) {
			Objects.requireNonNull(mode, "mode");
		} else if (mode == null) {
			mode = Mode.NORMAL;
		}
		if (maxPerRun == null) {
			maxPerRun = DEFAULT_MAX_PER_RUN;
		}
		if (maxPerRun < 1) {
			throw new IllegalArgumentException("maxPerRun must be 1 or more: " + maxPerRun);
		}
		if (targetTable != null && targetTable.isBlank()) {
			targetTable = null;
		}
		if (action == Action.MOVE) {
			if (targetTable == null) {
				throw new IllegalArgumentException("MOVE requires targetTable");
			}
			splitTargetTable("default", targetTable);
		} else if (targetTable != null) {
			throw new IllegalArgumentException("targetTable is only valid with MOVE: " + action);
		}
		if (action == Action.DROP_PARTITION || action == Action.MOVE) {
			if (mode == Mode.CONCURRENTLY) {
				throw new IllegalArgumentException(action + " does not support CONCURRENTLY mode");
			}
			if (finalizePending) {
				throw new IllegalArgumentException(action + " does not support finalizePending");
			}
			if (archive != null || drop != null) {
				throw new IllegalArgumentException(action + " does not support two-stage archive/drop retirement");
			}
		}
	}
}
