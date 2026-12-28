/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.UserPrivilegeReader;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlAccount;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.UserPrivilege;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.SqlParser;

/** Reads all account privilege flags and dynamic grants, without selecting credentials. */
public final class TiDbUserPrivilegeReader extends UserPrivilegeReader {
	private static final Map<String, String> SPECIAL_NAMES = Map.of(
			"show_db", "SHOW DATABASES", "grant", "GRANT OPTION", "create_tmp_table", "CREATE TEMPORARY TABLES",
			"repl_slave", "REPLICATION SLAVE", "repl_client", "REPLICATION CLIENT");

	public TiDbUserPrivilegeReader(Dialect dialect) { super(dialect); }

	@Override
	protected String nativeCaseString(Connection connection, String value) { return value; }

	@Override
	protected List<UserPrivilege> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		context = context.clone();
		context.put("accountHost", null);
		if (context.get("userName") instanceof String name && (name.startsWith("'") || name.startsWith("`"))) {
			context.put("userName", MySqlAccount.user(name));
			context.put("accountHost", MySqlAccount.host(name));
		}
		var columns = new ArrayList<String>();
		execute(connection, getSqlNodeCache().getString("userPrivilegeColumns.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String column = getString(rs, "COLUMN_NAME");
				if (!column.matches("[A-Za-z][A-Za-z0-9_]*") || !column.toLowerCase(Locale.ROOT).endsWith("_priv"))
					throw new SQLException("Unexpected TiDB privilege column name");
				columns.add(column);
			}
		});
		if (columns.isEmpty()) throw new IllegalStateException("Cannot read TiDB mysql.user privilege columns; SELECT access is required");
		// Every identifier comes from the validated catalog list above. No authentication columns are selected.
		String sql = "SELECT User, Host, `" + String.join("`, `", columns) + "` FROM mysql.user u "
				+ "WHERE 1=1 /*if isNotEmpty(userName)*/ AND u.User IN /*userName*/('%') /*end*/ "
				+ "/*if accountHost != null*/ AND u.Host=/*accountHost*/'' /*end*/ ORDER BY u.Host,u.User";
		var result = new ArrayList<UserPrivilege>();
		execute(connection, SqlParser.getInstance().parse(getDialect(), sql), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String account = MySqlAccount.name(getString(rs, "User"), getString(rs, "Host"));
				boolean grantable = "Y".equalsIgnoreCase(getString(rs, "Grant_priv"));
				for (String column : columns) {
					if (!"Y".equalsIgnoreCase(getString(rs, column))) continue;
					String name = column.substring(0, column.length() - 5).toLowerCase(Locale.ROOT);
					String privilege = SPECIAL_NAMES.getOrDefault(name, name.replace('_', ' ').toUpperCase(Locale.ROOT));
					result.add(new UserPrivilege().setCatalogName("def").setGranteeName(account).setPrivilege(privilege)
							.setGrantable(grantable && !"GRANT OPTION".equals(privilege)));
				}
			}
		});
		execute(connection, getSqlNodeCache().getString("dynamicUserPrivileges.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				result.add(new UserPrivilege().setCatalogName("def")
						.setGranteeName(MySqlAccount.name(getString(rs, "User"), getString(rs, "Host")))
						.setPrivilege(getString(rs, "PRIV")).setGrantable("Y".equalsIgnoreCase(getString(rs, "WITH_GRANT_OPTION"))));
			}
		});
		return result;
	}
}
