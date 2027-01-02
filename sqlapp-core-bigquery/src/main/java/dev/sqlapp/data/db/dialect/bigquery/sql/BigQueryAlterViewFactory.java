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
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.View;
import dev.sqlapp.util.CommonUtils;

/**
 * BigQuery {@code ALTER VIEW} / {@code CREATE OR REPLACE VIEW} factory.
 */
public class BigQueryAlterViewFactory extends BigQueryCreateViewFactory {

	@Override
	public List<SqlOperation> createSql(final View obj) {
		final BigQuerySqlBuilder builder = createSqlBuilder();
		builder.create().or().replace().view().space().name(obj, getOptions().isDecorateSchemaName());
		if (!CommonUtils.isEmpty(obj.getRemarks())) {
			builder.space().options()._add("(description=").sqlChar(obj.getRemarks())._add(")");
		}
		builder.space().as().lineBreak()._add(obj.getStatement());
		final List<SqlOperation> result = new ArrayList<>();
		add(result, createOperation(builder.toString(), SqlType.ALTER, obj));
		return result;
	}

	@Override
	public List<SqlOperation> createDiffSql(final DbObjectDifference difference) {
		if (!(difference.getOriginal() instanceof View original) || !(difference.getTarget() instanceof View target)) {
			throw new IllegalArgumentException("BigQuery ALTER VIEW requires original and target View models");
		}
		final boolean statementChanged = !Objects.equals(original.getStatement(), target.getStatement());
		final boolean remarksChanged = !Objects.equals(original.getRemarks(), target.getRemarks());
		if (!statementChanged && !remarksChanged) {
			return List.of();
		}
		if (statementChanged) {
			return createSql(target);
		}
		final BigQuerySqlBuilder builder = createSqlBuilder();
		builder.alter().view().space().name(target, getOptions().isDecorateSchemaName())
				.space().set().space().options()._add("(description=");
		if (CommonUtils.isEmpty(target.getRemarks())) {
			builder._add("NULL");
		} else {
			builder.sqlChar(target.getRemarks());
		}
		builder._add(")");
		final List<SqlOperation> result = new ArrayList<>();
		add(result, createOperation(builder.toString(), SqlType.ALTER, original, target));
		return result;
	}
}
