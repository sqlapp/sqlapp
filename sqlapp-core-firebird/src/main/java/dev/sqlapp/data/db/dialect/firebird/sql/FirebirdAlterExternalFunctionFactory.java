/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.firebird.util.FirebirdSqlBuilder;
import dev.sqlapp.data.db.sql.*;
import dev.sqlapp.data.schemas.*;

public class FirebirdAlterExternalFunctionFactory extends SimpleSqlFactory<Function, FirebirdSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Function function) {
		throw new IllegalArgumentException("External function ALTER requires original.diff(target)");
	}

	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		return FirebirdExternalFunctionSql.alter(difference, getSqlFactoryRegistry(), createSqlBuilder());
	}
}
