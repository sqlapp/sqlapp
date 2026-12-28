/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.sql;

import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropPackageBodyFactory;
import dev.sqlapp.data.schemas.PackageBody;

/**
 * {@code DROP PACKAGE BODY IF EXISTS}: dropping the package drops its body
 * too, so the body may already be gone when both are removed.
 */
public class OpenGaussDropPackageBodyFactory extends AbstractDropPackageBodyFactory<PostgresSqlBuilder> {
	@Override
	protected void addDropObject(final PackageBody obj, final PostgresSqlBuilder builder) {
		builder.drop().space()._add("PACKAGE").body().space()._add("IF EXISTS");
		builder.name(obj, this.getOptions().isDecorateSchemaName());
	}
}
