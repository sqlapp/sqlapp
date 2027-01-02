/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.sql;

import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.dialect.bigquery.metadata.BigQueryColumnReader;
import dev.sqlapp.data.db.dialect.bigquery.util.BigQuerySqlBuilder;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.util.CommonUtils;

/**
 * Table attributes that BigQuery keeps outside the columns: the table type, the
 * physical layout and {@code OPTIONS}.
 */
public final class BigQueryTableProperties {

	/** Specifics key of {@code INFORMATION_SCHEMA.TABLES.table_type}. */
	public static final String TABLE_TYPE = "bigquery.table_type";

	/**
	 * Prefix of the specifics keys of table options, for example
	 * {@code bigquery.option.require_partition_filter}. The value is a GoogleSQL
	 * expression. The description is {@link Table#getRemarks()}.
	 */
	public static final String OPTION_PREFIX = "bigquery.option.";

	private BigQueryTableProperties() {
	}

	static boolean isType(final Table table, final String type) {
		return type.equalsIgnoreCase(table.getSpecifics().get(TABLE_TYPE));
	}

	static Map<String, String> options(final Table table) {
		final Map<String, String> result = new TreeMap<>();
		for (Map.Entry<String, String> entry : table.getSpecifics().entrySet()) {
			if (entry.getKey().startsWith(OPTION_PREFIX) && !CommonUtils.isEmpty(entry.getValue())) {
				// BigQuery reports partition_expiration_days=30 as 30.0
				result.put(entry.getKey().substring(OPTION_PREFIX.length()),
						entry.getValue().trim().replaceFirst("^(\\d+)\\.0$", "$1"));
			}
		}
		return result;
	}

	static String clusterBy(final Table table) {
		return BigQueryCreateTableFactory.resolveClusterColumns(table).stream().map(Column::getName)
				.collect(Collectors.joining(","));
	}

	/** Partitioning expression without the differences that have no meaning. */
	static String partitionBy(final Table table) {
		String expression = table.getSpecifics().get(BigQueryCreateTableFactory.PARTITION_BY);
		if (CommonUtils.isEmpty(expression)) {
			expression = table.getColumns().stream().filter(
					c -> "YES".equalsIgnoreCase(c.getSpecifics().get(BigQueryColumnReader.IS_PARTITIONING_COLUMN)))
					.map(Column::getName).findFirst().orElse("");
		}
		return expression.replaceAll("[`\\s]", "").toUpperCase(java.util.Locale.ROOT);
	}

	static void addPrimaryKey(final UniqueConstraint constraint, final BigQuerySqlBuilder builder) {
		if (!constraint.isPrimaryKey()) {
			throw new UnsupportedOperationException(
					"BigQuery does not support non-primary-key UNIQUE constraints: " + constraint.getName());
		}
		if (constraint.getColumns().isEmpty()) {
			return;
		}
		builder.lineBreak().comma()._add("PRIMARY KEY (");
		int i = 0;
		for (ReferenceColumn col : constraint.getColumns()) {
			builder._add(i++ > 0 ? ", " : "")._add(builder.getDialect().quote(col.getName()));
		}
		builder._add(") NOT ENFORCED");
	}
}
