/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.metadata;

import java.sql.Connection;
import java.sql.SQLException;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.metadata.MySqlUserReader;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlAccount;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.User;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/** Reads host-qualified users, excluding roles and all authentication fields. */
public class MariadbUserReader extends MySqlUserReader {
	public MariadbUserReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected ParametersContext defaultParametersContext(final Connection connection) {
		if (getObjectName() != null && getObjectName().isBlank())
			throw new IllegalArgumentException("MariaDB user filter must not be blank; quote anonymous user and host explicitly");
		return super.defaultParametersContext(connection);
	}

	@Override
	protected SqlNode getSqlSqlNode(final ProductVersionInfo version) {
		return getSqlNodeCache(MariadbUserReader.class).getString(version.lt(10, 0, 5) ? "usersLegacy.sql" : "users.sql");
	}

	@Override
	protected User createUser(final ExResultSet rs) throws SQLException {
		final String host = getString(rs, "Host");
		final var user = new User(MySqlAccount.name(getString(rs, "User"), host));
		user.getSpecifics().put("host", host);
		return user;
	}
}
