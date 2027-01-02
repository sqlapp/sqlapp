/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.sql;

import dev.sqlapp.data.db.sql.MergeFactory;
import dev.sqlapp.data.db.sql.SqlSignature;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.AbstractSqlBuilder;

/**
 * BigQuery GoogleSQL {@code MERGE} factory.
 */
public class BigQueryMergeFactory extends MergeFactory {

	@Override
	protected void addOn(final Table table, final SqlSignature signature, final String target, final String source,
			final AbstractSqlBuilder<?> builder) {
		if (signature.getSelectedColumnsHolder().getKeyColumns().isEmpty()) {
			throw new IllegalArgumentException("BigQuery MERGE requires explicit matching key columns");
		}
		super.addOn(table, signature, target, source, builder);
	}

	@Override
	protected void addUsing(final Table table, final SqlSignature signature, final String alias,
			final AbstractSqlBuilder<?> builder) {
		// BigQuery MERGE names each source expression inside USING (SELECT ... AS col).
		builder.using().space().brackets(true, () -> {
			builder.select();
			int i = 0;
			for (var col : table.getColumns()) {
				if (isFormulaColumn(col)) {
					continue;
				}
				builder.lineBreak().comma(i++ > 0).space()._add(getValueDefinitionForMerge(col)).space().as().space()
						.name(col);
			}
		}).space().as().space()._add(alias);
	}
}
