/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.ColumnPrivilegeReader;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlAccount;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ColumnPrivilege;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/** Reads the actual privilege table in one query; TiDB's compatibility view can be empty. */
public final class TiDbColumnPrivilegeReader extends ColumnPrivilegeReader {
	public TiDbColumnPrivilegeReader(Dialect dialect) { super(dialect); }

	@Override
	protected List<ColumnPrivilege> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		var result = new ArrayList<ColumnPrivilege>();
		execute(connection, getSqlNodeCache().getString("columnPrivileges.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String privileges = getString(rs, "Column_priv");
				boolean grantable = "YES".equals(getString(rs, "IS_GRANTABLE"));
				for (String privilege : privileges.split(",")) {
					if (privilege.isBlank()) continue;
					String normalized = "Grant".equalsIgnoreCase(privilege) ? "GRANT OPTION" : privilege.toUpperCase(Locale.ROOT);
					result.add(new ColumnPrivilege().setCatalogName("def").setSchemaName(getString(rs, "Db"))
							.setObjectName(getString(rs, "Table_name"))
						.setColumnName(getString(rs, "Column_name"))
							.setGranteeName(MySqlAccount.name(getString(rs, "User"), getString(rs, "Host")))
							.setPrivilege(normalized).setGrantable(grantable && !"GRANT OPTION".equals(normalized)));
				}
			}
		});
		return result;
	}
}
