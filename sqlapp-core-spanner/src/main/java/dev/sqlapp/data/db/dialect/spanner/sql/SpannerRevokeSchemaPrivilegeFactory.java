/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.spanner.sql;

public class SpannerRevokeSchemaPrivilegeFactory extends SpannerGrantSchemaPrivilegeFactory {
	@Override
	protected boolean revoke() {
		return true;
	}
}
