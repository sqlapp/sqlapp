/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.metadata;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ArgumentRoutine;
import dev.sqlapp.data.schemas.NamedArgument;
import dev.sqlapp.jdbc.sql.ParameterDirection;
import dev.sqlapp.util.CommonUtils;

/**
 * Shared helpers for querying dataset-scoped BigQuery {@code INFORMATION_SCHEMA}
 * views without per-object N+1 queries.
 */
final class BigQueryMetadataSupport {

	private BigQueryMetadataSupport() {
	}

	/**
	 * Resolves the list of target dataset names (schemas) from the context or JDBC
	 * metadata.
	 */
	static List<String> resolveSchemas(final Connection connection, final ParametersContext context)
			throws SQLException {
		final Set<String> schemas = new LinkedHashSet<>();
		if (context != null) {
			collectStrings(context.get("schemaName"), schemas);
		}
		if (!schemas.isEmpty()) {
			return new ArrayList<>(schemas);
		}
		final String catalogName = firstString(context == null ? null : context.get("catalogName"));
		final DatabaseMetaData meta = connection.getMetaData();
		try (ResultSet rs = meta.getSchemas(catalogName, null)) {
			while (rs.next()) {
				final String schema = rs.getString("TABLE_SCHEM");
				if (!CommonUtils.isEmpty(schema)) {
					schemas.add(schema);
				}
			}
		}
		return new ArrayList<>(schemas);
	}

	static String resolveCatalog(final Connection connection, final ParametersContext context) throws SQLException {
		final String catalogName = firstString(context == null ? null : context.get("catalogName"));
		if (!CommonUtils.isEmpty(catalogName)) {
			return catalogName;
		}
		try {
			final String current = connection.getCatalog();
			if (!CommonUtils.isEmpty(current)) {
				return current;
			}
		} catch (SQLException e) {
			// Some driver versions return null or throw when no default catalog is set.
		}
		return null;
	}

	/**
	 * Builds a safely backtick-quoted {@code INFORMATION_SCHEMA} view reference for
	 * a dataset.
	 */
	static String informationSchemaView(final String catalogName, final String schemaName, final String viewName) {
		if (CommonUtils.isEmpty(schemaName)) {
			throw new IllegalArgumentException("BigQuery INFORMATION_SCHEMA queries require a dataset (schema) name");
		}
		final StringBuilder sb = new StringBuilder();
		if (!CommonUtils.isEmpty(catalogName)) {
			sb.append(quoteIdentifier(catalogName)).append('.');
		}
		sb.append(quoteIdentifier(schemaName)).append(".INFORMATION_SCHEMA.").append(viewName);
		return sb.toString();
	}

	static String quoteIdentifier(final String identifier) {
		return "`" + identifier.replace("\\", "\\\\").replace("`", "\\`") + "`";
	}

	static List<String> extractStrings(final ParametersContext context, final String key) {
		final Set<String> values = new LinkedHashSet<>();
		if (context != null) {
			collectStrings(context.get(key), values);
		}
		return new ArrayList<>(values);
	}

	static String firstString(final Object value) {
		if (value == null) {
			return null;
		}
		if (value instanceof String s) {
			return CommonUtils.isEmpty(s) ? null : s;
		}
		if (value instanceof Collection<?> c) {
			for (Object item : c) {
				final String s = firstString(item);
				if (s != null) {
					return s;
				}
			}
		}
		if (value instanceof String[] arr) {
			for (String item : arr) {
				if (!CommonUtils.isEmpty(item)) {
					return item;
				}
			}
		}
		return null;
	}

	private static void collectStrings(final Object value, final Set<String> out) {
		if (value == null) {
			return;
		}
		if (value instanceof String s) {
			if (!CommonUtils.isEmpty(s)) {
				out.add(s);
			}
		} else if (value instanceof Collection<?> c) {
			for (Object item : c) {
				collectStrings(item, out);
			}
		} else if (value instanceof String[] arr) {
			for (String item : arr) {
				if (!CommonUtils.isEmpty(item)) {
					out.add(item);
				}
			}
		}
	}

	/**
	 * Unquotes a GoogleSQL string literal returned by {@code TABLE_OPTIONS} (e.g.
	 * {@code "Order table"} or {@code """line1\nline2"""}).
	 */
	static String unquoteOptionString(final String raw) {
		if (raw == null) {
			return null;
		}
		final String trimmed = raw.trim();
		String body;
		if ((trimmed.startsWith("\"\"\"") && trimmed.endsWith("\"\"\"") && trimmed.length() >= 6)
				|| (trimmed.startsWith("'''") && trimmed.endsWith("'''") && trimmed.length() >= 6)) {
			body = trimmed.substring(3, trimmed.length() - 3);
		} else if ((trimmed.startsWith("\"") && trimmed.endsWith("\"") && trimmed.length() >= 2)
				|| (trimmed.startsWith("'") && trimmed.endsWith("'") && trimmed.length() >= 2)) {
			body = trimmed.substring(1, trimmed.length() - 1);
		} else {
			return trimmed;
		}
		final StringBuilder out = new StringBuilder(body.length());
		for (int i = 0; i < body.length(); i++) {
			final char c = body.charAt(i);
			if (c == '\\' && i + 1 < body.length()) {
				final char next = body.charAt(++i);
				switch (next) {
				case 'n':
					out.append('\n');
					break;
				case 'r':
					out.append('\r');
					break;
				case 't':
					out.append('\t');
					break;
				case '\\':
					out.append('\\');
					break;
				case '"':
					out.append('"');
					break;
				case '\'':
					out.append('\'');
					break;
				case 'a':
					out.append('\u0007');
					break;
				case 'b':
					out.append('\b');
					break;
				case 'f':
					out.append('\f');
					break;
				case 'v':
					out.append('\u000b');
					break;
				case 'x', 'X':
					i = appendCodePoint(out, body, i, 1, 2, 16);
					break;
				case 'u':
					i = appendCodePoint(out, body, i, 1, 4, 16);
					break;
				case 'U':
					i = appendCodePoint(out, body, i, 1, 8, 16);
					break;
				case '0', '1', '2', '3':
					i = appendCodePoint(out, body, i, 0, 3, 8);
					break;
				default:
					out.append(next);
					break;
				}
			} else {
				out.append(c);
			}
		}
		return out.toString();
	}

	/** Decodes a numeric escape and returns the index of its last character. */
	private static int appendCodePoint(final StringBuilder out, final String body, final int index, final int skip,
			final int digits, final int radix) {
		final int end = index + skip + digits;
		if (end > body.length()) {
			throw new IllegalArgumentException("Incomplete escape in a BigQuery string literal: " + body);
		}
		out.appendCodePoint(Integer.parseInt(body.substring(index + skip, end), radix));
		return end - 1;
	}

	/**
	 * Appends an {@code AND col IN (?, ?)} clause and collects bind parameters when
	 * filter values are present.
	 */
	static void appendInFilter(final StringBuilder sql, final String columnExpr, final List<String> values,
			final List<Object> params) {
		if (values == null || values.isEmpty()) {
			return;
		}
		sql.append(" AND ").append(columnExpr).append(" IN (");
		for (int i = 0; i < values.size(); i++) {
			if (i > 0) {
				sql.append(", ");
			}
			sql.append('?');
			params.add(values.get(i));
		}
		sql.append(')');
	}

	/**
	 * Reads routine parameters for a dataset in one set-based query from
	 * {@code INFORMATION_SCHEMA.PARAMETERS} and attaches them to matching routines.
	 */
	static <T extends ArgumentRoutine<?>> void loadRoutineArguments(final Connection connection, final Dialect dialect,
			final String catalogName, final String schemaName, final List<T> routines) throws SQLException {
		if (routines == null || routines.isEmpty()) {
			return;
		}
		final Map<String, T> bySpecific = new LinkedHashMap<>();
		for (T routine : routines) {
			final String key = !CommonUtils.isEmpty(routine.getSpecificName()) ? routine.getSpecificName()
					: routine.getName();
			if (!CommonUtils.isEmpty(key)) {
				bySpecific.put(key, routine);
			}
		}
		if (bySpecific.isEmpty()) {
			return;
		}
		final String paramsView = informationSchemaView(catalogName, schemaName, "PARAMETERS");
		final StringBuilder sql = new StringBuilder();
		sql.append("SELECT specific_name, ordinal_position, parameter_mode, parameter_name, data_type ")
				.append("FROM ").append(paramsView).append(" WHERE ordinal_position > 0");
		final List<Object> bindParams = new ArrayList<>();
		appendInFilter(sql, "specific_name", new ArrayList<>(bySpecific.keySet()), bindParams);
		sql.append(" ORDER BY specific_name, ordinal_position");
		try (PreparedStatement ps = connection.prepareStatement(sql.toString())) {
			for (int i = 0; i < bindParams.size(); i++) {
				ps.setObject(i + 1, bindParams.get(i));
			}
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					final T routine = bySpecific.get(rs.getString("specific_name"));
					if (routine == null) {
						continue;
					}
					final NamedArgument arg = new NamedArgument(rs.getString("parameter_name"));
					final String mode = rs.getString("parameter_mode");
					if ("OUT".equalsIgnoreCase(mode)) {
						arg.setDirection(ParameterDirection.Output);
					} else if ("INOUT".equalsIgnoreCase(mode)) {
						arg.setDirection(ParameterDirection.Inout);
					} else {
						arg.setDirection(ParameterDirection.Input);
					}
					final String dataType = rs.getString("data_type");
					applyRoutineDataType(dialect, arg, dataType);
					routine.getArguments().add(arg);
				}
			}
		}
	}

	static void applyRoutineDataType(final Dialect dialect,
			final dev.sqlapp.data.schemas.properties.DataTypeSetProperties<?> target, final String productDataType) {
		if (CommonUtils.isEmpty(productDataType)) {
			return;
		}
		final String trimmed = productDataType.trim();
		final String upper = trimmed.toUpperCase(Locale.ROOT);
		if (upper.startsWith("STRUCT<")) {
			target.setDataType(DataType.STRUCT);
			target.setDataTypeName(trimmed);
		} else if (upper.startsWith("ARRAY<STRUCT<")) {
			target.setDataType(DataType.STRUCT);
			target.setArrayDimension(1);
			target.setDataTypeName(trimmed);
		} else if (upper.startsWith("RANGE<")) {
			target.setDataType(DataType.OTHER);
			target.setDataTypeName(trimmed);
		} else if (upper.startsWith("ARRAY<RANGE<")) {
			target.setDataType(DataType.OTHER);
			target.setArrayDimension(1);
			target.setDataTypeName(trimmed);
		} else {
			dialect.setDbType(trimmed, null, null, target);
		}
	}
}
