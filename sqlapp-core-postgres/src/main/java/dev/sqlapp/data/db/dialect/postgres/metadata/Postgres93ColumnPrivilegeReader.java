/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * Column privileges of PostgreSQL 9.3 and later, from the access control lists
 * of the columns. Unlike information_schema they do not repeat the privileges
 * of a table for each of its columns.
 */
public class Postgres93ColumnPrivilegeReader extends PostgresColumnPrivilegeReader {

	protected Postgres93ColumnPrivilegeReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("columnPrivileges93.sql");
	}
}
