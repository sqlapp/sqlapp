/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.ObjectPrivilegeReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/** Explicit table/view grants from mysql.tables_priv in one batch. */
public class MariadbObjectPrivilegeReader extends ObjectPrivilegeReader {
	public MariadbObjectPrivilegeReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected ParametersContext defaultParametersContext(final Connection connection) {
		MariadbPrivilegeRows.filter(getSchemaName(), "schema");
		MariadbPrivilegeRows.filter(getObjectName(), "object");
		final var context = super.defaultParametersContext(connection);
		context.put("schemaName", getSchemaName());
		context.put("objectName", getObjectName());
		return context;
	}

	@Override
	protected List<ObjectPrivilege> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo version) {
		final List<ObjectPrivilege> result = new ArrayList<>();
		final String query = version.lt(10, 0, 5) ? "objectPrivilegesLegacy.sql" : "objectPrivileges.sql";
		execute(connection, getSqlNodeCache(MariadbObjectPrivilegeReader.class).getString(query), context,
				new ResultSetNextHandler() {
					@Override public void handleResultSetNext(final ExResultSet rs) throws SQLException {
						result.addAll(createPrivileges(rs));
					}
				});
		return result;
	}

	protected List<ObjectPrivilege> createPrivileges(final ExResultSet rs) throws SQLException {
		final var privileges = MariadbPrivilegeRows.privileges(getString(rs, "Table_priv"), MariadbPrivilegeRows.TABLE);
		final var grantee = MariadbPrivilegeRows.grantee(rs);
		final List<ObjectPrivilege> result = new ArrayList<>();
		for (final String privilege : privileges) {
			if ("GRANT".equals(privilege) && privileges.size() > 1)
				continue;
			final var obj = new ObjectPrivilege();
			obj.setCatalogName("def");
			obj.setSchemaName(getString(rs, "Db"));
			obj.setObjectName(getString(rs, "Table_name"));
			obj.setHierarchy(false);
			obj.setGrantee(grantee);
			if (grantee instanceof Role)
				obj.getSpecifics().put("GRANTEE_KIND", "ROLE");
			// The packed catalog enum retains its historical name; executable SQL uses DELETE HISTORY.
			obj.setPrivilege(switch (privilege) {
			case "GRANT" -> "GRANT OPTION";
			case "DELETE VERSIONING ROWS" -> "DELETE HISTORY";
			default -> privilege;
			});
			obj.setGrantable(!"GRANT".equals(privilege) && privileges.contains("GRANT"));
			result.add(obj);
		}
		return result;
	}
}
