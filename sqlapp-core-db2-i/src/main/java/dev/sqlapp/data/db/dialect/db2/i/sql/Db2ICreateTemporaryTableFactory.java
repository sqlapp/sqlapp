/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i.sql;

import java.util.List;

import dev.sqlapp.data.db.dialect.db2.sql.DB2CreateTemporaryTableFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.Table;

/** IBM i session tables using shared column, index and commit options. */
public class Db2ICreateTemporaryTableFactory extends DB2CreateTemporaryTableFactory {
	@Override
	public List<SqlOperation> createSql(Table table) {
		if (table == null || table.getName() == null || table.getName().isBlank() || table.getColumns().isEmpty())
			throw new IllegalArgumentException("A temporary table requires a name and at least one column.");
		if (!table.getConstraints().isEmpty()
				|| table.getColumns().stream().anyMatch(column -> column.getCheckConstraint() != null))
			throw new IllegalArgumentException(
					"IBM i declared temporary tables cannot have constraints; use a constraint-free template and indexes.");
		if (table.getPartitioning() != null)
			throw new IllegalArgumentException("IBM i declared temporary tables cannot be partitioned.");
		return super.createSql(table);
	}
}
