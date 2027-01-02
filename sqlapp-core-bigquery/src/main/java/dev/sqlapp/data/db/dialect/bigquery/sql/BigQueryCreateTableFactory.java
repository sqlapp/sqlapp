/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.sql;

import java.util.Comparator;
import java.util.List;

import dev.sqlapp.data.db.dialect.bigquery.metadata.BigQueryColumnReader;
import dev.sqlapp.data.db.dialect.bigquery.util.BigQuerySqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateTableFactory;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.util.CommonUtils;

/**
 * BigQuery {@code CREATE TABLE} factory.
 */
public class BigQueryCreateTableFactory extends AbstractCreateTableFactory<BigQuerySqlBuilder> {

	public static final String PARTITION_BY = "bigquery.partition_by";

	@Override
	protected void addCreateObject(final Table table, final BigQuerySqlBuilder builder) {
		builder.create().table().ifNotExists(getOptions().isCreateIfNotExists()).space()
				.name(table, getOptions().isDecorateSchemaName());
	}

	@Override
	protected void addColumnDefinition(final Column column, final BigQuerySqlBuilder builder) {
		builder.name(column).space().definition(column, true);
	}

	@Override
	protected void addUniqueConstraintDefinitions(final Table table, final BigQuerySqlBuilder builder) {
		for (UniqueConstraint constraint : table.getConstraints().getUniqueConstraints()) {
			if (!constraint.isPrimaryKey()) {
				throw new UnsupportedOperationException(
						"BigQuery does not support non-primary-key UNIQUE constraints: " + constraint.getName());
			}
			if (constraint.getColumns().isEmpty()) {
				continue;
			}
			builder.lineBreak().comma()._add("PRIMARY KEY (");
			int i = 0;
			for (ReferenceColumn col : constraint.getColumns()) {
				if (i > 0) {
					builder._add(", ");
				}
				builder._add(getDialect().quote(col.getName()));
				i++;
			}
			builder._add(") NOT ENFORCED");
		}
	}

	@Override
	protected void addCheckConstraintDefinitions(final Table table, final BigQuerySqlBuilder builder) {
		if (!table.getConstraints().getCheckConstraints().isEmpty()) {
			throw new UnsupportedOperationException(
					"BigQuery does not support CHECK constraints on table " + table.getName());
		}
	}

	@Override
	protected void addForeignKeyConstraintDefinitions(final Table table, final BigQuerySqlBuilder builder) {
		for (ForeignKeyConstraint constraint : table.getConstraints().getForeignKeyConstraints()) {
			if (constraint.getColumns() == null || constraint.getColumns().isEmpty()
					|| constraint.getRelatedColumns() == null || constraint.getRelatedColumns().isEmpty()) {
				continue;
			}
			builder.lineBreak().comma();
			if (!CommonUtils.isEmpty(constraint.getName())) {
				builder.constraint().space()._add(getDialect().quote(constraint.getName())).space();
			}
			builder.foreignKey().space()._add("(");
			for (int i = 0; i < constraint.getColumns().size(); i++) {
				if (i > 0) {
					builder._add(", ");
				}
				builder._add(getDialect().quote(constraint.getColumns().get(i).getName()));
			}
			builder._add(") ").references().space();
			final Table relatedTable = constraint.getRelatedTable();
			if (relatedTable != null) {
				builder.name(relatedTable, getOptions().isDecorateSchemaName());
			} else {
				if (getOptions().isDecorateSchemaName() && !CommonUtils.isEmpty(constraint.getRelatedTableSchemaName())) {
					builder.name(constraint.getRelatedTableSchemaName())._add(".");
				}
				builder.name(constraint.getRelatedTableName());
			}
			builder._add(" (");
			for (int i = 0; i < constraint.getRelatedColumns().size(); i++) {
				if (i > 0) {
					builder._add(", ");
				}
				builder._add(getDialect().quote(constraint.getRelatedColumns().get(i).getName()));
			}
			builder._add(") NOT ENFORCED");
		}
	}

	@Override
	protected void addOption(final Table table, final BigQuerySqlBuilder builder) {
		final String partitionBy = resolvePartitionBy(table);
		if (!CommonUtils.isEmpty(partitionBy)) {
			builder.lineBreak()._add("PARTITION BY ")._add(partitionBy);
		}
		final List<Column> clusterColumns = resolveClusterColumns(table);
		if (!clusterColumns.isEmpty()) {
			builder.lineBreak()._add("CLUSTER BY ");
			for (int i = 0; i < clusterColumns.size(); i++) {
				builder.comma(i > 0).name(clusterColumns.get(i));
			}
		}
		if (!CommonUtils.isEmpty(table.getRemarks())) {
			builder.lineBreak().options()._add("(description=").sqlChar(table.getRemarks())._add(")");
		}
	}

	private String resolvePartitionBy(final Table table) {
		final String explicit = table.getSpecifics().get(PARTITION_BY);
		if (!CommonUtils.isEmpty(explicit)) {
			return explicit;
		}
		for (Column col : table.getColumns()) {
			if ("YES".equalsIgnoreCase(col.getSpecifics().get(BigQueryColumnReader.IS_PARTITIONING_COLUMN))) {
				return getDialect().quote(col.getName());
			}
		}
		return null;
	}

	private List<Column> resolveClusterColumns(final Table table) {
		return table.getColumns().stream()
				.filter(col -> !CommonUtils
						.isEmpty(col.getSpecifics().get(BigQueryColumnReader.CLUSTERING_ORDINAL_POSITION)))
				.sorted(Comparator.comparingInt(col -> {
					try {
						return Integer.parseInt(
								col.getSpecifics().get(BigQueryColumnReader.CLUSTERING_ORDINAL_POSITION).trim());
					} catch (NumberFormatException e) {
						return Integer.MAX_VALUE;
					}
				}))
				.toList();
	}
}
