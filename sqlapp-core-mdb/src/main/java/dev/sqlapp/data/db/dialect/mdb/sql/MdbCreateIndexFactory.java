/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-mdb.
 */
package dev.sqlapp.data.db.dialect.mdb.sql;

import dev.sqlapp.data.db.dialect.mdb.util.MdbSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateIndexFactory;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;

/** Generates Access CREATE INDEX syntax, which has no IF NOT EXISTS clause. */
public class MdbCreateIndexFactory extends AbstractCreateIndexFactory<MdbSqlBuilder> {

	@Override
	protected void addUnique(final Index index, final Table table, final MdbSqlBuilder builder) {
		builder.unique(index.isUnique()).index().space();
	}
}
