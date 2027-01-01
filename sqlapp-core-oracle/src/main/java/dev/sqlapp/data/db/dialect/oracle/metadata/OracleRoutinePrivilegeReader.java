package dev.sqlapp.data.db.dialect.oracle.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.RoutinePrivilegeReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.RoutinePrivilege;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/**
 * Object-level grants on standalone routines and packages, read in one query on
 * Oracle 10g+. All grants are read when DBA_TAB_PRIVS is accessible; otherwise
 * only those visible in ALL_TAB_PRIVS.
 */
public class OracleRoutinePrivilegeReader extends RoutinePrivilegeReader {

	protected OracleRoutinePrivilegeReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<RoutinePrivilege> doGetAll(Connection connection, ParametersContext context,
			ProductVersionInfo version) {
		List<RoutinePrivilege> result = new ArrayList<>();
		String sql = isDba(connection) ? "dbaRoutinePrivileges.sql" : "routinePrivileges.sql";
		execute(connection, getSqlNodeCache().getString(sql), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				result.add(createPrivilege(rs));
			}
		});
		return result;
	}

	protected boolean isDba(Connection connection) {
		return OracleMetadataUtils.hasSelectPrivilege(connection, getDialect(), "SYS", "DBA_TAB_PRIVS");
	}

	protected RoutinePrivilege createPrivilege(ExResultSet rs) throws SQLException {
		RoutinePrivilege privilege = new RoutinePrivilege();
		privilege.setHierarchy(false);
		privilege.setSchemaName(getString(rs, "TABLE_SCHEMA"));
		privilege.setObjectName(getString(rs, TABLE_NAME));
		privilege.setGrantorName(getString(rs, GRANTOR));
		privilege.setGranteeName(getString(rs, GRANTEE));
		privilege.setPrivilege(getString(rs, PRIVILEGE_TYPE));
		privilege.setGrantable("YES".equals(getString(rs, "GRANTABLE")));
		return privilege;
	}
}
