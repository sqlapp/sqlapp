/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.sql;

import dev.sqlapp.data.db.dialect.db2.util.Db2SqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropNamedObjectFactory;
import dev.sqlapp.data.schemas.Sequence;

public class Db2DropSequenceFactory extends AbstractDropNamedObjectFactory<Sequence, Db2SqlBuilder> {
	@Override
	protected void addDropObject(Sequence sequence, Db2SqlBuilder builder) {
		builder._add("DROP SEQUENCE "
				+ Db2_1110CreateSequenceFactory.name(sequence, getOptions().isDecorateSchemaName()) + " RESTRICT");
	}
}
