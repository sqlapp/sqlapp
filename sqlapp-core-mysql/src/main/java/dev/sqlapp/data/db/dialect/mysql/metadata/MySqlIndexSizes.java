/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.metadata;

import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Sizes from {@code mysql.innodb_index_stats} (MySQL and MariaDB with InnoDB
 * persistent statistics). The table needs a privilege of its own, so sizes stay
 * unknown without it.
 */
final class MySqlIndexSizes {
	/** SELECT denied on the schema, table or column, and a server without the table. */
	private static final Set<Integer> UNAVAILABLE = Set.of(1044, 1142, 1143, 1146);

	private MySqlIndexSizes() {
	}

	/** Runs the query, or logs why the sizes are unknown. */
	static void read(final Runnable query, final Consumer<String> log) {
		try {
			query.run();
		} catch (final RuntimeException e) {
			if (!isUnavailable(e)) {
				throw e;
			}
			log.accept("Index sizes are not read. They need the privilege SELECT on mysql.innodb_index_stats.");
		}
	}

	static boolean isUnavailable(final Throwable error) {
		for (Throwable cause = error; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
			if (cause instanceof SQLException sql && UNAVAILABLE.contains(sql.getErrorCode())) {
				return true;
			}
		}
		return false;
	}

	/** A partition is stored as {@code table#P#partition}; its sizes are added up. */
	static void add(final Map<List<String>, Long> sizes, final String schema, final String table, final String index,
			final long bytes) {
		final int partition = table.toLowerCase(Locale.ROOT).indexOf("#p#");
		sizes.merge(List.of(schema, partition < 0 ? table : table.substring(0, partition), index), bytes, Long::sum);
	}
}
