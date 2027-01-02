/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.sql;

import dev.sqlapp.data.db.dialect.informix.util.InformixSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractOptimizeTableFactory;
import dev.sqlapp.data.schemas.Table;

/**
 * Rebuilds a table and its indexes in the dbspace of the table. Constraints stay,
 * and the table is locked until the statement ends. The sysadmin function
 * {@code table repack shrink} is not used, because it returns a failure as text.
 */
public class InformixOptimizeTableFactory extends AbstractOptimizeTableFactory<InformixSqlBuilder> {
	@Override
	protected void addTableCommand(final Table table, final InformixSqlBuilder builder) {
		if (table.getPartitioning() != null) {
			throw new IllegalArgumentException("Table " + table.getName()
					+ " is fragmented, and ALTER FRAGMENT ... INIT would remove its fragments.");
		}
		final String space = table.getTableSpaceName();
		if (space == null || space.isBlank()) {
			throw new IllegalArgumentException("Optimizing " + table.getName()
					+ " needs its dbspace as tableSpaceName of the table. To look it up: SELECT DBINFO('dbspace', partnum)"
					+ " FROM systables WHERE tabname = '" + table.getName() + "'");
		}
		builder._add("ALTER FRAGMENT ON TABLE ");
		builder.name(table, getOptions().isDecorateSchemaName());
		builder._add(" INIT IN ");
		builder.name(space);
	}
}
