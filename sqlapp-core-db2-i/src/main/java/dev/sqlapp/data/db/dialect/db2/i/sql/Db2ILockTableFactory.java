/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i.sql;

import dev.sqlapp.data.db.dialect.db2.sql.Db2LockTableFactory;
import dev.sqlapp.data.db.dialect.db2.util.Db2SqlBuilder;
import dev.sqlapp.data.schemas.Table;

/** IBM i SHARE / EXCLUSIVE table locks, using the shared table lock options. */
public class Db2ILockTableFactory extends Db2LockTableFactory {
	@Override
	protected void addLockTable(Table table, Db2SqlBuilder builder) {
		if (table == null || table.getName() == null || table.getName().isBlank())
			throw new IllegalArgumentException("LOCK TABLE requires a table name.");
		if (getOptions().isDecorateSchemaName() && table.getSchemaName() != null
				&& table.getSchemaName().isBlank())
			throw new IllegalArgumentException("LOCK TABLE schema must not be blank.");
		if (getLockMode(table) == null)
			throw new IllegalArgumentException("LOCK TABLE requires SHARE or EXCLUSIVE mode.");
		super.addLockTable(table, builder);
	}
}
