/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * Object privileges of PostgreSQL 9.3 and later, from the access control lists
 * of the catalog. Unlike information_schema they show the privileges of every
 * role and of every kind of object, including the default privileges of an
 * object that never had a GRANT or REVOKE. Objects of the system schemas are
 * read only when their schema is asked for.
 */
public class Postgres93ObjectPrivilegeReader extends PostgresObjectPrivilegeReader {

	protected Postgres93ObjectPrivilegeReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("objectPrivileges93.sql");
	}
}
