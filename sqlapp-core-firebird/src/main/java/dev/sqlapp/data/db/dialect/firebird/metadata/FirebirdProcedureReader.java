/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-firebird.
 *
 * sqlapp-core-firebird is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-firebird is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-firebird.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.firebird.metadata;

import static dev.sqlapp.util.CommonUtils.list;
import static dev.sqlapp.util.CommonUtils.trim;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.ProcedureReader;
import dev.sqlapp.data.db.metadata.RoutineArgumentReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Procedure;
import dev.sqlapp.data.schemas.NamedArgument;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

public class FirebirdProcedureReader extends ProcedureReader {

	protected FirebirdProcedureReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Procedure> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		final List<Procedure> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				Procedure procedure = createProcedure(rs);
				result.add(procedure);
			}
		});
		return result;
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("procedures.sql");
	}

	protected Procedure createProcedure(ExResultSet rs) throws SQLException {
		String name = trim(getString(rs, "RDB$PROCEDURE_NAME"));
		String source = trim(getString(rs, "RDB$PROCEDURE_SOURCE"));
		Procedure procedure = new Procedure(name);
		procedure.setRemarks(getString(rs, "RDB$DESCRIPTION"));
		String owner = trim(getString(rs, "RDB$OWNER_NAME"));
		if (owner != null) {
			procedure.getSpecifics().put("firebird.owner", owner);
		}
		if (this.getReaderOptions().isReadStatement()) {
			procedure.setStatement(source);
		}
		return procedure;
	}

	@Override
	protected void setMetadataDetail(Connection connection, ParametersContext context, List<Procedure> procedures)
			throws SQLException {
		FirebirdProcedureArgumentReader reader = (FirebirdProcedureArgumentReader) newRoutineArgumentReader();
		reader.setCatalogName(this.getCatalogName());
		reader.setSchemaName(this.getSchemaName());
		initializeChild(reader);
		reader.setObjectName(null);
		reader.setReadDbObjectPredicate((obj, metadataReader) -> true);
		var arguments = FirebirdRoutineArguments.read(connection, context, procedures, reader);
		for (Procedure procedure : procedures) {
			procedure.setDialect(this.getDialect());
			procedure.getArguments().addAll(arguments.getOrDefault(procedure.getName(), java.util.List.of()));
		}
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.db.metadata.RoutineReader#newRoutineArgumentReader()
	 */
	@Override
	protected RoutineArgumentReader<?> newRoutineArgumentReader() {
		return new FirebirdProcedureArgumentReader(this.getDialect());
	}
}
