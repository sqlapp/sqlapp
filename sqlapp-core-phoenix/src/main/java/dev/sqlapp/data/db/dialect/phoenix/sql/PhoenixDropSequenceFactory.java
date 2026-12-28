/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.phoenix.sql;

import dev.sqlapp.data.db.sql.AbstractDropSequenceFactory;
import dev.sqlapp.data.db.dialect.phoenix.util.PhoenixSqlBuilder;
import dev.sqlapp.data.schemas.Sequence;

public class PhoenixDropSequenceFactory extends AbstractDropSequenceFactory<PhoenixSqlBuilder> {
	@Override
	protected void addDropObject(Sequence sequence, PhoenixSqlBuilder builder) {
		PhoenixCreateSequenceFactory.requireName(sequence);
		builder.drop().sequence().ifExists(getOptions().isDropIfExists()).name(sequence,
				getOptions().isDecorateSchemaName());
	}
}
