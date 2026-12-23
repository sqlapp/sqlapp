/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-oracle.
 */
package dev.sqlapp.data.db.dialect.oracle.sql;

import dev.sqlapp.data.db.sql.DropViewFactory;
import dev.sqlapp.data.schemas.View;
import dev.sqlapp.util.AbstractSqlBuilder;

/**
 * Oracle Database 23ai DROP VIEW extensions.
 */
public class Oracle23aiDropViewFactory extends DropViewFactory {

	@Override
	protected void addDropObject(final View view, final AbstractSqlBuilder<?> builder) {
		if (!OracleJsonDualityViewUtils.isJsonRelationalDualityView(view)) {
			super.addDropObject(view, builder);
			return;
		}
		builder.drop().view().space().ifExists(getOptions().isDropIfExists()).space().name(view,
				getOptions().isDecorateSchemaName());
	}
}
