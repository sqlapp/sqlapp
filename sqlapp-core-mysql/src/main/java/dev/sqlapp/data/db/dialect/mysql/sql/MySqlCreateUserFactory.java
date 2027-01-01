/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.sql;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import dev.sqlapp.data.db.dialect.mysql.util.MySqlAccount;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.User;

/** Creates users using the server's default authentication plugin. SQL contains credentials. */
public class MySqlCreateUserFactory extends SimpleSqlFactory<User, MySqlSqlBuilder> {

	/** Session SQL mode for offline generation of mode-sensitive password literals. */
	public static final String SQL_MODE = "mysql_sql_mode";

	protected boolean isCreate() {
		return true;
	}

	@Override
	public List<SqlOperation> createSql(final User user) {
		final String account = MySqlAccount.sql(user.getName());
		final String name = MySqlAccount.user(user.getName());
		final String host = MySqlAccount.host(user.getName());
		if (name.indexOf('\0') >= 0 || host.indexOf('\0') >= 0
				|| !StandardCharsets.UTF_8.newEncoder().canEncode(name)
				|| !StandardCharsets.UTF_8.newEncoder().canEncode(host)) {
			throw new IllegalArgumentException("MySQL user and host must be valid UTF-8 text without NUL");
		}
		if (user.getSpecifics().get("host") != null && !host.equals(user.getSpecifics().get("host"))) {
			throw new IllegalArgumentException("MySQL user account host conflicts with specifics.host");
		}
		final var builder = createSqlBuilder();
		builder._add(isCreate() ? "CREATE USER " : "DROP USER ")._add(account);
		if (isCreate()) {
			if (user.getSpecifics().keySet().stream().anyMatch(key -> !"host".equals(key) && !SQL_MODE.equals(key))) {
				throw new IllegalArgumentException("MySQL user specifics supports only host and mysql_sql_mode; other account options require separate explicit DDL");
			}
			if (user.isAdmin() || user.getLockedAt() != null || user.getExpiredAt() != null
					|| user.getLoginUserName() != null || user.getDefaultSchemaName() != null) {
				throw new IllegalArgumentException("MySQL admin, lock, expiry, external identity and default schema settings require separate explicit user-management DDL");
			}
			final String password = user.getPassword();
			if (password == null || password.isEmpty()) {
				throw new IllegalArgumentException("MySQL CREATE USER requires an explicit nonempty plaintext password via User.setPassword; metadata/XML does not supply credentials");
			}
			if (password.indexOf('\0') >= 0 || !StandardCharsets.UTF_8.newEncoder().canEncode(password)) {
				throw new IllegalArgumentException("MySQL password must be valid UTF-8 text without NUL");
			}
			final String mode = user.getSpecifics().get(SQL_MODE);
			if (password.indexOf('\\') >= 0 && mode == null) {
				throw new IllegalArgumentException("MySQL passwords containing backslashes require specifics.mysql_sql_mode; use MySqlUsers.create(connection, user) to resolve it automatically");
			}
			final boolean noBackslashEscapes = mode != null && Arrays.stream(mode.split(","))
					.anyMatch(value -> "NO_BACKSLASH_ESCAPES".equalsIgnoreCase(value.trim()));
			final String escaped = (noBackslashEscapes ? password : password.replace("\\", "\\\\")).replace("'", "''");
			builder._add(" IDENTIFIED BY '")._add(escaped)._add("'");
		}
		final List<SqlOperation> result = new ArrayList<>();
		addSql(result, builder, isCreate() ? SqlType.CREATE : SqlType.DROP, user);
		return result;
	}
}
