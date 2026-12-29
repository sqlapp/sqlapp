/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.metadata.MySqlRoutinePrivilegeReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.RoutinePrivilege;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/** Explicit FUNCTION/PROCEDURE grants in one batch, preserving users and roles. */
public class MariadbRoutinePrivilegeReader extends MySqlRoutinePrivilegeReader {
	public MariadbRoutinePrivilegeReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<RoutinePrivilege> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo version) {
		final List<RoutinePrivilege> result = new ArrayList<>();
		// Roles and mysql.user.is_role were introduced in 10.0.5.
		final String query = version.lt(10, 0, 5) ? "routinePrivilegesLegacy.sql" : "routinePrivileges.sql";
		execute(connection, getSqlNodeCache(MariadbRoutinePrivilegeReader.class).getString(query), context,
				new ResultSetNextHandler() {
					@Override
					public void handleResultSetNext(final ExResultSet rs) throws SQLException {
						result.addAll(createPrivileges(rs));
					}
				});
		return result;
	}

	@Override
	protected List<RoutinePrivilege> createPrivileges(final ExResultSet rs) throws SQLException {
		final String kind = getString(rs, "Routine_type");
		if (!"FUNCTION".equalsIgnoreCase(kind) && !"PROCEDURE".equalsIgnoreCase(kind))
			throw new IllegalArgumentException("MariaDB routine privilege reader supports FUNCTION and PROCEDURE, not " + kind);
		final String role = getString(rs, "is_role");
		if (!"Y".equals(role) && !"N".equals(role))
			throw new IllegalArgumentException("Cannot resolve MariaDB routine privilege grantee as a user or role");
		final var privileges = super.createPrivileges(rs);
		if ("Y".equals(role)) {
			final String name = getString(rs, "User");
			if (name == null || name.isBlank() || !"".equals(getString(rs, "Host")))
				throw new IllegalArgumentException("MariaDB routine role grant requires a role name and an empty host");
			for (final var privilege : privileges) {
				privilege.setGrantee(new Role(name));
				privilege.getSpecifics().put("GRANTEE_KIND", "ROLE");
			}
		}
		return privileges;
	}
}
