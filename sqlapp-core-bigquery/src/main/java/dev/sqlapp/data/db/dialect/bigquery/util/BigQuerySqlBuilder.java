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
		final String rawType = column.getSpecifics()
				.get(dev.sqlapp.data.db.dialect.bigquery.metadata.BigQueryColumnReader.RAW_DATA_TYPE);
		if (!CommonUtils.isEmpty(rawType)) {
			_add(rawType.trim());
			return instance();
		}
		if (column.getDataTypeName() != null) {
			final String trimmed = column.getDataTypeName().trim();
			final String upper = trimmed.toUpperCase(java.util.Locale.ROOT);
			if (upper.startsWith("STRUCT<") || upper.startsWith("RANGE<")) {
				_add(trimmed);
				return instance();
			}
			if (column.getArrayDimension() > 0 && upper.startsWith("ARRAY<")) {
				_add(trimmed);
				return instance();
			}
		}
		if (column.getArrayDimension() > 0) {
			final Column element = column.clone();
			element.setArrayDimension(0);
			_add("ARRAY<");
			typeDefinition(element);
			_add(">");
			return instance();
		}
		if (column.getDataType() != null) {
			final var dt = column.getDataType();
			if (dt == dev.sqlapp.data.db.datatype.DataType.VARCHAR
					|| dt == dev.sqlapp.data.db.datatype.DataType.NVARCHAR) {
				if (column.getLength() != null && column.getLength() > 0 && column.getLength() < Long.MAX_VALUE) {
					_add("STRING(")._add(column.getLength())._add(")");
				} else {
					_add("STRING");
				}
				return instance();
			}
			if (dt == dev.sqlapp.data.db.datatype.DataType.VARBINARY) {
				if (column.getLength() != null && column.getLength() > 0 && column.getLength() < Long.MAX_VALUE) {
					_add("BYTES(")._add(column.getLength())._add(")");
				} else {
					_add("BYTES");
				}
				return instance();
			}
			if (dt == dev.sqlapp.data.db.datatype.DataType.NUMERIC
					|| dt == dev.sqlapp.data.db.datatype.DataType.DECIMAL) {
				final String name = dt == dev.sqlapp.data.db.datatype.DataType.DECIMAL ? "BIGNUMERIC" : "NUMERIC";
				if (column.getLength() != null && column.getLength() > 0) {
					_add(name)._add("(")._add(column.getLength());
					if (column.getScale() != null && column.getScale() > 0) {
						_add(", ")._add(column.getScale());
					}
					_add(")");
				} else {
					_add(name);
				}
				return instance();
			}
		}
		return super.typeDefinition(column);
	}

	public static boolean isArrayColumn(final Column column) {
		if (column == null) {
			return false;
		}
		if (column.getArrayDimension() > 0) {
			return true;
		}
		final String rawType = column.getSpecifics()
				.get(dev.sqlapp.data.db.dialect.bigquery.metadata.BigQueryColumnReader.RAW_DATA_TYPE);
		if (!CommonUtils.isEmpty(rawType) && rawType.trim().toUpperCase(java.util.Locale.ROOT).startsWith("ARRAY<")) {
			return true;
		}
		final String typeName = column.getDataTypeName();
		return !CommonUtils.isEmpty(typeName)
				&& typeName.trim().toUpperCase(java.util.Locale.ROOT).startsWith("ARRAY<");
	}

	@Override
	public BigQuerySqlBuilder definition(final Column column, final boolean withRemarks) {
		typeDefinition(column);
		if (!CommonUtils.isEmpty(column.getCollation())) {
			space()._add("COLLATE ").sqlChar(column.getCollation());
		}
		if (!CommonUtils.isEmpty(column.getDefaultValue())) {
			space().default_().space()._add(column.getDefaultValue());
		}
		if (column.isNotNull() && !isArrayColumn(column)) {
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
