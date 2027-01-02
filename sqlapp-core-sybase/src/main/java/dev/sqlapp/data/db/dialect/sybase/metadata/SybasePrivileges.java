/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.metadata;

import java.sql.SQLException;
import java.util.Locale;

import dev.sqlapp.data.schemas.PrivilegeState;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;

/** Meaning of the {@code sysprotects} columns that the privilege readers share. */
final class SybasePrivileges {
	private static final int GRANT_WITH_GRANT_OPTION = 0;
	private static final int REVOKE = 2;

	private SybasePrivileges() {
	}

	/** Whether {@code sysprotects.predid} exists for certain. */
	static boolean hasPredicates(final ProductVersionInfo version) {
		return version != null && version.getMajorVersion() != null && version.getMajorVersion() >= 16;
	}

	/** An action without a name keeps its number, so that it is not lost. */
	static String name(final ExResultSet rs) throws SQLException {
		final String name = rs.getString("privilege_name");
		return name == null ? "ACTION " + rs.getInt("action_id") : name.trim().toUpperCase(Locale.ROOT);
	}

	static PrivilegeState state(final ExResultSet rs) throws SQLException {
		return rs.getInt("protect_type") == REVOKE ? PrivilegeState.Revoke : PrivilegeState.Grant;
	}

	static boolean grantable(final ExResultSet rs) throws SQLException {
		return rs.getInt("protect_type") == GRANT_WITH_GRANT_OPTION;
	}
}
