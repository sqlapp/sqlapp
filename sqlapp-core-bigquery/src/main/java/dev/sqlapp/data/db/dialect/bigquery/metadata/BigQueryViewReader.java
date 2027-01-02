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

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.bigquery.sql.BigQueryCreateViewFactory;
import dev.sqlapp.data.db.dialect.bigquery.util.BigQueryDdlParser;
import dev.sqlapp.data.db.metadata.ColumnReader;
import dev.sqlapp.data.db.metadata.ExcludeConstraintReader;
import dev.sqlapp.data.db.metadata.IndexReader;
import dev.sqlapp.data.db.metadata.ViewReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.CommonUtils;

/**
 * BigQuery View metadata reader using dataset-scoped
 * {@code INFORMATION_SCHEMA.VIEWS} and {@code TABLES}.
 */
public class BigQueryViewReader extends ViewReader {

	protected BigQueryViewReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Table> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<Table> result = list();
		try {
			final String catalogName = BigQueryMetadataSupport.resolveCatalog(connection, context);
			final List<String> schemas = BigQueryMetadataSupport.resolveSchemas(connection, context);
			final List<String> tableNames = BigQueryMetadataSupport.extractStrings(context, "tableName");
			for (String schemaName : schemas) {
				readSchemaViews(connection, catalogName, schemaName, tableNames, result);
			}
		} catch (SQLException e) {
			throw new RuntimeException("Failed to read BigQuery view metadata", e);
		}
		return result;
	}

	private void readSchemaViews(final Connection connection, final String catalogName, final String schemaName,
			final List<String> tableNames, final List<Table> result) throws SQLException {
		final String viewsView = BigQueryMetadataSupport.informationSchemaView(catalogName, schemaName, "VIEWS");
		final String tablesView = BigQueryMetadataSupport.informationSchemaView(catalogName, schemaName, "TABLES");
		final String optionsView = BigQueryMetadataSupport.informationSchemaView(catalogName, schemaName,
				"TABLE_OPTIONS");
		final StringBuilder sql = new StringBuilder();
		sql.append("SELECT v.table_catalog, v.table_schema, v.table_name, v.view_definition, t.ddl, ")
				.append("o.option_value AS description ")
				.append("FROM ").append(viewsView).append(" v ")
				.append("LEFT JOIN ").append(tablesView).append(" t ")
				.append("ON v.table_catalog = t.table_catalog ")
				.append("AND v.table_schema = t.table_schema ")
				.append("AND v.table_name = t.table_name ")
				.append("LEFT JOIN ").append(optionsView).append(" o ")
				.append("ON v.table_catalog = o.table_catalog ")
				.append("AND v.table_schema = o.table_schema ")
				.append("AND v.table_name = o.table_name ")
				.append("AND o.option_name = 'description' ")
				.append("WHERE 1=1");
		final List<Object> params = new ArrayList<>();
		BigQueryMetadataSupport.appendInFilter(sql, "v.table_name", tableNames, params);
		sql.append(" ORDER BY v.table_schema, v.table_name");
		try (PreparedStatement ps = connection.prepareStatement(sql.toString())) {
			for (int i = 0; i < params.size(); i++) {
				ps.setObject(i + 1, params.get(i));
			}
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					final Table view = createTable(rs.getString("table_name"));
					view.setDialect(getDialect());
					view.setCatalogName(rs.getString("table_catalog"));
					view.setSchemaName(rs.getString("table_schema"));
					final String query = rs.getString("view_definition");
					if (!CommonUtils.isEmpty(query)) {
						view.setStatement(query);
					}
					final String ddl = rs.getString("ddl");
					if (!CommonUtils.isEmpty(ddl)) {
						view.setDefinition(ddl);
						if (BigQueryDdlParser.hasViewColumnList(ddl)) {
							view.getSpecifics().put(BigQueryCreateViewFactory.COLUMN_LIST, "YES");
						}
					}
					final String desc = BigQueryMetadataSupport.unquoteOptionString(rs.getString("description"));
					if (!CommonUtils.isEmpty(desc)) {
						view.setRemarks(desc);
					}
					result.add(view);
				}
			}
		}
	}

	@Override
	protected ColumnReader newColumnReader() {
		return new BigQueryColumnReader(getDialect());
	}

	@Override
	protected IndexReader newIndexReader() {
		return null;
	}

	@Override
	protected ExcludeConstraintReader newExcludeConstraintReader() {
		return null;
	}
}
