/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.clickhouse.ClickHouseDefaultRoles;
import dev.sqlapp.util.JsonConverter;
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
				if (rs.contains("default_database")) {
					String database = rs.getString("default_database");
					if (database != null && !database.isEmpty())
						object.setDefaultSchemaName(ClickHouseAccessDefinitions.principalName(database));
				}
				if (rs.contains("default_roles_all")) {
					String all = getString(rs, "default_roles_all");
					if (!"0".equals(all) && !"1".equals(all))
						throw new IllegalArgumentException("Unknown ClickHouse default_roles_all value");
					var converter = new JsonConverter();
					var selected = List.of(converter.fromJsonString(rs.getString("default_roles_list"), String[].class));
					var excluded = List.of(converter.fromJsonString(rs.getString("default_roles_except"), String[].class));
					boolean allGranted = all.equals("1");
					if (allGranted && !selected.isEmpty() || !allGranted && !excluded.isEmpty())
						throw new IllegalArgumentException("Inconsistent ClickHouse default-role selection");
					new ClickHouseDefaultRoles(allGranted, allGranted ? excluded : selected).setOn(object);
				}
				result.add(object);
			}
		});
		return result;
	}
}
