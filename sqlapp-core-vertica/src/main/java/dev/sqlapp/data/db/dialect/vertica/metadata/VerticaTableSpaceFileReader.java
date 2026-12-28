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
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.TableSpaceFile;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/** Reads the node paths that comprise a labeled Vertica storage location. */
public class VerticaTableSpaceFileReader extends TableSpaceFileReader {

	protected VerticaTableSpaceFileReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<TableSpaceFile> doGetAll(Connection connection, ParametersContext context,
			ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlNodeCache().getString("tableSpaceFiles.sql");
		List<TableSpaceFile> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				result.add(createFile(rs));
			}
		});
		return result;
	}

	protected TableSpaceFile createFile(ExResultSet rs) throws SQLException {
		TableSpaceFile file = new TableSpaceFile(getString(rs, "LOCATION_ID"), getString(rs, "LOCATION_PATH"));
		file.setTableSpaceName(getString(rs, "LOCATION_LABEL"));
		setSpecifics(rs, "NODE_NAME", file);
		setSpecifics(rs, "LOCATION_USAGE", file);
		return file;
	}
}
