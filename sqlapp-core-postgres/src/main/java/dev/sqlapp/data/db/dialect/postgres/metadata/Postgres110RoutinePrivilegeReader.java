package dev.sqlapp.data.db.dialect.postgres.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/** Procedure kind is available from PostgreSQL 11. */
public class Postgres110RoutinePrivilegeReader extends PostgresRoutinePrivilegeReader {
	protected Postgres110RoutinePrivilegeReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected SqlNode getSqlSqlNode(ProductVersionInfo version) {
		return getSqlNodeCache().getString("routinePrivileges110.sql");
	}
}
