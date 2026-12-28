/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

/** REVOKE of one object privilege. */
public class PostgresRevokeObjectPrivilegeFactory extends PostgresGrantObjectPrivilegeFactory {
	@Override
	protected boolean isGrant() {
		return false;
	}
}
