/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql;

import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;

/**
 * Index restrictions of a MySQL-compatible product, other than MySQL itself,
 * whose server accepts index definitions that it then ignores. The MySQL SQL
 * factories call it for standalone, inline, ALTER and constraint indexes after
 * the shared MySQL checks, so such a definition fails instead of being lost.
 */
public interface MySqlIndexRestrictions {
	/**
	 * Rejects an index definition the product would not keep.
	 *
	 * @param index      the index, or the index of a constraint
	 * @param table      its table, or {@code null} when unknown
	 * @param primary    whether it is the primary key
	 * @param constraint whether it belongs to a PRIMARY KEY or UNIQUE constraint
	 * @throws IllegalArgumentException when the product would not keep it
	 */
	void validateIndex(Index index, Table table, boolean primary, boolean constraint);
}
