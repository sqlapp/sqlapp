/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.sql;

import dev.sqlapp.data.db.dialect.db2.util.Db2SqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropNamedObjectFactory;
import dev.sqlapp.data.schemas.Mview;

public class Db2DropMviewFactory extends AbstractDropNamedObjectFactory<Mview, Db2SqlBuilder> {
	@Override
	protected void addDropObject(Mview mview, Db2SqlBuilder builder) {
		builder.drop().table().name(mview, getOptions().isDecorateSchemaName());
	}
}
