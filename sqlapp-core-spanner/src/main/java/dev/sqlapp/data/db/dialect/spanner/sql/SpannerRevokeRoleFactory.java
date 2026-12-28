/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.spanner.sql;

public class SpannerRevokeRoleFactory extends SpannerGrantRoleFactory {
	@Override
	protected boolean revoke() {
		return true;
	}
}
