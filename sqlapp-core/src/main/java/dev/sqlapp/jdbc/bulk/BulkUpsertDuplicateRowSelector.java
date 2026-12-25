/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.bulk;

import java.io.Serializable;

import dev.sqlapp.data.schemas.Row;

/** Selects the row retained when two bulk-upsert source rows have one key. */
@FunctionalInterface
public interface BulkUpsertDuplicateRowSelector extends Serializable {
	/**
	 * Returns either {@code retained} or {@code candidate}; other results are
	 * invalid.
	 */
	Row select(Row retained, Row candidate);
}
