/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.sql;

import dev.sqlapp.data.db.sql.DeleteAllTableFactory;
import dev.sqlapp.data.db.sql.SqlSignature;
import dev.sqlapp.data.db.sql.UpdateTableFactory;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.AbstractSqlBuilder;

/**
 * {@code DELETE} and {@code UPDATE} of all rows. BigQuery rejects both without a
 * {@code WHERE} clause.
 */
public final class BigQueryAllRowsFactories {

	private BigQueryAllRowsFactories() {
	}

	public static class Delete extends DeleteAllTableFactory {
		@Override
		protected void addDeleteFromTable(final Table obj, final AbstractSqlBuilder<?> builder) {
			super.addDeleteFromTable(obj, builder);
			if (getTableOptions().getDeleteAllCondition() == null) {
				builder.lineBreak()._add("WHERE TRUE");
			}
		}
	}

	public static class Update extends UpdateTableFactory {
		@Override
		protected void addKeyColumnsCondition(final Table obj, final SqlSignature sqlSignature,
				final AbstractSqlBuilder<?> builder) {
			if (getTableOptions().getUpdateAllCondition() == null) {
				builder.lineBreak()._add("WHERE TRUE");
			} else {
				super.addKeyColumnsCondition(obj, sqlSignature, builder);
			}
		}
	}
}
