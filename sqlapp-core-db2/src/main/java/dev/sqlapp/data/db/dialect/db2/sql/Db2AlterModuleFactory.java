/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.sql;

import java.util.List;
import dev.sqlapp.data.db.sql.*;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.State;
import dev.sqlapp.data.schemas.Package;

public class Db2AlterModuleFactory extends Db2CreateModuleFactory {
	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		if (difference.getState() == State.Unchanged)
			return List.of();
		if (difference.getState() != State.Added)
			throw new IllegalArgumentException(
					"Db2 module removal or modification requires an explicit native plan; DROP MODULE removes all members and invalidates dependents");
		return createSql(difference.getTarget(Package.class));
	}
}
