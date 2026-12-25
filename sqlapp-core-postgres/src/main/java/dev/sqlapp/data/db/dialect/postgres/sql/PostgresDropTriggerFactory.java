/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropTriggerFactory;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.Trigger;
import dev.sqlapp.util.CommonUtils;

/**
 * DROP TRIGGER for PostgreSQL: a trigger belongs to its table and is named
 * without a schema, {@code DROP TRIGGER name ON schema.table}. The generic
 * {@code DROP TRIGGER schema.name} is rejected.
 */
public class PostgresDropTriggerFactory extends AbstractDropTriggerFactory<PostgresSqlBuilder> {

	@Override
	protected void addDropObject(final Trigger obj, final PostgresSqlBuilder builder) {
		if (CommonUtils.isEmpty(obj.getTableName())) {
			throw new IllegalArgumentException("DROP TRIGGER requires tableName on PostgreSQL: " + obj.getName());
		}
		final String schemaName = CommonUtils.notEmpty(obj.getTableSchemaName(), obj.getSchemaName());
		final Table table = new Table(obj.getTableName()).setSchemaName(schemaName);
		builder.drop().trigger();
		builder.name(obj, false);
		builder.on();
		builder.name(table, getOptions().isDecorateSchemaName() || !CommonUtils.eq(schemaName, obj.getSchemaName()));
	}
}
