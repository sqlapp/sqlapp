/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.dialect.firebird.util.FirebirdSqlBuilder;
import dev.sqlapp.data.db.dialect.firebird.util.FirebirdUsers;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.User;

/** {@code CREATE USER} and its comment, once for each authentication plugin. */
public class Firebird30CreateUserFactory extends SimpleSqlFactory<User, FirebirdSqlBuilder> {
	private static final Map<String, String> NAMES = Map.of(FirebirdUsers.FIRST_NAME, "FIRSTNAME",
			FirebirdUsers.MIDDLE_NAME, "MIDDLENAME", FirebirdUsers.LAST_NAME, "LASTNAME");

	@Override
	public List<SqlOperation> createSql(User user) {
		name(user);
		if (user.getPassword() == null || user.getPassword().isEmpty()) {
			throw new IllegalArgumentException(
					"Firebird CREATE USER requires a password; set it with User.setPassword: " + user.getName());
		}
		if (user.getLockedAt() != null || user.getExpiredAt() != null || user.getDefaultSchemaName() != null) {
			throw new IllegalArgumentException("Firebird users have no default schema, lock time or expiry; use "
					+ FirebirdUsers.ACTIVE + "=false for an inactive user: " + user.getName());
		}
		List<SqlOperation> result = new ArrayList<>();
		for (String plugin : plugins(user)) {
			FirebirdSqlBuilder builder = createSqlBuilder();
			builder.setForceQuoteNames(true);
			builder._add("CREATE USER ").name(user.getName())._add(" PASSWORD ").sqlChar(user.getPassword());
			NAMES.entrySet().stream().sorted(Map.Entry.comparingByValue()).forEach(entry -> {
				String value = user.getSpecifics().get(entry.getKey());
				if (value != null && !value.isEmpty()) {
					builder._add(" ")._add(entry.getValue())._add(" ").sqlChar(value);
				}
			});
			if ("false".equalsIgnoreCase(user.getSpecifics().get(FirebirdUsers.ACTIVE))) {
				builder._add(" INACTIVE");
			}
			using(builder, plugin);
			if (user.isAdmin()) {
				builder._add(" GRANT ADMIN ROLE");
			}
			addSql(result, builder, SqlType.CREATE, user);
			if (user.getRemarks() != null && !user.getRemarks().isEmpty()) {
				FirebirdSqlBuilder comment = createSqlBuilder();
				comment.setForceQuoteNames(true);
				comment._add("COMMENT ON USER ").name(user.getName());
				using(comment, plugin);
				comment._add(" IS ").sqlChar(user.getRemarks());
				addSql(result, comment, SqlType.SET_COMMENT, user);
			}
		}
		return result;
	}

	static void name(User user) {
		if (user.getName() == null || user.getName().isBlank()) {
			throw new IllegalArgumentException("A Firebird user requires a name.");
		}
	}

	/** @return the plugins, or one empty name for the default plugin of the server */
	static List<String> plugins(User user) {
		String plugins = user.getSpecifics().get(FirebirdUsers.PLUGINS);
		return plugins == null || plugins.isBlank() ? List.of("") : List.of(plugins.strip().split("\\s*,\\s*"));
	}

	static void using(FirebirdSqlBuilder builder, String plugin) {
		if (!plugin.isEmpty()) {
			if (!plugin.matches("[A-Za-z][A-Za-z0-9_$]*")) {
				throw new IllegalArgumentException("Invalid Firebird authentication plugin: " + plugin);
			}
			builder._add(" USING PLUGIN ")._add(plugin);
		}
	}
}
