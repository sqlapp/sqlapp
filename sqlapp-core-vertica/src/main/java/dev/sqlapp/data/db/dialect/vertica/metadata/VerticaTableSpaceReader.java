/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-virtica.
 */
package dev.sqlapp.data.db.dialect.vertica.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.TableSpaceFileReader;
import dev.sqlapp.data.db.metadata.TableSpaceReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.TableSpace;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/** Reads labeled Vertica storage locations as logical table spaces. */
public class VerticaTableSpaceReader extends TableSpaceReader {

	protected VerticaTableSpaceReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<TableSpace> doGetAll(Connection connection, ParametersContext context,
			ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlNodeCache().getString("tableSpaces.sql");
		List<TableSpace> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				result.add(new TableSpace(getString(rs, "LOCATION_LABEL")));
			}
		});
		return result;
	}

	@Override
	protected TableSpaceFileReader newTableSpaceFileReader() {
		return new VerticaTableSpaceFileReader(this.getDialect());
	}
}
