/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.sql;

import dev.sqlapp.data.db.dialect.db2.util.Db2SqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropNamedObjectFactory;
import dev.sqlapp.data.schemas.Trigger;

public class Db2DropTriggerFactory extends AbstractDropNamedObjectFactory<Trigger, Db2SqlBuilder> {
	@Override
	protected void addDropObject(Trigger trigger, Db2SqlBuilder builder) {
		builder._add("DROP TRIGGER " + Db2CreateTriggerFactory.name(trigger, getOptions().isDecorateSchemaName()));
	}
}
