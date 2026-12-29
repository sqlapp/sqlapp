/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.sql;

import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.schemas.TableRenames;

/** SQL for tables renamed by {@link TableRenames}, to run before the other changes. */
public final class TableRenameSql {

	private TableRenameSql() {
	}

	/**
	 * @param registry SQL factories of the database
	 * @param renames  the renamed tables
	 * @return one rename for each table, in declaration order
	 * @throws UnsupportedOperationException when table renames are not supported for
	 *                                       the database
	 */
	public static List<SqlOperation> create(final SqlFactoryRegistry registry, final TableRenames renames) {
		final List<SqlOperation> result = new ArrayList<>();
		for (final TableRenames.Renamed renamed : renames.renamed()) {
			final SqlFactory<?> factory = registry.getSqlFactory(renamed.table(), SqlType.ALTER);
			if (!(factory instanceof AbstractAlterTableFactory<?> alter)
					|| !alter.getDialect().supportsTableRename()) {
				throw new UnsupportedOperationException("Declared table renames are not supported for "
						+ registry.getDialect().getProductName() + ": " + renamed.declaration()
						+ ". Rename the table with your own SQL first, then compare again without the declaration.");
			}
			result.addAll(alter.createRenameTableSql(renamed.original(), renamed.table()));
		}
		return result;
	}
}
