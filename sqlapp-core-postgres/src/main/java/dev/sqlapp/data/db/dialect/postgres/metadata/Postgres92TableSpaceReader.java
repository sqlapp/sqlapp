/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.metadata;

import java.sql.SQLException;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.sql.PostgresCreateTableSpaceFactory;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.TableSpace;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/** Tablespaces of PostgreSQL 9.2 and later, with their location and options. */
public class Postgres92TableSpaceReader extends PostgresTableSpaceReader {

	protected Postgres92TableSpaceReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("tableSpaces92.sql");
	}

	@Override
	protected String getLocation(ExResultSet rs) throws SQLException {
		return getString(rs, "location");
	}

	@Override
	protected TableSpace createTableSpace(ExResultSet rs) throws SQLException {
		TableSpace tableSpace = super.createTableSpace(rs);
		String options = getString(rs, "spcoptions");
		if (options != null) {
			tableSpace.getSpecifics().put(PostgresCreateTableSpaceFactory.OPTIONS_KEY, options);
		}
		return tableSpace;
	}
}
