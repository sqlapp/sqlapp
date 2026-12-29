/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.ColumnPrivilegeReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ColumnPrivilege;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/** Explicit column grants and their table-wide grant option in one batch. */
public class MariadbColumnPrivilegeReader extends ColumnPrivilegeReader {
	public MariadbColumnPrivilegeReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected ParametersContext defaultParametersContext(final Connection connection) {
		MariadbPrivilegeRows.filter(getSchemaName(), "schema");
		MariadbPrivilegeRows.filter(getTableName(), "table");
		MariadbPrivilegeRows.filter(getColumnName(), "column");
		final var context = super.defaultParametersContext(connection);
		context.put("schemaName", getSchemaName());
		context.put("tableName", getTableName());
		context.put("columnName", getColumnName());
		return context;
	}

	@Override
	protected List<ColumnPrivilege> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo version) {
		final List<ColumnPrivilege> result = new ArrayList<>();
		final String query = version.lt(10, 0, 5) ? "columnPrivilegesLegacy.sql" : "columnPrivileges.sql";
		execute(connection, getSqlNodeCache(MariadbColumnPrivilegeReader.class).getString(query), context,
				new ResultSetNextHandler() {
					@Override public void handleResultSetNext(final ExResultSet rs) throws SQLException {
						result.addAll(createPrivileges(rs));
					}
				});
		return result;
	}

	protected List<ColumnPrivilege> createPrivileges(final ExResultSet rs) throws SQLException {
		final var privileges = MariadbPrivilegeRows.privileges(getString(rs, "Column_priv"), MariadbPrivilegeRows.COLUMN);
		final boolean grantable = MariadbPrivilegeRows.privileges(getString(rs, "Table_priv"), MariadbPrivilegeRows.TABLE)
				.contains("GRANT");
		final var grantee = MariadbPrivilegeRows.grantee(rs);
		final List<ColumnPrivilege> result = new ArrayList<>();
		for (final String privilege : privileges) {
			final var obj = new ColumnPrivilege();
			obj.setCatalogName("def");
			obj.setSchemaName(getString(rs, "Db"));
			obj.setObjectName(getString(rs, "Table_name"));
			obj.setColumnName(getString(rs, "Column_name"));
			obj.setGrantee(grantee);
			if (grantee instanceof Role)
				obj.getSpecifics().put("GRANTEE_KIND", "ROLE");
			obj.setPrivilege(privilege);
			obj.setGrantable(grantable);
			result.add(obj);
		}
		return result;
	}
}
