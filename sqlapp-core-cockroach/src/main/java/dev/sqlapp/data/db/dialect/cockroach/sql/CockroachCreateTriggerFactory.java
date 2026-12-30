/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.sql;

import static dev.sqlapp.util.CommonUtils.isEmpty;

import dev.sqlapp.data.db.dialect.postgres.sql.Postgres90CreateTriggerFactory;
import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.schemas.Trigger;
import dev.sqlapp.util.CommonUtils;

/**
 * CockroachDB {@code CREATE TRIGGER} does not allow a schema qualifier on the
 * trigger name itself; schema qualification belongs on the target table.
 */
public class CockroachCreateTriggerFactory extends Postgres90CreateTriggerFactory {
	@Override
	protected void addCreateObject(final Trigger obj, final PostgresSqlBuilder builder) {
		if (!isEmpty(obj.getDefinition())) {
			builder._add(obj.getDefinition());
		} else {
			builder.create().trigger();
			builder.name(obj, false);
			addCreateObjectDetail(obj, builder);
		}
	}

	@Override
	protected void addCreateObjectDetail(final Trigger obj, final PostgresSqlBuilder builder) {
		addEventManipulationText(obj, builder);
		if (obj.getTableName() != null) {
			builder.lineBreak();
			builder.on();
			final String tableSchema = CommonUtils.notEmpty(obj.getTableSchemaName(), obj.getSchemaName());
			if (!CommonUtils.isEmpty(tableSchema) && (this.getOptions().isDecorateSchemaName()
					|| !CommonUtils.eq(obj.getSchemaName(), obj.getTableSchemaName()))) {
				builder.name(tableSchema);
				builder._add(".");
			}
			builder.name(obj.getTableName());
		}
		addCreateTriggerBody(obj, builder);
	}
}
