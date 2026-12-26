/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.sql;

import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussB;
import dev.sqlapp.data.db.dialect.postgres.sql.Postgres82AlterTableFactory;
import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.Difference;
import dev.sqlapp.data.schemas.SchemaProperties;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.CommonUtils;

/**
 * ALTER TABLE for openGauss. In a MySQL-compatible ({@code B}) database a
 * column is added and changed as in MySQL, with its complete definition:
 * {@code ADD COLUMN} and {@code MODIFY COLUMN} with {@code NOT NULL},
 * {@code DEFAULT}, {@code AUTO_INCREMENT}, {@code ON UPDATE} and
 * {@code COMMENT}. The PostgreSQL steps do not work there (openGauss 7.0.0-RC3):
 * {@code ALTER COLUMN ... TYPE} drops {@code NOT NULL}, rejects
 * {@code ENUM(...)} and keeps no {@code ON UPDATE}. An {@code ENUM} or
 * {@code SET} whose values change is first changed to {@code TEXT}, because
 * dolphin cannot cast between its anonymous enum types. Other modes keep the
 * PostgreSQL behavior.
 */
public class OpenGaussAlterTableFactory extends Postgres82AlterTableFactory {

	private boolean mySqlMode() {
		return getDialect() instanceof OpenGaussB;
	}

	@Override
	protected void addAddColumn(final Table originalTable, final Table table, final DbObjectDifference diff,
			final List<SqlOperation> result) {
		if (!mySqlMode()) {
			super.addAddColumn(originalTable, table, diff, result);
			return;
		}
		final Column column = diff.getTarget(Column.class);
		final PostgresSqlBuilder builder = createSqlBuilder();
		builder.alter().table();
		builder.name(table, this.getOptions().isDecorateSchemaName());
		builder.add().column();
		builder.name(column);
		definition(builder, column);
		add(result, createOperation(builder.toString(), SqlType.ALTER, null, column));
	}

	@Override
	protected void addAlterColumn(final Table originalTable, final Table table, final Column oldColumn,
			final Column column, final DbObjectDifference diff, final List<SqlOperation> result) {
		if (!mySqlMode()) {
			super.addAlterColumn(originalTable, table, oldColumn, column, diff, result);
			return;
		}
		final Map<String, Difference<?>> changed = diff.getChangedProperties();
		if (changed.isEmpty() || changed.keySet().stream().allMatch(SchemaProperties.REMARKS.getLabel()::equals)) {
			// COMMENT ON, written with the other comments
			return;
		}
		if (column.isNotNull() && !column.isIdentity() && !CommonUtils.isEmpty(column.getDefaultValue())
				&& !oldColumn.isNotNull()) {
			final PostgresSqlBuilder builder = createSqlBuilder();
			builder.update().space().name(table, this.getOptions().isDecorateSchemaName());
			builder.lineBreak();
			builder.set().space().name(column).eq().space()._add(column.getDefaultValue());
			builder.lineBreak();
			builder.where().space().name(column).is().null_();
			add(result, createOperation(builder.toString(), SqlType.UPDATE_TABLE, null, column));
		}
		if (changed.containsKey(SchemaProperties.VALUES.getLabel()) && isValueSet(oldColumn) && isValueSet(column)) {
			final PostgresSqlBuilder builder = modify(table, column);
			builder.space()._add("TEXT");
			add(result, createOperation(builder.toString(), SqlType.ALTER, oldColumn, column));
		}
		final PostgresSqlBuilder builder = modify(table, column);
		definition(builder, column);
		add(result, createOperation(builder.toString(), SqlType.ALTER, oldColumn, column));
	}

	private static boolean isValueSet(final Column column) {
		return column.getDataType() == DataType.ENUM || column.getDataType() == DataType.SET;
	}

	private PostgresSqlBuilder modify(final Table table, final Column column) {
		final PostgresSqlBuilder builder = createSqlBuilder();
		builder.alter().table();
		builder.name(table, this.getOptions().isDecorateSchemaName());
		builder._add(" MODIFY COLUMN ");
		builder.name(column);
		return builder;
	}

	/** The complete MySQL column definition, with the comment, which MODIFY would otherwise drop. */
	private static void definition(final PostgresSqlBuilder builder, final Column column) {
		builder.space().definition(column, false);
		if (!CommonUtils.isEmpty(column.getRemarks())) {
			builder._add(" COMMENT ").sqlChar(column.getRemarks());
		}
	}
}
