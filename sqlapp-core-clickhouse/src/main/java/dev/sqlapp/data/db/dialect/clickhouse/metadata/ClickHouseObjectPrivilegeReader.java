/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.ObjectPrivilegeReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.PrivilegeState;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/** Explicit grants and partial revocations, never expanded effective privileges. */
public class ClickHouseObjectPrivilegeReader extends ObjectPrivilegeReader {
	protected ClickHouseObjectPrivilegeReader(final Dialect dialect) { super(dialect); }

	@Override
	protected ParametersContext defaultParametersContext(Connection connection) {
		var context = super.defaultParametersContext(connection);
		context.put("schemaName", nativeCaseString(connection, getSchemaName()));
		return context;
	}

	@Override
	protected List<ObjectPrivilege> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		List<ObjectPrivilege> result = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("objectPrivileges.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				var privilege = new ObjectPrivilege();
				privilege.setHierarchy(false);
				privilege.setSchemaName(rs.getString("database"));
				privilege.setObjectName(rs.getString("table"));
				privilege.setGranteeName(ClickHouseAccessDefinitions.principalName(rs.getString("grantee")));
				privilege.setPrivilege(getString(rs, "access_type"));
				for (String optional : List.of("is_wildcard", "access_object", "is_obsolete"))
					if (rs.contains(optional))
						privilege.getSpecifics().put("clickhouse." + optional, getString(rs, optional));
				privilege.setGrantable("1".equals(getString(rs, "grant_option")));
				privilege.setState("1".equals(getString(rs, "is_partial_revoke")) ? PrivilegeState.Revoke : PrivilegeState.Grant);
				privilege.getSpecifics().put("clickhouse.database_wildcard", privilege.getSchemaName() == null ? "1" : "0");
				privilege.getSpecifics().put("clickhouse.table_wildcard", privilege.getObjectName() == null ? "1" : "0");
				result.add(privilege);
			}
		});
		if (result.stream().anyMatch(p -> !p.getSpecifics().containsKey("clickhouse.is_wildcard"))) {
			var prefixes = ClickHouseGrantScopes.prefixes(connection, getDialect(), result.stream().map(p -> p.getGranteeName()).toList());
			for (var privilege : result)
				privilege.getSpecifics().put("clickhouse.is_wildcard", prefixes.contains(new ClickHouseGrantScopes.Scope(
						privilege.getGranteeName(), privilege.getSchemaName(), privilege.getObjectName())) ? "1" : "0");
		}
		return result;
	}
}
