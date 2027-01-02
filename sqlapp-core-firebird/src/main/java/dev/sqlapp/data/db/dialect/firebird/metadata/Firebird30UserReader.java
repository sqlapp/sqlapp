/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.firebird.util.FirebirdUsers;
import dev.sqlapp.data.db.metadata.UserReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.User;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/**
 * The users of the server from {@code SEC$USERS}, without passwords. A user that is no
 * administrator sees only itself.
 */
public class Firebird30UserReader extends UserReader {
	protected Firebird30UserReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<User> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		Map<String, User> result = new LinkedHashMap<>();
		execute(connection, getSqlNodeCache().getString("users30.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				// One row for each authentication plugin that knows the user
				result.merge(getString(rs, "user_name"), createUser(rs), (a, b) -> {
					a.getSpecifics().merge(FirebirdUsers.PLUGINS, b.getSpecifics().get(FirebirdUsers.PLUGINS),
							(x, y) -> x + "," + y);
					return a.setAdmin(a.isAdmin() || b.isAdmin());
				});
			}
		});
		return new ArrayList<>(result.values());
	}

	private User createUser(ExResultSet rs) throws SQLException {
		User user = new User(getString(rs, "user_name")).setAdmin(rs.getInt("is_admin") == 1);
		user.setRemarks(getString(rs, "remarks"));
		setSpecifics("plugin_name", FirebirdUsers.PLUGINS, rs, user);
		setSpecifics("first_name", FirebirdUsers.FIRST_NAME, rs, user);
		setSpecifics("middle_name", FirebirdUsers.MIDDLE_NAME, rs, user);
		setSpecifics("last_name", FirebirdUsers.LAST_NAME, rs, user);
		if (rs.getInt("is_active") == 0) {
			user.getSpecifics().put(FirebirdUsers.ACTIVE, "false");
		}
		return user;
	}

	private void setSpecifics(String column, String key, ExResultSet rs, User user) throws SQLException {
		setSpecifics(key, getString(rs, column), user);
	}
}
