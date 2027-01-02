/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.sql;

/** REVOKE of a role from a user, a role or PUBLIC. */
public class H2RevokeRoleMemberFactory extends H2GrantRoleMemberFactory {
	@Override
	protected boolean isGrant() {
		return false;
	}
}
