/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import java.util.Locale;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.Postgres96;
import dev.sqlapp.data.schemas.PrivilegeState;

/** Shared checks and quoting of role, tablespace and privilege statements. */
final class PostgresSecuritySql {

	private PostgresSecuritySql() {
	}

	static String quote(String name) {
		return "\"" + name.replace("\"", "\"\"") + "\"";
	}

	/** {@code PUBLIC} is a keyword; every other grantee is an identifier. */
	static String grantee(String name) {
		return "PUBLIC".equals(name) ? name : quote(name);
	}

	static String require(String value, String message) {
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException(message);
		}
		return value;
	}

	static void checkState(PrivilegeState state, boolean grant) {
		if (state != null && state != (grant ? PrivilegeState.Grant : PrivilegeState.Revoke)) {
			throw new IllegalArgumentException("Privilege state " + state + " conflicts with requested "
					+ (grant ? "GRANT" : "REVOKE") + "; PostgreSQL has no DENY");
		}
	}

	static void checkGrantOption(boolean grant, String grantee, boolean grantable) {
		if (grant && grantable && "PUBLIC".equals(grantee)) {
			throw new IllegalArgumentException("PUBLIC cannot receive WITH GRANT OPTION");
		}
	}

	/** Names the server creates itself; CREATE rejects the prefix. */
	static void checkNotReserved(Dialect dialect, String kind, String name) {
		if (name.startsWith("pg_") && ("tablespace".equals(kind) || dialect instanceof Postgres96)) {
			throw new IllegalArgumentException("The " + kind + " name " + name
					+ " is reserved by PostgreSQL; the server owns it and it cannot be created or altered");
		}
	}

	/** Whether two comments differ; an empty comment is none. */
	static boolean commentChanged(String original, String target) {
		return !(original == null ? "" : original).equals(target == null ? "" : target);
	}

	/** A boolean attribute as the metadata readers store it. */
	static boolean flag(String owner, String key, String value, boolean defaultValue) {
		if (value == null || value.isBlank()) {
			return defaultValue;
		}
		return switch (value.trim().toLowerCase(Locale.ROOT)) {
		case "true", "t", "on" -> true;
		case "false", "f", "off" -> false;
		default -> throw new IllegalArgumentException(owner + ": " + key + " must be true or false: " + value);
		};
	}
}
