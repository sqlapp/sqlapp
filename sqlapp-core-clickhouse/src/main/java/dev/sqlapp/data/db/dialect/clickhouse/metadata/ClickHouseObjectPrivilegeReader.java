/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;
import java.util.Set;
import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseAccessObjects;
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
		Set<String> incomplete = new HashSet<>();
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
					if (rs.contains(optional)) {
						String value = getString(rs, optional);
						if (value != null && !value.isEmpty()) privilege.getSpecifics().put("clickhouse." + optional, value);
					}
				privilege.setGrantable("1".equals(getString(rs, "grant_option")));
				privilege.setState("1".equals(getString(rs, "is_partial_revoke")) ? PrivilegeState.Revoke : PrivilegeState.Grant);
				privilege.getSpecifics().put("clickhouse.database_wildcard", privilege.getSchemaName() == null ? "1" : "0");
				privilege.getSpecifics().put("clickhouse.table_wildcard", privilege.getObjectName() == null ? "1" : "0");
				if (ClickHouseAccessObjects.supports(privilege.getPrivilege())) {
					if (rs.contains("access_object"))
						ClickHouseAccessObjects.setTarget(privilege, rs.getString("access_object"));
					else incomplete.add(privilege.getGranteeName());
				}
				result.add(privilege);
			}
		});
		if (!incomplete.isEmpty() || result.stream().anyMatch(p -> !p.getSpecifics().containsKey("clickhouse.is_wildcard"))) {
			var details = ClickHouseGrantScopes.read(connection, getDialect(), result.stream().map(p -> p.getGranteeName()).toList());
			var prefixes = details.prefixes();
			Set<List<String>> recovered = new HashSet<>();
			for (var privilege : details.accessObjects())
				recovered.add(List.of(privilege.getGranteeName(), privilege.getPrivilege()));
			for (var old : result) {
				if (incomplete.contains(old.getGranteeName()) && ClickHouseAccessObjects.supports(old.getPrivilege())
						&& !recovered.contains(List.of(old.getGranteeName(), old.getPrivilege())))
					throw new IllegalStateException("SHOW GRANTS did not retain a ClickHouse access-object privilege");
			}
			result.removeIf(p -> incomplete.contains(p.getGranteeName()) && ClickHouseAccessObjects.supports(p.getPrivilege()));
			result.addAll(details.accessObjects().stream().filter(p -> incomplete.contains(p.getGranteeName())).toList());
			for (var privilege : result)
				privilege.getSpecifics().put("clickhouse.is_wildcard", prefixes.contains(new ClickHouseGrantScopes.Scope(
						privilege.getGranteeName(), privilege.getSchemaName(), privilege.getObjectName())) ? "1" : "0");
		}
		result.sort(java.util.Comparator.comparing(p -> p.getState() == PrivilegeState.Revoke));
		Object filter = context.get("objectName");
		if (filter != null)
			result.removeIf(p -> !matches(filter, p.getObjectName()));
		return result;
	}
	private static boolean matches(Object filter, String name) {
		if (filter instanceof java.util.Collection<?> names) return names.contains(name);
		if (filter instanceof Object[] names) return java.util.Arrays.asList(names).contains(name);
		return filter.equals(name);
	}
}
