/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.sql;

import dev.sqlapp.data.db.dialect.db2.util.Db2SqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropNamedObjectFactory;
import dev.sqlapp.data.schemas.Procedure;

public class Db2DropProcedureFactory extends AbstractDropNamedObjectFactory<Procedure, Db2SqlBuilder> {
	@Override
	protected void addDropObject(Procedure routine, Db2SqlBuilder builder) {
		builder.drop().specific().space()._add("PROCEDURE").space();
		Db2RoutineSql.name(builder, routine, true, getOptions().isDecorateSchemaName());
	}
}
