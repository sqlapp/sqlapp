/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.indexusage;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

import dev.sqlapp.data.diagnostics.DiagnosticTarget;

/**
 * Definition and usage of an index.
 *
 * @param target       the index, with its table as the parent
 * @param method       kind of index together with every property that makes two
 *                     indexes with the same columns different
 * @param comparable   whether the definition was read completely enough to compare
 *                     it with other indexes
 * @param prefixSearch whether the index also serves a search on its leading keys
 * @param keys         keys in order
 * @param included     columns that are stored but not searched
 * @param condition    predicate of a partial or filtered index, or {@code null}
 * @param enforces     rule that the index enforces, such as {@code UNIQUE}, or
 *                     {@code null}
 * @param role         what else needs the index
 * @param usable       whether the database uses the index at all
 * @param sizeBytes    size, or {@code null} when not known
 * @param reads        number of scans and lookups, or {@code null} when not known
 * @param writes       number of changes, or {@code null} when not known
 * @param lastRead     time of the last read, or {@code null} when not known
 * @param notBefore    time before which the index cannot have existed or its
 *                     counters can be incomplete, or {@code null} when not known
 */
public record IndexInfo(DiagnosticTarget target, String method, boolean comparable, boolean prefixSearch,
		List<Key> keys, List<String> included, String condition, String enforces, Role role, boolean usable,
		Long sizeBytes, Long reads, Long writes, Instant lastRead, Instant notBefore) {

	/** What else needs an index, from the least to the most important. */
	public enum Role {
		NONE(null),
		CLUSTERED("holds the rows of the table"),
		REPLICA_IDENTITY("is the replica identity of the table"),
		FOREIGN_KEY_TARGET("is referenced by a foreign key"),
		CONSTRAINT("belongs to a constraint"),
		PRIMARY_KEY("belongs to the primary key");

		private final String text;

		Role(final String text) {
			this.text = text;
		}

		/** The role as the rest of a sentence, or {@code null} for {@link #NONE}. */
		public String text() {
			return text;
		}
	}

	/**
	 * A key of an index.
	 *
	 * @param column column name, or {@code null} for an expression
	 * @param text   column or expression with order, operator class and collation
	 *               where they are not the default; keys with the same text are the
	 *               same
	 */
	public record Key(String column, String text) {
		public Key {
			Objects.requireNonNull(text, "text");
		}
	}

	public IndexInfo {
		Objects.requireNonNull(target, "target");
		Objects.requireNonNull(method, "method");
		Objects.requireNonNull(role, "role");
		keys = List.copyOf(keys);
		included = List.copyOf(included);
	}

	/** Keys, included columns and predicate for messages. */
	public String definition() {
		final StringBuilder text = new StringBuilder(method).append(" (")
				.append(String.join(", ", keys.stream().map(Key::text).toList())).append(')');
		if (!included.isEmpty()) {
			text.append(" INCLUDE (").append(String.join(", ", included)).append(')');
		}
		if (condition != null) {
			text.append(" WHERE ").append(condition);
		}
		return enforces == null ? text.toString() : enforces + " " + text;
	}
}
