/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.sql;

import dev.sqlapp.data.db.dialect.db2.util.Db2SqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropNamedObjectFactory;
import dev.sqlapp.data.schemas.Function;

public class Db2DropFunctionFactory extends AbstractDropNamedObjectFactory<Function, Db2SqlBuilder> {
	@Override
	protected void addDropObject(Function routine, Db2SqlBuilder builder) {
		builder.drop().specific().space()._add("FUNCTION").space();
		Db2RoutineSql.name(builder, routine, true, getOptions().isDecorateSchemaName());
	}
}
