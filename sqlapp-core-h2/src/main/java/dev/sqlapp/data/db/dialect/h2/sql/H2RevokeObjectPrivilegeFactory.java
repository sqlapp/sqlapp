/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.sql;

/** REVOKE of a right on a table or view from a user, a role or PUBLIC. */
public class H2RevokeObjectPrivilegeFactory extends H2GrantObjectPrivilegeFactory {
	@Override
	protected boolean isGrant() {
		return false;
	}
}
