/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

/** REVOKE of a role membership. */
public class PostgresRevokeRoleMemberFactory extends PostgresGrantRoleMemberFactory {
	@Override
	protected boolean isGrant() {
		return false;
	}
}
