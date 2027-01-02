/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.metadata;

import static dev.sqlapp.util.CommonUtils.list;
import static dev.sqlapp.util.CommonUtils.tripleKeyMap;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.ColumnPair;
import dev.sqlapp.data.db.metadata.ForeignKeyConstraintReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.util.FlexList;
import dev.sqlapp.util.TripleKeyMap;

/**
 * BigQuery Foreign Key metadata reader using dataset-scoped
 * {@code INFORMATION_SCHEMA.TABLE_CONSTRAINTS}, {@code KEY_COLUMN_USAGE}, and
 * {@code CONSTRAINT_COLUMN_USAGE}.
 */
public class BigQueryForeignKeyConstraintReader extends ForeignKeyConstraintReader {

	private record Identity(String catalog, String schema, String table, String name) {
	}

	public BigQueryForeignKeyConstraintReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<ForeignKeyConstraint> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final Map<Identity, ForeignKeyConstraint> map = new LinkedHashMap<>();
		final TripleKeyMap<String, String, String, FlexList<ColumnPair>> tColMap = tripleKeyMap();
		try {
			final String catalogName = BigQueryMetadataSupport.resolveCatalog(connection, context);
			final List<String> schemas = BigQueryMetadataSupport.resolveSchemas(connection, context);
			final List<String> tableNames = BigQueryMetadataSupport.extractStrings(context, "tableName");
			for (String schemaName : schemas) {
				readSchemaForeignKeys(connection, catalogName, schemaName, tableNames, map, tColMap);
			}
		} catch (SQLException e) {
			throw new RuntimeException("Failed to read BigQuery foreign key constraint metadata", e);
		}
		final List<ForeignKeyConstraint> result = list(map.values());
		setForeignKeyConstraintColumns(tColMap, result);
		return result;
	}

	private void readSchemaForeignKeys(final Connection connection, final String catalogName, final String schemaName,
			final List<String> tableNames, final Map<Identity, ForeignKeyConstraint> map,
			final TripleKeyMap<String, String, String, FlexList<ColumnPair>> tColMap) throws SQLException {
		final String constraintsView = BigQueryMetadataSupport.informationSchemaView(catalogName, schemaName,
				"TABLE_CONSTRAINTS");
		final String keyUsageView = BigQueryMetadataSupport.informationSchemaView(catalogName, schemaName,
				"KEY_COLUMN_USAGE");
		final String refUsageView = BigQueryMetadataSupport.informationSchemaView(catalogName, schemaName,
				"CONSTRAINT_COLUMN_USAGE");
		final StringBuilder sql = new StringBuilder();
		sql.append("SELECT tc.table_catalog, tc.table_schema, tc.table_name, tc.constraint_name, tc.enforced, ")
				.append("kcu.column_name, kcu.ordinal_position, ")
				.append("ccu.table_catalog AS referenced_table_catalog, ")
				.append("ccu.table_schema AS referenced_table_schema, ")
				.append("ccu.table_name AS referenced_table_name, ")
				.append("ccu.column_name AS referenced_column_name ")
				.append("FROM ").append(constraintsView).append(" tc ")
				.append("INNER JOIN ").append(keyUsageView).append(" kcu ")
				.append("ON tc.constraint_catalog = kcu.constraint_catalog ")
				.append("AND tc.constraint_schema = kcu.constraint_schema ")
				.append("AND tc.constraint_name = kcu.constraint_name ")
				.append("AND tc.table_name = kcu.table_name ")
				.append("INNER JOIN ").append(refUsageView).append(" ccu ")
				.append("ON tc.constraint_catalog = ccu.constraint_catalog ")
				.append("AND tc.constraint_schema = ccu.constraint_schema ")
				.append("AND tc.constraint_name = ccu.constraint_name ")
				.append("WHERE tc.constraint_type = 'FOREIGN KEY'");
		final List<Object> params = new ArrayList<>();
		BigQueryMetadataSupport.appendInFilter(sql, "tc.table_name", tableNames, params);
		sql.append(" ORDER BY tc.table_schema, tc.table_name, tc.constraint_name, kcu.ordinal_position");
		try (PreparedStatement ps = connection.prepareStatement(sql.toString())) {
			for (int i = 0; i < params.size(); i++) {
				ps.setObject(i + 1, params.get(i));
			}
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					final String cat = rs.getString("table_catalog");
					final String sch = rs.getString("table_schema");
					final String tbl = rs.getString("table_name");
					final String name = rs.getString("constraint_name");
					final String enforced = rs.getString("enforced");
					final Identity id = new Identity(cat, sch, tbl, name);
					map.computeIfAbsent(id, k -> {
						final ForeignKeyConstraint fk = new ForeignKeyConstraint(name);
						fk.setCatalogName(cat);
						fk.setSchemaName(sch);
						fk.setTableName(tbl);
						fk.setEnforced("YES".equalsIgnoreCase(enforced));
						return fk;
					});
					FlexList<ColumnPair> pairs = tColMap.get(cat, sch, name);
					if (pairs == null) {
						pairs = new FlexList<>();
						tColMap.put(cat, sch, name, pairs);
					}
					final ColumnPair pair = new ColumnPair();
					pair.columnName = rs.getString("column_name");
					pair.refCatalogName = rs.getString("referenced_table_catalog");
					pair.refSchemaName = rs.getString("referenced_table_schema");
					pair.refTableName = rs.getString("referenced_table_name");
					pair.refColumnName = rs.getString("referenced_column_name");
					pairs.add(pair);
				}
			}
		}
	}
}
