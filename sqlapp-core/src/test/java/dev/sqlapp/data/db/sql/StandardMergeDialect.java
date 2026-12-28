/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.sql;

import dev.sqlapp.data.db.dialect.Dialect;

/** The standard dialect of a database that has MERGE. */
class StandardMergeDialect extends Dialect {
	private static final long serialVersionUID = 1L;

	StandardMergeDialect() {
		super(() -> null);
	}

	@Override
	public boolean supportsMerge() {
		return true;
	}
}
