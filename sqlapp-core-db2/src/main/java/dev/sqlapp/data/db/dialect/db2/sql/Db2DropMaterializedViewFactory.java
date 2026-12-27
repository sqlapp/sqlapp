/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.sql;

import dev.sqlapp.data.db.dialect.db2.util.Db2SqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropNamedObjectFactory;
import dev.sqlapp.data.schemas.MaterializedView;

public class Db2DropMaterializedViewFactory extends AbstractDropNamedObjectFactory<MaterializedView, Db2SqlBuilder> {
	@Override
	protected void addDropObject(MaterializedView materializedView, Db2SqlBuilder builder) {
		builder.drop().table().name(materializedView, getOptions().isDecorateSchemaName());
	}
}
