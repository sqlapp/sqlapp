/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.schemas.AbstractColumn;
import dev.sqlapp.data.schemas.Column;

/**
 * The SQL builder of an openGauss {@code B} database: an identity column is a
 * MySQL {@code AUTO_INCREMENT} column, not {@code serial}, and
 * {@code ON UPDATE} is kept.
 */
public class OpenGaussBSqlBuilder extends PostgresSqlBuilder {
	private static final long serialVersionUID = 1L;

	public OpenGaussBSqlBuilder(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected PostgresSqlBuilder typeDefinition(final Column column) {
		if (column.isIdentity()) {
			return super.typeDefinition(column.clone().setIdentity(false));
		}
		return super.typeDefinition(column);
	}

	@Override
	protected PostgresSqlBuilder autoIncrement(final AbstractColumn<?> column) {
		space()._add("AUTO_INCREMENT");
		return instance();
	}

	@Override
	protected void onUpdateDefinition(final Column column) {
		space().on().update().space()._add(column.getOnUpdate());
	}

	@Override
	public OpenGaussBSqlBuilder clone() {
		return (OpenGaussBSqlBuilder) super.clone();
	}
}
