/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.sql;

import dev.sqlapp.data.db.dialect.h2.util.H2SqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropNamedObjectFactory;
import dev.sqlapp.data.schemas.Function;

/**
 * H2 Java functions are dropped as aliases, without a SQL argument signature.
 */
public class H2DropFunctionFactory extends AbstractDropNamedObjectFactory<Function, H2SqlBuilder> {
	@Override
	protected void addDropObject(Function object, H2SqlBuilder builder) {
		builder.drop().alias().ifExists(getOptions().isDropIfExists()).name(object,
				getOptions().isDecorateSchemaName());
	}
}
