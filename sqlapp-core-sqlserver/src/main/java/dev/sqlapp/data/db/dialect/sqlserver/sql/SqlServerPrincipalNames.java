/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import java.nio.charset.StandardCharsets;

/** Shared validation for raw database-principal identifiers. */
final class SqlServerPrincipalNames {
	private SqlServerPrincipalNames() { }

	static String quote(final String value, final String label) {
		if (value == null || value.isBlank() || value.length() > 128
				|| value.codePoints().anyMatch(Character::isISOControl)
				|| !StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
			throw new IllegalArgumentException("SQL Server " + label + " requires 1..128 UTF-16 units without control characters or malformed Unicode");
		}
		return "[" + value.replace("]", "]]") + "]";
	}
}
