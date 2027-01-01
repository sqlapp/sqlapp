/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.metadata;

import java.sql.SQLException;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.User;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/** Authentication classification was added to sys.database_principals in 2012. */
public class SqlServer2012UserReader extends SqlServer2005UserReader {
	protected SqlServer2012UserReader(Dialect dialect) { super(dialect); }

	@Override
	protected SqlNode getSqlSqlNode(ProductVersionInfo version) {
		return getSqlNodeCache().getString("users2012.sql");
	}

	@Override
	protected User createUser(ExResultSet rs) throws SQLException {
		final User user = super.createUser(rs);
		setSpecifics(rs, "authentication_type_desc", "authentication_type", user);
		return user;
	}
}
