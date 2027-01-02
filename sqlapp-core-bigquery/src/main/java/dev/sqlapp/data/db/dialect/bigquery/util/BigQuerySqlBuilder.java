/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.util;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.NamedArgument;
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
		final String rawType = rawType(column);
		if (rawType != null) {
			_add(rawType);
			return instance();
		}
		if (column.getDataTypeName() != null && hasTypeText(column)) {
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
			final String fallback = fallbackTypeName(dt);
			if (fallback != null) {
				_add(fallback);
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
				final String name = numericTypeName(column, dt);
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

	/**
	 * The type text as BigQuery reported it, which keeps the case of field names.
	 * It is used only while the model still describes that type.
	 */
	private static String rawType(final Column column) {
		final String rawType = column.getSpecifics()
				.get(dev.sqlapp.data.db.dialect.bigquery.metadata.BigQueryColumnReader.RAW_DATA_TYPE);
		if (CommonUtils.isEmpty(rawType)) {
			return null;
		}
		if (!hasTypeText(column)) {
			return null;
		}
		final String typeName = column.getDataTypeName();
		if (!CommonUtils.isEmpty(typeName) && !compactType(typeName).equals(compactType(rawType))) {
			return null;
		}
		return rawType.trim();
	}

	/** Whether the type is known by its text only. A scalar type keeps no text. */
	private static boolean hasTypeText(final Column column) {
		final var dt = column.getDataType();
		return dt == null || dt == dev.sqlapp.data.db.datatype.DataType.STRUCT
				|| dt == dev.sqlapp.data.db.datatype.DataType.OTHER;
	}

	private static String compactType(final String type) {
		return type.replaceAll("\\s+", "").toUpperCase(java.util.Locale.ROOT);
	}

	/** Types of other databases that the registered types do not cover. */
	private static String fallbackTypeName(final dev.sqlapp.data.db.datatype.DataType dataType) {
		return switch (dataType) {
		case FLOAT -> "FLOAT64";
		case SMALLMONEY, MONEY -> "NUMERIC";
		case DECIMALFLOAT -> "BIGNUMERIC";
		case LONGVARBINARY, BLOB -> "BYTES";
		case ENUM, SET -> "STRING";
		default -> null;
		};
	}

	/**
	 * {@code NUMERIC} holds 29 integer and 9 fractional digits, {@code BIGNUMERIC}
	 * 38 and 38. A wider {@code NUMERIC} of another database becomes
	 * {@code BIGNUMERIC}.
	 */
	private static String numericTypeName(final Column column, final dev.sqlapp.data.db.datatype.DataType dataType) {
		final long precision = column.getLength() == null ? 0 : column.getLength();
		final int scale = column.getScale() == null ? 0 : Math.max(0, column.getScale());
		if (dataType == dev.sqlapp.data.db.datatype.DataType.NUMERIC && (precision <= 0 || fits(precision, scale, 29, 9))) {
			return "NUMERIC";
		}
		if (precision > 0 && !fits(precision, scale, 38, 38)) {
			throw new UnsupportedOperationException("BigQuery BIGNUMERIC holds at most 38 integer and 38 fractional digits: "
					+ column.getName() + " " + dataType + "(" + precision + ", " + scale + ")");
		}
		return "BIGNUMERIC";
	}

	private static boolean fits(final long precision, final int scale, final int integerDigits, final int maxScale) {
		return scale <= maxScale && precision >= scale && precision - scale <= integerDigits;
	}

	public static boolean isArrayColumn(final Column column) {
		if (column == null) {
			return false;
		}
		if (column.getArrayDimension() > 0) {
			return true;
		}
		final String rawType = rawType(column);
		if (rawType != null && rawType.toUpperCase(java.util.Locale.ROOT).startsWith("ARRAY<")) {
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
		final java.util.List<String> options = new java.util.ArrayList<>();
		if (withRemarks && !CommonUtils.isEmpty(column.getRemarks())) {
			options.add("description=" + getDialect().toStringLiteral(column.getRemarks()));
		}
		final String roundingMode = column.getSpecifics()
				.get(dev.sqlapp.data.db.dialect.bigquery.metadata.BigQueryColumnReader.ROUNDING_MODE);
		if (!CommonUtils.isEmpty(roundingMode)) {
			options.add("rounding_mode=" + getDialect().toStringLiteral(roundingMode));
		}
		if (!options.isEmpty()) {
			space().options()._add("(" + String.join(", ", options) + ")");
		}
		return instance();
	}

	public BigQuerySqlBuilder comment(final Column column) {
		if (!CommonUtils.isEmpty(column.getRemarks())) {
			space().options()._add("(description=").sqlChar(column.getRemarks())._add(")");
		}
		return instance();
	}

	/** GoogleSQL escapes a quote with a backslash; a doubled quote is a syntax error. */
	@Override
	public BigQuerySqlBuilder sqlChar(final String value) {
		if (value != null) {
			_add(getDialect().toStringLiteral(value));
		}
		return instance();
	}

	/** {@code [IN | OUT | INOUT] name type}. */
	@Override
	public BigQuerySqlBuilder argument(final NamedArgument argument) {
		if (argument.getDirection() != null
				&& argument.getDirection() != dev.sqlapp.jdbc.sql.ParameterDirection.Input) {
			_add(argument.getDirection() == dev.sqlapp.jdbc.sql.ParameterDirection.Output ? "OUT " : "INOUT ");
		}
		if (!CommonUtils.isEmpty(argument.getName())) {
			_add(getDialect().quote(argument.getName())).space();
		}
		return typeDefinition(argument);
	}

	public BigQuerySqlBuilder options() {
		return _add("OPTIONS");
	}
}
