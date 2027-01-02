/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.RoutinePrivilegeReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.RoutinePrivilege;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/** Reads the grants on functions and procedures, whose specific name is the signature. */
public class VerticaRoutinePrivilegeReader extends RoutinePrivilegeReader {
	protected VerticaRoutinePrivilegeReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<RoutinePrivilege> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<RoutinePrivilege> result = list();
		execute(connection, getSqlNodeCache().getString("routinePrivileges.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				for (var granted : VerticaGrantedPrivileges.parse(getString(rs, "privileges_description"))) {
					final var privilege = new RoutinePrivilege();
					privilege.setCatalogName(getString(rs, CATALOG_NAME));
					privilege.setSchemaName(getString(rs, SCHEMA_NAME));
					privilege.setObjectName(getString(rs, OBJECT_NAME));
					final String type = getString(rs, "procedure_type");
					if (type != null) {
						final String arguments = getString(rs, "procedure_argument_types");
						privilege.setSpecificName(
								privilege.getObjectName() + "(" + (arguments == null ? "" : arguments.trim()) + ")");
						privilege.getSpecifics().put("PROCEDURE_TYPE", type);
					}
					privilege.setPrivilege(granted.privilege());
					privilege.setGrantable(granted.grantable());
					privilege.setGrantorName(getString(rs, GRANTOR));
					privilege.setGranteeName(getString(rs, GRANTEE));
					result.add(privilege);
				}
			}
		});
		return result;
	}
}
