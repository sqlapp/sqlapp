/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i.sql;

import dev.sqlapp.data.db.dialect.db2.util.Db2SqlBuilder;
import dev.sqlapp.data.db.sql.AbstractTruncateTemporaryTableFactory;
import dev.sqlapp.data.schemas.Table;

/** Clear the session table with DELETE, without an implicit commit or identity restart. */
public class Db2ITruncateTemporaryTableFactory extends AbstractTruncateTemporaryTableFactory<Db2SqlBuilder> {
	@Override
	protected void addTruncateTable(Table table, Db2SqlBuilder builder) {
		if (table == null || table.getName() == null || table.getName().isBlank())
			throw new IllegalArgumentException("Clearing a temporary table requires a table name.");
		String prefix = getTableOptions().getTemporaryTableNamePrefix().apply(table);
		String suffix = getTableOptions().getTemporaryTableNameSuffix().apply(table);
		builder.delete().from().space()._add(getDialect().getTemporaryTableName(table, prefix, suffix, true));
	}
}
