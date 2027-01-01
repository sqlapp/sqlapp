/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/** The memory-optimized catalog flag exists from SQL Server 2014. */
public class SqlServer2014TypeReader extends SqlServer2008TypeReader {
	protected SqlServer2014TypeReader(Dialect dialect) { super(dialect); }
	@Override protected SqlNode getSqlSqlNode(ProductVersionInfo version) {
		return getSqlNodeCache().getString("types2014.sql");
	}
}
