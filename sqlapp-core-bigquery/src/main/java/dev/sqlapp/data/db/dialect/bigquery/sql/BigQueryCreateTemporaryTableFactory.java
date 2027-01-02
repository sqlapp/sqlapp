/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.sql;

import dev.sqlapp.data.db.dialect.bigquery.util.BigQuerySqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateTemporaryTableFactory;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

/**
 * BigQuery {@code CREATE TEMP TABLE} factory.
 */
public class BigQueryCreateTemporaryTableFactory extends AbstractCreateTemporaryTableFactory<BigQuerySqlBuilder> {

	@Override
	protected void addCreateObject(final Table obj, final BigQuerySqlBuilder builder) {
		final String prefix = getTableOptions().getTemporaryTableNamePrefix().apply(obj);
		final String suffix = getTableOptions().getTemporaryTableNameSuffix().apply(obj);
		builder.create()._add(" TEMP ").table().ifNotExists(getOptions().isCreateIfNotExists()).space()
				._add(getDialect().getTemporaryTableName(obj, prefix, suffix, false));
	}

	@Override
	protected void addUniqueConstraintDefinitions(final Table table, final BigQuerySqlBuilder builder) {
		table.getConstraints().getUniqueConstraints()
				.forEach(constraint -> BigQueryTableProperties.addPrimaryKey(constraint, builder));
	}

	@Override
	protected void addOption(final Table table, final BigQuerySqlBuilder builder) {
	}
}
