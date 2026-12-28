/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.firebird.util.FirebirdPrivilege;
import dev.sqlapp.data.db.dialect.firebird.util.FirebirdSqlBuilder;
import dev.sqlapp.data.db.sql.*;
import dev.sqlapp.data.schemas.Function;

public class FirebirdDropFunctionFactory extends SimpleSqlFactory<Function, FirebirdSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Function function) {
		FirebirdPrivilege.identifier(function.getName(), "function name");
		var builder = createSqlBuilder()
				._add(FirebirdExternalFunctionSql.legacy(function, getDialect()) ? "DROP EXTERNAL FUNCTION "
						: "DROP FUNCTION ")
				.name(function.getName());
		return List.of(new SqlOperation(builder.toString(), SqlType.DROP, function));
	}
}
