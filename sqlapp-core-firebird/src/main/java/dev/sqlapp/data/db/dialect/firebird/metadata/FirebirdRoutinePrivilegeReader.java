/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.firebird.util.FirebirdPrivilege;
import dev.sqlapp.data.db.metadata.RoutinePrivilegeReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.RoutinePrivilege;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/** Reads Firebird RoutinePrivilege metadata in one catalog query. */
public class FirebirdRoutinePrivilegeReader extends RoutinePrivilegeReader {
	protected FirebirdRoutinePrivilegeReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<RoutinePrivilege> doGetAll(Connection connection, ParametersContext context,
			ProductVersionInfo version) {
		List<RoutinePrivilege> result = new ArrayList<>();
		execute(connection, getSqlSqlNode(version), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				result.add(createObject(rs));
			}
		});
		return result;
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo version) {
		return getSqlNodeCache().getString("routinePrivileges.sql");
	}

	protected RoutinePrivilege createObject(ExResultSet rs) throws SQLException {
		RoutinePrivilege obj = new RoutinePrivilege();
		obj.setHierarchy(false);
		obj.setObjectName(getString(rs, "object_name"));
		obj.setPrivilege(FirebirdUtils.getPrivilege(getString(rs, "privilege_type")));
		obj.setGranteeName(
				FirebirdPrivilege.granteeName(getString(rs, "grantee"), rs.getInt("grantee_type"), getDialect()));
		obj.setGrantorName(getString(rs, "grantor"));
		obj.setGrantable(rs.getInt("is_grantable") == 1);
		obj.getSpecifics().put(FirebirdPrivilege.OBJECT_TYPE, FirebirdPrivilege.objectType(rs.getInt("object_type")));
		obj.getSpecifics().put(FirebirdPrivilege.GRANTEE_TYPE,
				FirebirdPrivilege.granteeType(rs.getInt("grantee_type")));
		return obj;
	}
}
