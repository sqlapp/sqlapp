/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.phoenix.sql;

import dev.sqlapp.data.db.sql.AbstractDropNamedObjectFactory;
import dev.sqlapp.data.db.dialect.phoenix.util.PhoenixSqlBuilder;
import dev.sqlapp.data.schemas.View;

public class PhoenixDropViewFactory extends AbstractDropNamedObjectFactory<View, PhoenixSqlBuilder> {
	@Override
	protected void addDropObject(View view, PhoenixSqlBuilder builder) {
		builder.drop().view().ifExists(getOptions().isDropIfExists()).name(view, getOptions().isDecorateSchemaName());
	}
}
