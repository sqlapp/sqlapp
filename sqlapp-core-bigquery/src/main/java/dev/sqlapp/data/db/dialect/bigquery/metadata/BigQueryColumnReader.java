/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.ColumnReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.util.CommonUtils;

/**
 * BigQuery Column metadata reader using dataset-scoped
 * {@code INFORMATION_SCHEMA.COLUMNS} and {@code COLUMN_FIELD_PATHS}.
 */
public class BigQueryColumnReader extends ColumnReader {

	public static final String IS_PARTITIONING_COLUMN = "bigquery.is_partitioning_column";
	public static final String CLUSTERING_ORDINAL_POSITION = "bigquery.clustering_ordinal_position";
	public static final String ROUNDING_MODE = "bigquery.rounding_mode";
	public static final String RAW_DATA_TYPE = "bigquery.raw_data_type";

	public BigQueryColumnReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Column> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<Column> result = list();
		try {
			final String catalogName = BigQueryMetadataSupport.resolveCatalog(connection, context);
			final List<String> schemas = BigQueryMetadataSupport.resolveSchemas(connection, context);
			final List<String> tableNames = BigQueryMetadataSupport.extractStrings(context, "tableName");
			for (String schemaName : schemas) {
				readSchemaColumns(connection, catalogName, schemaName, tableNames, result);
			}
		} catch (SQLException e) {
			throw new RuntimeException("Failed to read BigQuery column metadata", e);
		}
		return result;
	}

	private void readSchemaColumns(final Connection connection, final String catalogName, final String schemaName,
			final List<String> tableNames, final List<Column> result) throws SQLException {
		final String columnsView = BigQueryMetadataSupport.informationSchemaView(catalogName, schemaName, "COLUMNS");
		final String fieldPathsView = BigQueryMetadataSupport.informationSchemaView(catalogName, schemaName,
				"COLUMN_FIELD_PATHS");
		final StringBuilder sql = new StringBuilder();
		sql.append("SELECT c.table_catalog, c.table_schema, c.table_name, c.column_name, c.ordinal_position, ")
				.append("c.is_nullable, c.data_type, c.column_default, c.is_partitioning_column, ")
				.append("c.clustering_ordinal_position, c.collation_name, c.rounding_mode, c.is_hidden, c.is_system_defined, p.description ")
				.append("FROM ").append(columnsView).append(" c ")
				.append("LEFT JOIN ").append(fieldPathsView).append(" p ")
				.append("ON c.table_catalog = p.table_catalog ")
				.append("AND c.table_schema = p.table_schema ")
				.append("AND c.table_name = p.table_name ")
				.append("AND c.column_name = p.column_name ")
				.append("AND p.field_path = c.column_name ")
				.append("WHERE (c.is_system_defined IS NULL OR c.is_system_defined <> 'YES')");
		final List<Object> params = new ArrayList<>();
		BigQueryMetadataSupport.appendInFilter(sql, "c.table_name", tableNames, params);
		sql.append(" ORDER BY c.table_schema, c.table_name, c.ordinal_position");
		try (PreparedStatement ps = connection.prepareStatement(sql.toString())) {
			for (int i = 0; i < params.size(); i++) {
				ps.setObject(i + 1, params.get(i));
			}
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					final Column column = new Column(rs.getString("column_name"));
					column.setCatalogName(rs.getString("table_catalog"));
					column.setSchemaName(rs.getString("table_schema"));
					column.setTableName(rs.getString("table_name"));
					final String nullable = rs.getString("is_nullable");
					column.setNullable(!"NO".equalsIgnoreCase(nullable));
					final String hidden = rs.getString("is_hidden");
					if ("YES".equalsIgnoreCase(hidden)) {
						column.setHidden(true);
					}
					final String dataType = rs.getString("data_type");
					applyDataType(column, dataType);
					final String defaultValue = rs.getString("column_default");
					if (!CommonUtils.isEmpty(defaultValue) && !"NULL".equalsIgnoreCase(defaultValue.trim())) {
						column.setDefaultValue(defaultValue);
					}
					final String collation = rs.getString("collation_name");
					if (!CommonUtils.isEmpty(collation) && !"NULL".equalsIgnoreCase(collation.trim())) {
						column.setCollation(collation);
					}
					final String description = rs.getString("description");
					if (!CommonUtils.isEmpty(description)) {
						column.setRemarks(description);
					}
					final String roundingMode = rs.getString("rounding_mode");
					if (!CommonUtils.isEmpty(roundingMode)) {
						column.getSpecifics().put(ROUNDING_MODE, roundingMode);
					}
					final String isPart = rs.getString("is_partitioning_column");
					if ("YES".equalsIgnoreCase(isPart)) {
						column.getSpecifics().put(IS_PARTITIONING_COLUMN, "YES");
					}
					final Object clusterOrd = rs.getObject("clustering_ordinal_position");
					if (clusterOrd != null) {
						column.getSpecifics().put(CLUSTERING_ORDINAL_POSITION, String.valueOf(clusterOrd));
					}
					result.add(column);
				}
			}
		}
	}

	void applyDataType(final Column column, final String productDataType) {
		if (CommonUtils.isEmpty(productDataType)) {
			return;
		}
		final String trimmed = productDataType.trim();
		final String upper = trimmed.toUpperCase(Locale.ROOT);
		if (upper.startsWith("STRUCT<")) {
			column.setDataType(DataType.STRUCT);
			column.setDataTypeName(trimmed);
			column.getSpecifics().put(RAW_DATA_TYPE, trimmed);
			return;
		}
		if (upper.startsWith("ARRAY<STRUCT<")) {
			column.setDataType(DataType.STRUCT);
			column.setArrayDimension(1);
			column.setDataTypeName(trimmed);
			column.getSpecifics().put(RAW_DATA_TYPE, trimmed);
			return;
		}
		if (upper.startsWith("RANGE<")) {
			column.setDataType(DataType.OTHER);
			column.setDataTypeName(trimmed);
			column.getSpecifics().put(RAW_DATA_TYPE, trimmed);
			return;
		}
		if (upper.startsWith("ARRAY<RANGE<")) {
			column.setDataType(DataType.OTHER);
			column.setArrayDimension(1);
			column.setDataTypeName(trimmed);
			column.getSpecifics().put(RAW_DATA_TYPE, trimmed);
			return;
		}
		getDialect().setDbType(trimmed, null, null, column);
	}
}
