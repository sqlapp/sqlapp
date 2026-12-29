/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.metadata;

import java.sql.SQLException;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

import dev.sqlapp.data.db.dialect.mysql.util.MySqlAccount;
import dev.sqlapp.data.schemas.Principal;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.User;
import dev.sqlapp.jdbc.ExResultSet;

/** Native privilege sets and unambiguous account/role identities. */
final class MariadbPrivilegeRows {
	static final Set<String> TABLE = Set.of("ALTER", "CREATE", "CREATE VIEW", "DELETE", "DROP", "GRANT", "INDEX",
			"INSERT", "REFERENCES", "SELECT", "SHOW VIEW", "TRIGGER", "UPDATE", "DELETE VERSIONING ROWS", "DELETE HISTORY");
	static final Set<String> COLUMN = Set.of("INSERT", "REFERENCES", "SELECT", "UPDATE");

	private MariadbPrivilegeRows() {
	}

	static Set<String> privileges(final String raw, final Set<String> allowed) {
		if (raw == null)
			throw new IllegalArgumentException("MariaDB privilege set is unavailable");
		final Set<String> result = new LinkedHashSet<>();
		if (raw.isEmpty())
			return result;
		for (final String part : raw.split(",", -1)) {
			final String value = part.trim().toUpperCase(Locale.ROOT).replaceAll("\\s+", " ");
			if (!allowed.contains(value))
				throw new IllegalArgumentException("Unsupported MariaDB privilege for this scope: " + value);
			result.add(value);
		}
		return result;
	}

	static Principal<?> grantee(final ExResultSet rs) throws SQLException {
		final String kind = rs.getString("is_role");
		final String user = rs.getString("User");
		final String host = rs.getString("Host");
		if ("Y".equals(kind)) {
			if (user == null || user.isBlank() || !"".equals(host))
				throw new IllegalArgumentException("MariaDB privilege role requires a name and empty host");
			return new Role(user);
		}
		if (!"N".equals(kind))
			throw new IllegalArgumentException("Cannot resolve MariaDB privilege grantee as user or role");
		return new User(MySqlAccount.name(user, host));
	}

	static void filter(final String value, final String field) {
		if (value != null && value.isBlank())
			throw new IllegalArgumentException("MariaDB privilege " + field + " filter must not be blank");
	}
}
