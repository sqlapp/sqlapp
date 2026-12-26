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
import dev.sqlapp.data.db.metadata.RoutineArgumentReader;
import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.jdbc.ExResultSet;

/** Firebird 3.0以降のPSQL関数Readerです。 */
public class Firebird30FunctionReader extends FirebirdFunctionReader {
	@Override
	protected dev.sqlapp.jdbc.sql.node.SqlNode getSqlSqlNode(dev.sqlapp.data.schemas.ProductVersionInfo version) {
		return getSqlNodeCache().getString("functions30.sql");
	}

	protected Firebird30FunctionReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected Function createFunction(ExResultSet rs) throws SQLException {
		Function obj = super.createFunction(rs);
		FirebirdCompilationState.blr(rs, obj);
		String owner = trim(getString(rs, "RDB$OWNER_NAME"));
		if (owner != null) {
			obj.getSpecifics().put("firebird.owner", owner);
		}
		String engine = trim(getString(rs, "RDB$ENGINE_NAME"));
		if (engine != null) {
			obj.getSpecifics().put("firebird.external.engine", engine);
			obj.getSpecifics().put("firebird.external.entrypoint", trim(getString(rs, "RDB$ENTRYPOINT")));
		}
		obj.setDeterministic(rs.getInt("RDB$DETERMINISTIC_FLAG") == 1);
		if (this.getReaderOptions().isReadStatement()) {
			obj.setStatement(trim(getString(rs, "RDB$FUNCTION_SOURCE")));
		}
		return obj;
	}

	@Override
	protected RoutineArgumentReader<?> newRoutineArgumentReader() {
		return new Firebird30FunctionArgumentReader(this.getDialect());
	}
}
