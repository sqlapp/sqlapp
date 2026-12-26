/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hirdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hirdb.  If not, see <http://www.gnu.org/licenses/>.
 */
package dev.sqlapp.data.db.dialect.hirdb.sql;

import java.util.List;

import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.Table;

/**
 * Common temporary-table entry point using the validated HiRDB table generator.
 */
public class HiRDBCreateTemporaryTableFactory extends HiRDBCreateTableFactory {

	/** Creates the factory. */
	public HiRDBCreateTemporaryTableFactory() {
	}

	@Override
	public List<SqlOperation> createSql(Table table) {
		if (table.getTableType() != null && table.getTableType() != Table.TableType.File
				&& table.getTableType() != Table.TableType.Temporary)
			throw new UnsupportedOperationException("Cannot convert a specialized HiRDB table to a temporary table");
		// Validate before combining names, and retain schema/columns/indexes on a copy.
		getDialect().getTemporaryTableName(table, null, null, false);
		String prefix = getTableOptions().getTemporaryTableNamePrefix().apply(table);
		String suffix = getTableOptions().getTemporaryTableNameSuffix().apply(table);
		Table temporary = table.clone().setTableType(Table.TableType.Temporary);
		temporary.setName((prefix == null ? "" : prefix) + table.getName() + (suffix == null ? "" : suffix));
		temporary.getSpecifics().putIfAbsent("hirdb.TMP_COMMIT_ROWS",
				getTableOptions().getTempTableOnCommitPreserveRows().test(table) ? "P" : "D");
		return super.createSql(temporary);
	}

	@Override
	protected SqlOperation createOperation(String text, SqlType type, DbCommonObject<?> original) {
		return super.createOperation(text,
				type == SqlType.CREATE && original instanceof Table ? SqlType.CREATE_TEMPORARY : type, original);
	}
}
