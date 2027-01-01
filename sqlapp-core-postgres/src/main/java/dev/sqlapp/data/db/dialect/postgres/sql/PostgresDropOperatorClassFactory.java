/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropNamedObjectFactory;
import dev.sqlapp.data.schemas.OperatorClass;

/**
 * {@code DROP OPERATOR CLASS name USING method}. The operator family that the
 * server created with the class stays.
 */
public class PostgresDropOperatorClassFactory
		extends AbstractDropNamedObjectFactory<OperatorClass, PostgresSqlBuilder> {

	@Override
	protected void addDropObject(final OperatorClass obj, final PostgresSqlBuilder builder) {
		builder.drop()._class();
		builder.name(obj, getOptions().isDecorateSchemaName());
		builder.using().space()._add(PostgresCreateOperatorClassFactory.indexMethod(obj));
	}
}
