/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import dev.sqlapp.data.db.dialect.bigquery.util.BigQuerySqlBuilder;
import dev.sqlapp.data.db.sql.AlterSchemaFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.util.CommonUtils;

/**
 * BigQuery {@code ALTER SCHEMA} (dataset) factory.
 */
public class BigQueryAlterSchemaFactory extends AlterSchemaFactory {

	@Override
	public List<SqlOperation> createDiffSql(final DbObjectDifference difference) {
		final List<SqlOperation> result = new ArrayList<>();
		if (difference.getOriginal() instanceof Schema original && difference.getTarget() instanceof Schema target
				&& !Objects.equals(original.getRemarks(), target.getRemarks())) {
			final BigQuerySqlBuilder builder = (BigQuerySqlBuilder) createSqlBuilder(getDialect());
			builder.alter().schema().space().name(target)
					.space().set().space().options()._add("(description=");
			if (CommonUtils.isEmpty(target.getRemarks())) {
				builder._add("NULL");
			} else {
				builder.sqlChar(target.getRemarks());
			}
			builder._add(")");
			add(result, createOperation(builder.toString(), SqlType.ALTER, original, target));
		}
		result.addAll(super.createDiffSql(difference));
		return result;
	}
}
