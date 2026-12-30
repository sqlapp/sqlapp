/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.sql;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import dev.sqlapp.data.db.dialect.mysql.util.MySqlAccount;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.User;

/** Creates TiDB native-password users from explicitly supplied runtime credentials. */
public class TiDbCreateUserFactory extends SimpleSqlFactory<User, MySqlSqlBuilder> {
	protected boolean isCreate() {
		return true;
	}

	@Override
	public List<SqlOperation> createSql(final User user) {
		final String account = MySqlAccount.sql(user.getName());
		final String name = MySqlAccount.user(user.getName());
		final String host = MySqlAccount.host(user.getName());
		if (name.indexOf('\0') >= 0 || host.indexOf('\0') >= 0) {
			throw new IllegalArgumentException("TiDB user and host must not contain NUL");
		}
		if (user.getSpecifics().get("host") != null && !host.equals(user.getSpecifics().get("host"))) {
			throw new IllegalArgumentException("TiDB user account host conflicts with specifics.host");
		}
		final var builder = createSqlBuilder();
		builder._add(isCreate() ? "CREATE USER " : "DROP USER ")._add(account);
		if (isCreate()) {
			if (user.getSpecifics().keySet().stream().anyMatch(key -> !"host".equals(key))) {
				throw new IllegalArgumentException(
						"TiDB user specifics supports only host; authentication and account options require separate explicit DDL");
			}
			if (user.isAdmin() || user.getLockedAt() != null || user.getExpiredAt() != null
					|| user.getLoginUserName() != null || user.getDefaultSchemaName() != null) {
				throw new IllegalArgumentException(
						"TiDB admin, lock, expiry, external identity and default schema settings require separate explicit user-management DDL");
			}
			final String password = user.getPassword();
			if (password == null || password.isEmpty()) {
				throw new IllegalArgumentException(
						"TiDB CREATE USER requires an explicit nonempty plaintext password via User.setPassword; metadata/XML does not supply credentials");
			}
			if (password.indexOf('\0') >= 0 || !StandardCharsets.UTF_8.newEncoder().canEncode(password)) {
				throw new IllegalArgumentException("TiDB password must be valid UTF-8 text without NUL");
			}
			// A verifier contains only ASCII hex, independent of SQL mode and connection charset.
			// Both the generated verifier and its SQL remain credentials, not metadata.
			builder._add(" IDENTIFIED WITH mysql_native_password AS '")._add(nativeVerifier(password))._add("'");
		}
		final List<SqlOperation> result = new ArrayList<>();
		addSql(result, builder, isCreate() ? SqlType.CREATE : SqlType.DROP, user);
		return result;
	}

	private static String nativeVerifier(final String password) {
		try {
			final var digest = MessageDigest.getInstance("SHA-1");
			return "*" + HexFormat.of().withUpperCase()
					.formatHex(digest.digest(digest.digest(password.getBytes(StandardCharsets.UTF_8))));
		} catch (final NoSuchAlgorithmException e) {
			throw new IllegalStateException("Required Java SHA-1 provider is unavailable", e);
		}
	}
}
