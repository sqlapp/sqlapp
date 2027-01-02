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
import dev.sqlapp.data.db.dialect.bigquery.sql.BigQueryTableProperties;
import dev.sqlapp.data.db.metadata.CheckConstraintReader;
import dev.sqlapp.data.db.metadata.ColumnReader;
import dev.sqlapp.data.db.metadata.ExcludeConstraintReader;
import dev.sqlapp.data.db.metadata.ForeignKeyConstraintReader;
import dev.sqlapp.data.db.metadata.IndexReader;
import dev.sqlapp.data.db.metadata.TableReader;
import dev.sqlapp.data.db.metadata.UniqueConstraintReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.CommonUtils;

/**
 * BigQuery Table metadata reader using dataset-scoped
 * {@code INFORMATION_SCHEMA.TABLES} and {@code TABLE_OPTIONS}.
 */
public class BigQueryTableReader extends TableReader {

	protected BigQueryTableReader(final Dialect dialect) {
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
				readSchemaTables(connection, catalogName, schemaName, tableNames, result);
			}
		} catch (SQLException e) {
			throw new RuntimeException("Failed to read BigQuery table metadata", e);
		}
		return result;
	}

	private void readSchemaTables(final Connection connection, final String catalogName, final String schemaName,
			final List<String> tableNames, final List<Table> result) throws SQLException {
		final String tablesView = BigQueryMetadataSupport.informationSchemaView(catalogName, schemaName, "TABLES");
		final String optionsView = BigQueryMetadataSupport.informationSchemaView(catalogName, schemaName,
				"TABLE_OPTIONS");
		final StringBuilder sql = new StringBuilder();
		sql.append("SELECT t.table_catalog, t.table_schema, t.table_name, t.table_type, t.ddl, o.option_name, o.option_value ")
				.append("FROM ").append(tablesView).append(" t ")
				.append("LEFT JOIN ").append(optionsView).append(" o ")
				.append("ON t.table_catalog = o.table_catalog ")
				.append("AND t.table_schema = o.table_schema ")
				.append("AND t.table_name = o.table_name ")
				.append("WHERE t.table_type IN ('BASE TABLE', 'CLONE', 'SNAPSHOT', 'EXTERNAL')");
		final List<Object> params = new ArrayList<>();
		BigQueryMetadataSupport.appendInFilter(sql, "t.table_name", tableNames, params);
		sql.append(" ORDER BY t.table_schema, t.table_name, o.option_name");
		final List<Table> schemaTables = list();
		try (PreparedStatement ps = connection.prepareStatement(sql.toString())) {
			for (int i = 0; i < params.size(); i++) {
				ps.setObject(i + 1, params.get(i));
			}
			try (ResultSet rs = ps.executeQuery()) {
				Table current = null;
				while (rs.next()) {
					// One row per option, and one row for a table without options.
					if (current != null && current.getName().equals(rs.getString("table_name"))) {
						applyOption(current, rs.getString("option_name"), rs.getString("option_value"));
						continue;
					}
					final Table table = createTable(rs.getString("table_name"));
					table.setDialect(getDialect());
					table.setCatalogName(rs.getString("table_catalog"));
					table.setSchemaName(rs.getString("table_schema"));
					final String tableType = rs.getString("table_type");
					if (!CommonUtils.isEmpty(tableType)) {
						table.getSpecifics().put(BigQueryTableProperties.TABLE_TYPE, tableType);
					}
					final String ddl = rs.getString("ddl");
					if (!CommonUtils.isEmpty(ddl)) {
						table.setDefinition(ddl);
						dev.sqlapp.data.db.dialect.bigquery.util.BigQueryDdlParser.enrich(table, ddl);
					}
					applyOption(table, rs.getString("option_name"), rs.getString("option_value"));
					schemaTables.add(table);
					current = table;
				}
			}
		}
		loadActivePartitions(connection, catalogName, schemaName, schemaTables);
		result.addAll(schemaTables);
	}

	static void applyOption(final Table table, final String name, final String value) {
		if (CommonUtils.isEmpty(name) || CommonUtils.isEmpty(value)) {
			return;
		}
		if ("description".equals(name)) {
			table.setRemarks(BigQueryMetadataSupport.unquoteOptionString(value));
		} else {
			table.getSpecifics().put(BigQueryTableProperties.OPTION_PREFIX + name, value);
		}
	}

	private void loadActivePartitions(final Connection connection, final String catalogName, final String schemaName,
			final List<Table> tables) throws SQLException {
		final java.util.Map<String, Table> partitioned = new java.util.LinkedHashMap<>();
		for (Table table : tables) {
			if (!CommonUtils.isEmpty(
					table.getSpecifics().get(dev.sqlapp.data.db.dialect.bigquery.sql.BigQueryCreateTableFactory.PARTITION_BY))) {
				partitioned.put(table.getName(), table);
			}
		}
		if (partitioned.isEmpty()) {
			return;
		}
		final String partitionsView = BigQueryMetadataSupport.informationSchemaView(catalogName, schemaName,
				"PARTITIONS");
		final StringBuilder sql = new StringBuilder();
		sql.append("SELECT table_name, partition_id FROM ").append(partitionsView)
				.append(" WHERE partition_id IS NOT NULL");
		final List<Object> params = new ArrayList<>();
		BigQueryMetadataSupport.appendInFilter(sql, "table_name", new ArrayList<>(partitioned.keySet()), params);
		sql.append(" ORDER BY table_name, partition_id");
		final java.util.Map<String, List<String>> idsByTable = new java.util.LinkedHashMap<>();
		try (PreparedStatement ps = connection.prepareStatement(sql.toString())) {
			for (int i = 0; i < params.size(); i++) {
				ps.setObject(i + 1, params.get(i));
			}
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					idsByTable.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(rs.getString(2));
				}
			}
		}
		for (java.util.Map.Entry<String, List<String>> entry : idsByTable.entrySet()) {
			final Table table = partitioned.get(entry.getKey());
			if (table != null && !entry.getValue().isEmpty()) {
				table.getSpecifics().put(
						dev.sqlapp.data.db.dialect.bigquery.partition.BigQueryPartitionInspector.ACTIVE_PARTITIONS_KEY,
						String.join("\n", entry.getValue()));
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
	protected UniqueConstraintReader newUniqueConstraintReader() {
		return new BigQueryUniqueConstraintReader(getDialect());
	}

	@Override
	protected CheckConstraintReader newCheckConstraintReader() {
		return null;
	}

	@Override
	protected ForeignKeyConstraintReader newForeignKeyConstraintReader() {
		return new BigQueryForeignKeyConstraintReader(getDialect());
	}

	@Override
	protected ExcludeConstraintReader newExcludeConstraintReader() {
		return null;
	}
}
