/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.indexusage;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Indexes and statistics read from a database.
 *
 * @param indexes          every visible index of a user table
 * @param foreignKeys      foreign keys, to tell which index supports one
 * @param foreignKeysNeedIndex whether the database refuses to drop the last index
 *                         that starts with the columns of a foreign key
 * @param readAt           time of the read by the clock of the database
 * @param countersSince    time from which the read counters are known to be
 *                         complete, or {@code null} when it is not known
 * @param usageUnavailable why no read counter is available, or {@code null}
 * @param writesPerTable   whether {@link IndexInfo#writes()} counts the changed
 *                         rows of the table and not the changes of the index
 * @param incompleteReason why indexes can be missing without notice, or
 *                         {@code null} when every index was visible
 * @param sources          catalog views read
 * @param notes            limits of the statistics of this database
 */
public record IndexUsageRead(List<IndexInfo> indexes, List<ForeignKeyInfo> foreignKeys,
		boolean foreignKeysNeedIndex, Instant readAt, Instant countersSince, String usageUnavailable, boolean writesPerTable, String incompleteReason,
		List<String> sources, List<String> notes) {
	public IndexUsageRead {
		indexes = List.copyOf(indexes);
		foreignKeys = List.copyOf(foreignKeys);
		Objects.requireNonNull(readAt, "readAt");
		sources = List.copyOf(sources);
		notes = List.copyOf(notes);
	}

	/** Columns of a foreign key on the referring table. */
	public record ForeignKeyInfo(String schema, String table, String name, List<String> columns) {
		public ForeignKeyInfo {
			columns = List.copyOf(columns);
		}
	}
}
