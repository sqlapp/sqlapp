/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.util;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.properties.DataTypeProperties;
import dev.sqlapp.util.AbstractSqlBuilder;
import dev.sqlapp.util.CommonUtils;

/**
 * SQL builder for Google BigQuery (GoogleSQL).
 */
public class BigQuerySqlBuilder extends AbstractSqlBuilder<BigQuerySqlBuilder> {

	private static final long serialVersionUID = 1L;

	public BigQuerySqlBuilder(final Dialect dialect) {
		super(dialect);
	}

	@Override
	public BigQuerySqlBuilder typeDefinition(final DataTypeProperties<?> column) {
		if (column instanceof Column c) {
			return typeDefinition(c);
		}
		return super.typeDefinition(column);
	}

	@Override
	public BigQuerySqlBuilder typeDefinition(final Column column) {
		if (column.getDataTypeName() != null
				&& column.getDataTypeName().trim().toUpperCase(java.util.Locale.ROOT).startsWith("STRUCT<")) {
			_add(column.getDataTypeName().trim());
			return instance();
		}
		if (column.getArrayDimension() > 0 && column.getDataTypeName() != null
				&& column.getDataTypeName().trim().toUpperCase(java.util.Locale.ROOT).startsWith("ARRAY<")) {
			_add(column.getDataTypeName().trim());
			return instance();
		}
		if (column.getArrayDimension() > 0) {
			final Column element = column.clone();
			element.setArrayDimension(0);
			_add("ARRAY<");
			typeDefinition(element);
			_add(">");
			return instance();
		}
		if (column.getDataType() != null && column.getLength() != null && column.getLength() > 0
				&& column.getLength() < Long.MAX_VALUE) {
			if (column.getDataType() == dev.sqlapp.data.db.datatype.DataType.VARCHAR
					|| column.getDataType() == dev.sqlapp.data.db.datatype.DataType.NVARCHAR) {
				_add("STRING(")._add(column.getLength())._add(")");
				return instance();
			}
			if (column.getDataType() == dev.sqlapp.data.db.datatype.DataType.VARBINARY) {
				_add("BYTES(")._add(column.getLength())._add(")");
				return instance();
			}
		}
		return super.typeDefinition(column);
	}

	@Override
	public BigQuerySqlBuilder definition(final Column column, final boolean withRemarks) {
		typeDefinition(column);
		if (!CommonUtils.isEmpty(column.getDefaultValue())) {
			space().default_().space()._add(column.getDefaultValue());
		}
		if (column.isNotNull()) {
			space().not().null_();
		}
		if (withRemarks && !CommonUtils.isEmpty(column.getRemarks())) {
			comment(column);
		}
		return instance();
	}

	public BigQuerySqlBuilder comment(final Column column) {
		if (!CommonUtils.isEmpty(column.getRemarks())) {
			space().options()._add("(description=").sqlChar(column.getRemarks())._add(")");
		}
		return instance();
	}

	public BigQuerySqlBuilder options() {
		return _add("OPTIONS");
	}
}
