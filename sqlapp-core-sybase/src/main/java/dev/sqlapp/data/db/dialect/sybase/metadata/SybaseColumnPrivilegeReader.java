/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.ColumnPrivilegeReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ColumnPrivilege;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/** Reads the column permissions of {@code sysprotects} in an order that can be replayed. */
public class SybaseColumnPrivilegeReader extends ColumnPrivilegeReader {

	protected SybaseColumnPrivilegeReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected ParametersContext defaultParametersContext(final Connection connection) {
		final ParametersContext context = super.defaultParametersContext(connection);
		context.put("schemaName", nativeCaseString(connection, getSchemaName()));
		return context;
	}

	@Override
	protected List<ColumnPrivilege> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo version) {
		final List<ColumnPrivilege> result = list();
		final var node = getSqlNodeCache().getString(SybasePrivileges.hasPredicates(version) ? "columnPrivileges16.sql" : "columnPrivileges.sql");
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				final var privilege = new ColumnPrivilege();
				privilege.setCatalogName(getString(rs, CATALOG_NAME));
				privilege.setSchemaName(getString(rs, SCHEMA_NAME));
				privilege.setObjectName(getString(rs, OBJECT_NAME));
				privilege.setColumnName(getString(rs, COLUMN_NAME));
				privilege.setPrivilege(SybasePrivileges.name(rs));
				privilege.setState(SybasePrivileges.state(rs));
				privilege.setGrantable(SybasePrivileges.grantable(rs));
				privilege.setGranteeName(getString(rs, GRANTEE));
				privilege.setGrantorName(getString(rs, GRANTOR));
				if (SybasePrivileges.hasPredicates(version)) {
					setSpecifics(rs, "predicate_name", "PREDICATE", privilege);
				}
				result.add(privilege);
			}
		});
		return result;
	}
}
