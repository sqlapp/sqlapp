/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.sql;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import dev.sqlapp.data.db.dialect.bigquery.util.BigQuerySqlBuilder;
import dev.sqlapp.data.db.sql.AbstractAlterTableFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.Difference;
import dev.sqlapp.data.schemas.SchemaProperties;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.CommonUtils;

/**
 * BigQuery {@code ALTER TABLE} factory.
 */
public class BigQueryAlterTableFactory extends AbstractAlterTableFactory<BigQuerySqlBuilder> {

	@Override
	protected void addOtherDefinitions(final Map<String, Difference<?>> allDiff, final Table originalTable,
			final Table table, final List<SqlOperation> result) {
		if (allDiff.containsKey(SchemaProperties.REMARKS.getLabel())) {
			final BigQuerySqlBuilder builder = createSqlBuilder();
			builder.alter().table().name(table, getOptions().isDecorateSchemaName())
					.space().set().space().options()._add("(description=");
			if (CommonUtils.isEmpty(table.getRemarks())) {
				builder._add("NULL");
			} else {
				builder.sqlChar(table.getRemarks());
			}
			builder._add(")");
			add(result, createOperation(builder.toString(), SqlType.ALTER, originalTable, table));
		}
	}

	@Override
	protected void addAddColumn(final Table originalTable, final Table table, final DbObjectDifference diff,
			final List<SqlOperation> result) {
		final Column column = diff.getTarget(Column.class);
		final BigQuerySqlBuilder builder = createSqlBuilder();
		builder.alter().table().name(table, getOptions().isDecorateSchemaName())
				.space().add().column().name(column).space().definition(column, true);
		add(result, createOperation(builder.toString(), SqlType.ALTER, column));
	}

	@Override
	protected void addDeleteColumn(final Table originalTable, final Table table, final DbObjectDifference diff,
			final List<SqlOperation> result) {
		final Column column = diff.getOriginal(Column.class);
		final BigQuerySqlBuilder builder = createSqlBuilder();
		builder.alter().table().name(table, getOptions().isDecorateSchemaName())
				.space().drop().column().ifExists(getOptions().isDropIfExists()).space().name(column);
		add(result, createOperation(builder.toString(), SqlType.ALTER, column));
	}

	@Override
	protected void addAlterColumn(final Table originalTable, final Table table, final Column oldColumn,
			final Column column, final DbObjectDifference diff, final List<SqlOperation> result) {
		final String origType = createSqlBuilder().typeDefinition(oldColumn).toString();
		final String targetType = createSqlBuilder().typeDefinition(column).toString();
		if (!Objects.equals(origType, targetType)) {
			final BigQuerySqlBuilder builder = createSqlBuilder();
			builder.alter().table().name(table, getOptions().isDecorateSchemaName())
					.space().alter().column().name(column)
					.space().set().space()._add("DATA TYPE ").typeDefinition(column);
			add(result, createOperation(builder.toString(), SqlType.ALTER, oldColumn, column));
		}
		if (oldColumn.isNotNull() && !column.isNotNull()) {
			final BigQuerySqlBuilder builder = createSqlBuilder();
			builder.alter().table().name(table, getOptions().isDecorateSchemaName())
					.space().alter().column().name(column)
					.space().drop().not().null_();
			add(result, createOperation(builder.toString(), SqlType.ALTER, oldColumn, column));
		}
		if (!Objects.equals(oldColumn.getDefaultValue(), column.getDefaultValue())) {
			final BigQuerySqlBuilder builder = createSqlBuilder();
			builder.alter().table().name(table, getOptions().isDecorateSchemaName())
					.space().alter().column().name(column);
			if (CommonUtils.isEmpty(column.getDefaultValue())) {
				builder.space().drop().default_();
			} else {
				builder.space().set().default_().space()._add(column.getDefaultValue());
			}
			add(result, createOperation(builder.toString(), SqlType.ALTER, oldColumn, column));
		}
		if (!Objects.equals(oldColumn.getRemarks(), column.getRemarks())) {
			final BigQuerySqlBuilder builder = createSqlBuilder();
			builder.alter().table().name(table, getOptions().isDecorateSchemaName())
					.space().alter().column().name(column)
					.space().set().space().options()._add("(description=");
			if (CommonUtils.isEmpty(column.getRemarks())) {
				builder._add("NULL");
			} else {
				builder.sqlChar(column.getRemarks());
			}
			builder._add(")");
			add(result, createOperation(builder.toString(), SqlType.ALTER, oldColumn, column));
		}
	}
}
