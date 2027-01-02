/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropNamedObjectFactory;
import dev.sqlapp.data.schemas.Operator;
import dev.sqlapp.data.schemas.OperatorArgument;
import dev.sqlapp.util.CommonUtils;

/**
 * {@code DROP OPERATOR name (left, right)}. The name is never quoted, and
 * {@code NONE} stands for a missing argument.
 */
public class PostgresDropOperatorFactory extends AbstractDropNamedObjectFactory<Operator, PostgresSqlBuilder> {

	@Override
	protected void addDropObject(final Operator obj, final PostgresSqlBuilder builder) {
		builder.drop().operator().space();
		addSignature(obj, getOptions().isDecorateSchemaName(), getDialect(), builder);
	}

	/** {@code name (left, right)}, which names one operator. */
	static void addSignature(final Operator obj, final boolean decorateSchemaName, final Dialect dialect,
			final PostgresSqlBuilder builder) {
		if (decorateSchemaName && !CommonUtils.isEmpty(obj.getSchemaName())) {
			builder._add(dialect.quote(obj.getSchemaName()))._add(".");
		}
		builder._add(obj.getName())._add(" (");
		addArgument(obj.getLeftArgument(), builder);
		builder._add(", ");
		addArgument(obj.getRightArgument(), builder);
		builder._add(")");
	}

	private static void addArgument(final OperatorArgument argument, final PostgresSqlBuilder builder) {
		if (argument == null) {
			builder._add("NONE");
		} else {
			PostgresCreateOperatorFactory.addType(argument, builder);
		}
	}
}
