/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.spanner.sql;

import dev.sqlapp.data.db.dialect.spanner.util.SpannerSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropNamedObjectFactory;
import dev.sqlapp.data.schemas.Role;

public class SpannerDropRoleFactory extends AbstractDropNamedObjectFactory<Role, SpannerSqlBuilder> {
	@Override
	protected void addDropObject(final Role role, final SpannerSqlBuilder builder) {
		SpannerCreateRoleFactory.requireName(role, true);
		builder.drop().space()._add("ROLE ").name(role);
	}
}
