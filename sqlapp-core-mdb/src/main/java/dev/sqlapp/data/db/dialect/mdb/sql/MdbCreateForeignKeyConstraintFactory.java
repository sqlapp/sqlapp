/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-mdb.
 */
package dev.sqlapp.data.db.dialect.mdb.sql;

import dev.sqlapp.data.db.dialect.mdb.util.MdbSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateForeignKeyConstraintFactory;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Table;

/**
 * Keeps non-enforced Access relationships from becoming enforced JDBC
 * constraints.
 */
public class MdbCreateForeignKeyConstraintFactory extends AbstractCreateForeignKeyConstraintFactory<MdbSqlBuilder> {

	@Override
	public void addObjectDetail(final ForeignKeyConstraint key, final Table table, final MdbSqlBuilder builder) {
		if (Boolean.FALSE.equals(key.getEnforced())) {
			throw new UnsupportedOperationException("UCanAccess cannot create a non-enforced Access relationship: "
					+ key.getName() + ". Use MdbJackcessSupport.addRelationship or rebuild instead.");
		}
		super.addObjectDetail(key, table, builder);
	}
}
