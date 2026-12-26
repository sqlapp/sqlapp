/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.ObjectPrivilegeReader;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlAccount;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/** Reads the actual privilege table in one query; TiDB's compatibility view can be empty. */
public final class TiDbObjectPrivilegeReader extends ObjectPrivilegeReader {
	public TiDbObjectPrivilegeReader(Dialect dialect) { super(dialect); }

	@Override
	protected List<ObjectPrivilege> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		var result = new ArrayList<ObjectPrivilege>();
		execute(connection, getSqlNodeCache().getString("objectPrivileges.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String privileges = getString(rs, "Table_priv");
				boolean grantable = "YES".equals(getString(rs, "IS_GRANTABLE"));
				for (String privilege : privileges.split(",")) {
					if (privilege.isBlank()) continue;
					String normalized = "Grant".equalsIgnoreCase(privilege) ? "GRANT OPTION" : privilege.toUpperCase(Locale.ROOT);
					result.add(new ObjectPrivilege().setCatalogName("def").setSchemaName(getString(rs, "Db"))
							.setObjectName(getString(rs, "Table_name"))
							.setGranteeName(MySqlAccount.name(getString(rs, "User"), getString(rs, "Host")))
							.setPrivilege(normalized).setGrantable(grantable && !"GRANT OPTION".equals(normalized)));
				}
			}
		});
		return result;
	}
}
