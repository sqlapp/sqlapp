/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.sql;

import dev.sqlapp.data.db.dialect.bigquery.util.BigQuerySqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateViewFactory;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.View;
import dev.sqlapp.util.CommonUtils;

/**
 * BigQuery {@code CREATE VIEW} factory.
 */
public class BigQueryCreateViewFactory extends AbstractCreateViewFactory<BigQuerySqlBuilder> {

	/** Specifics key of a view whose DDL names the columns. */
	public static final String COLUMN_LIST = "bigquery.view_column_list";

	/** Column names and descriptions are not part of the query of the view. */
	protected void addColumnList(final View obj, final BigQuerySqlBuilder builder) {
		if (obj.getColumns().isEmpty() || !"YES".equalsIgnoreCase(obj.getSpecifics().get(COLUMN_LIST))
				&& obj.getColumns().stream().allMatch(column -> CommonUtils.isEmpty(column.getRemarks()))) {
			return;
		}
		builder._add("(");
		int i = 0;
		for (Column column : obj.getColumns()) {
			builder._add(i++ > 0 ? ", " : "")._add(getDialect().quote(column.getName())).comment(column);
		}
		builder._add(")");
	}

	@Override
	protected void addCreateObject(final View obj, final BigQuerySqlBuilder builder) {
		builder.create().view().ifNotExists(getOptions().isCreateIfNotExists()).space()
				.name(obj, getOptions().isDecorateSchemaName());
		addColumnList(obj, builder);
		if (!CommonUtils.isEmpty(obj.getRemarks())) {
			builder.space().options()._add("(description=").sqlChar(obj.getRemarks())._add(")");
		}
		builder.space().as().lineBreak()._add(obj.getStatement());
	}
}
