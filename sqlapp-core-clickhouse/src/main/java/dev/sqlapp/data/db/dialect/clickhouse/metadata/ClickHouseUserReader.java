/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.UserReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.User;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/** Reads node-local access entities without exposing authentication secrets. */
public class ClickHouseUserReader extends UserReader {
	protected ClickHouseUserReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<User> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		List<User> result = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("users.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				var object = new User(ClickHouseAccessDefinitions.principalName(rs.getString("name")));
				object.setId(getString(rs, "id"));
				object.getSpecifics().put("clickhouse.storage", getString(rs, "storage"));
				result.add(object);
			}
		});
		return result;
	}
}
