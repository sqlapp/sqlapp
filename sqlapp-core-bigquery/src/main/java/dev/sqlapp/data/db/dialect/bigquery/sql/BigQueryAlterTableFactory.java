/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import dev.sqlapp.data.db.dialect.bigquery.metadata.BigQueryColumnReader;
import dev.sqlapp.data.db.dialect.bigquery.util.BigQuerySqlBuilder;
import dev.sqlapp.data.db.sql.AbstractAlterTableFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Constraint;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.Difference;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.SchemaProperties;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.util.CommonUtils;

/**
 * BigQuery {@code ALTER TABLE} factory.
 */
public class BigQueryAlterTableFactory extends AbstractAlterTableFactory<BigQuerySqlBuilder> {

	@Override
	protected void addRenameTable(final Table originalTable, final Table table, final List<SqlOperation> result) {
		final BigQuerySqlBuilder builder = createSqlBuilder();
		builder.alter().table().name(originalTable, getOptions().isDecorateSchemaName())
				.space()._add("RENAME TO ")._add(getDialect().quote(table.getName()));
		add(result, createOperation(builder.toString(), SqlType.ALTER, originalTable, table));
	}

	@Override
	protected void addCreateConstraintDefinition(final Table originalTable, final Table table,
			final Constraint originalConstraint, final Constraint constraint, final DbObjectDifference diff,
			final List<SqlOperation> result) {
		if (constraint instanceof UniqueConstraint uc && uc.isPrimaryKey() && !uc.getColumns().isEmpty()) {
			if (hasSamePrimaryKeyColumns(originalTable, table)) {
				return;
			}
			final BigQuerySqlBuilder builder = createSqlBuilder();
			builder.alter().table().name(table, getOptions().isDecorateSchemaName())
					.space().add().space()._add("PRIMARY KEY (");
			int i = 0;
			for (ReferenceColumn col : uc.getColumns()) {
				if (i > 0) {
					builder._add(", ");
				}
				builder._add(getDialect().quote(col.getName()));
				i++;
			}
			builder._add(") NOT ENFORCED");
			add(result, createOperation(builder.toString(), SqlType.ALTER, uc));
		} else if (constraint instanceof ForeignKeyConstraint fk && fk.getColumns() != null
				&& !fk.getColumns().isEmpty() && fk.getRelatedColumns() != null && !fk.getRelatedColumns().isEmpty()) {
			final BigQuerySqlBuilder builder = createSqlBuilder();
			builder.alter().table().name(table, getOptions().isDecorateSchemaName()).space().add();
			if (!CommonUtils.isEmpty(fk.getName())) {
				builder.constraint().space()._add(getDialect().quote(fk.getName())).space();
			}
			builder.foreignKey().space()._add("(");
			for (int i = 0; i < fk.getColumns().size(); i++) {
				if (i > 0) {
					builder._add(", ");
				}
				builder._add(getDialect().quote(fk.getColumns().get(i).getName()));
			}
			builder._add(") ").references().space();
			final Table relatedTable = fk.getRelatedTable();
			if (relatedTable != null) {
				builder.name(relatedTable, getOptions().isDecorateSchemaName());
			} else {
				if (getOptions().isDecorateSchemaName() && !CommonUtils.isEmpty(fk.getRelatedTableSchemaName())) {
					builder.name(fk.getRelatedTableSchemaName())._add(".");
				}
				builder.name(fk.getRelatedTableName());
			}
			builder._add(" (");
			for (int i = 0; i < fk.getRelatedColumns().size(); i++) {
				if (i > 0) {
					builder._add(", ");
				}
				builder._add(getDialect().quote(fk.getRelatedColumns().get(i).getName()));
			}
			builder._add(") NOT ENFORCED");
			add(result, createOperation(builder.toString(), SqlType.ALTER, fk));
		}
	}

	@Override
	protected void addDropConstraintDefinition(final Table originalTable, final Table table,
			final Constraint originalConstraint, final Constraint constraint, final DbObjectDifference diff,
			final List<SqlOperation> result) {
		if (originalConstraint instanceof UniqueConstraint uc && uc.isPrimaryKey()) {
			if (hasSamePrimaryKeyColumns(originalTable, table)) {
				return;
			}
			final BigQuerySqlBuilder builder = createSqlBuilder();
			builder.alter().table().name(table, getOptions().isDecorateSchemaName())
					.space().drop().space()._add("PRIMARY KEY").ifExists(getOptions().isDropIfExists());
			add(result, createOperation(builder.toString(), SqlType.ALTER, uc));
		} else if (originalConstraint instanceof ForeignKeyConstraint fk && !CommonUtils.isEmpty(fk.getName())) {
			final BigQuerySqlBuilder builder = createSqlBuilder();
			builder.alter().table().name(table, getOptions().isDecorateSchemaName())
					.space().drop().constraint().ifExists(getOptions().isDropIfExists())
					.space()._add(getDialect().quote(fk.getName()));
			add(result, createOperation(builder.toString(), SqlType.ALTER, fk));
		}
	}

	private static boolean hasSamePrimaryKeyColumns(final Table originalTable, final Table table) {
		if (originalTable == null || table == null) {
			return false;
		}
		final UniqueConstraint origPk = originalTable.getConstraints().getPrimaryKeyConstraint();
		final UniqueConstraint targetPk = table.getConstraints().getPrimaryKeyConstraint();
		if (origPk == null || targetPk == null || origPk.getColumns().size() != targetPk.getColumns().size()) {
			return false;
		}
		for (int i = 0; i < origPk.getColumns().size(); i++) {
			if (!Objects.equals(origPk.getColumns().get(i).getName(), targetPk.getColumns().get(i).getName())) {
				return false;
			}
		}
		return true;
	}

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
		addOptions(originalTable, table, result);
		if (!BigQueryTableProperties.partitionBy(originalTable).equals(BigQueryTableProperties.partitionBy(table))) {
			throw new UnsupportedOperationException(
					"BigQuery cannot change PARTITION BY of an existing table; recreate the table: " + table.getName());
		}
		if (!BigQueryTableProperties.clusterBy(originalTable)
				.equalsIgnoreCase(BigQueryTableProperties.clusterBy(table))) {
			throw new UnsupportedOperationException(
					"BigQuery SQL cannot change CLUSTER BY of an existing table; recreate the table or change it with the BigQuery API: "
							+ table.getName());
		}
	}

	private void addOptions(final Table originalTable, final Table table, final List<SqlOperation> result) {
		final Map<String, String> original = BigQueryTableProperties.options(originalTable);
		final Map<String, String> target = BigQueryTableProperties.options(table);
		final List<String> changes = new ArrayList<>();
		target.forEach((name, value) -> {
			if (!value.equals(original.get(name))) {
				changes.add(name + "=" + value);
			}
		});
		original.keySet().stream().filter(name -> !target.containsKey(name)).forEach(name -> changes.add(name + "=NULL"));
		if (!changes.isEmpty()) {
			final BigQuerySqlBuilder builder = createSqlBuilder();
			builder.alter().table().name(table, getOptions().isDecorateSchemaName()).space().set().space().options()
					._add("(" + String.join(", ", changes) + ")");
			add(result, createOperation(builder.toString(), SqlType.ALTER, originalTable, table));
		}
	}

	@Override
	protected void addAddColumn(final Table originalTable, final Table table, final DbObjectDifference diff,
			final List<SqlOperation> result) {
		final Column column = diff.getTarget(Column.class);
		if (column.isNotNull() && !BigQuerySqlBuilder.isArrayColumn(column)) {
			throw new UnsupportedOperationException(
					"BigQuery does not support ADD COLUMN with NOT NULL: " + table.getName() + "." + column.getName());
		}
		final BigQuerySqlBuilder builder = createSqlBuilder();
		builder.alter().table().name(table, getOptions().isDecorateSchemaName())
				.space().add().column().name(column).space().definition(column.clone().setDefaultValue(null), true);
		add(result, createOperation(builder.toString(), SqlType.ALTER, column));
		if (!CommonUtils.isEmpty(column.getDefaultValue())) {
			// ADD COLUMN does not accept DEFAULT.
			final BigQuerySqlBuilder setDefault = createSqlBuilder();
			setDefault.alter().table().name(table, getOptions().isDecorateSchemaName())
					.space().alter().column().name(column)
					.space().set().default_().space()._add(column.getDefaultValue());
			add(result, createOperation(setDefault.toString(), SqlType.ALTER, column));
		}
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
		if (!Objects.requireNonNullElse(oldColumn.getCollation(), "")
				.equals(Objects.requireNonNullElse(column.getCollation(), ""))) {
			throw new UnsupportedOperationException("BigQuery cannot change the collation of an existing column: "
					+ table.getName() + "." + column.getName());
		}
		final String origType = createSqlBuilder().typeDefinition(oldColumn).toString();
		final String targetType = createSqlBuilder().typeDefinition(column).toString();
		if (!Objects.equals(origType, targetType)) {
			final BigQuerySqlBuilder builder = createSqlBuilder();
			builder.alter().table().name(table, getOptions().isDecorateSchemaName())
					.space().alter().column().name(column)
					.space().set().space()._add("DATA TYPE ").typeDefinition(column);
			add(result, createOperation(builder.toString(), SqlType.ALTER, oldColumn, column));
		}
		if (!BigQuerySqlBuilder.isArrayColumn(column)) {
			if (!oldColumn.isNotNull() && column.isNotNull()) {
				throw new UnsupportedOperationException(
						"BigQuery does not support ALTER COLUMN SET NOT NULL: " + table.getName() + "." + column.getName());
			}
			if (oldColumn.isNotNull() && !column.isNotNull()) {
				final BigQuerySqlBuilder builder = createSqlBuilder();
				builder.alter().table().name(table, getOptions().isDecorateSchemaName())
						.space().alter().column().name(column)
						.space().drop().not().null_();
				add(result, createOperation(builder.toString(), SqlType.ALTER, oldColumn, column));
			}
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
		final String roundingMode = column.getSpecifics().get(BigQueryColumnReader.ROUNDING_MODE);
		if (!Objects.equals(oldColumn.getSpecifics().get(BigQueryColumnReader.ROUNDING_MODE), roundingMode)) {
			final BigQuerySqlBuilder builder = createSqlBuilder();
			builder.alter().table().name(table, getOptions().isDecorateSchemaName())
					.space().alter().column().name(column).space().set().space().options()._add("(rounding_mode=")
					._add(CommonUtils.isEmpty(roundingMode) ? "NULL" : getDialect().toStringLiteral(roundingMode))
					._add(")");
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
