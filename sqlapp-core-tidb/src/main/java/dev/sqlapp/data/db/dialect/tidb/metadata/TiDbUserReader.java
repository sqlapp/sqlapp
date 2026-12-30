/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.metadata.MySqlUserReader;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlAccount;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.User;
import dev.sqlapp.jdbc.ExResultSet;

/** Preserves both the user and host portions of TiDB account identities. */
public final class TiDbUserReader extends MySqlUserReader {
	public TiDbUserReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected ParametersContext defaultParametersContext(final Connection connection) {
		if (getObjectName() != null && getObjectName().isBlank()) {
			throw new IllegalArgumentException(
					"TiDB user filter must not be blank; quote user and host explicitly");
		}
		return super.defaultParametersContext(connection);
	}

	@Override
	protected User createUser(ExResultSet rs) throws SQLException {
		var obj = super.createUser(rs);
		obj.setName(MySqlAccount.name(getString(rs, "User"), getString(rs, "Host")));
		return obj;
	}
}
