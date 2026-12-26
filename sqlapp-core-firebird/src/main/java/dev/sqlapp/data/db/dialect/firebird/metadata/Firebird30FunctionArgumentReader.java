/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-firebird.
 *
 * sqlapp-core-firebird is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package dev.sqlapp.data.db.dialect.firebird.metadata;

import static dev.sqlapp.util.CommonUtils.trim;

import java.sql.SQLException;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.NamedArgument;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ParameterDirection;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/** Firebird 3.0以降のPSQL関数引数Readerです。 */
public class Firebird30FunctionArgumentReader extends FirebirdFunctionArgumentReader {

	protected Firebird30FunctionArgumentReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected SqlNode getSqlSqlNode(dev.sqlapp.data.schemas.ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("functionArguments30.sql");
	}

	@Override
	protected NamedArgument createNamedArgument(ExResultSet rs) throws SQLException {
		NamedArgument obj = super.createNamedArgument(rs);
		if (getString(rs, "MODULE_NAME") != null)
			return obj;
		obj.setName(trim(getString(rs, "RDB$ARGUMENT_NAME")));
		obj.setRemarks(getString(rs, "REMARKS"));
		FirebirdUtils.setDefaultConstraint(obj, trim(getString(rs, "DEFAULT_SOURCE")));
		obj.setNullable(rs.getInt("NULL_FLAG") != 1);
		if (obj.getDataType() == dev.sqlapp.data.db.datatype.DataType.CHAR
				|| obj.getDataType() == dev.sqlapp.data.db.datatype.DataType.VARCHAR) {
			obj.setLength(rs.getInt("CHAR_LEN"));
		}
		if (rs.getInt("RDB$ARGUMENT_POSITION") > 0) {
			obj.setDirection(ParameterDirection.Input);
		}
		FirebirdRoutineTypeMetadata.apply(obj, rs);
		return obj;
	}
}
