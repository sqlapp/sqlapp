/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.metadata;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.UniqueConstraintReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.UniqueConstraint;

/**
 * BigQuery Primary Key metadata reader using dataset-scoped
 * {@code INFORMATION_SCHEMA.TABLE_CONSTRAINTS} and {@code KEY_COLUMN_USAGE}.
 */
public class BigQueryUniqueConstraintReader extends UniqueConstraintReader {

	private record Identity(String catalog, String schema, String table, String name) {
	}

	public BigQueryUniqueConstraintReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<UniqueConstraint> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final Map<Identity, UniqueConstraint> map = new LinkedHashMap<>();
		try {
			final String catalogName = BigQueryMetadataSupport.resolveCatalog(connection, context);
			final List<String> schemas = BigQueryMetadataSupport.resolveSchemas(connection, context);
			final List<String> tableNames = BigQueryMetadataSupport.extractStrings(context, "tableName");
			for (String schemaName : schemas) {
				readSchemaConstraints(connection, catalogName, schemaName, tableNames, map);
			}
		} catch (SQLException e) {
			throw new RuntimeException("Failed to read BigQuery unique constraint metadata", e);
		}
		return new ArrayList<>(map.values());
	}

	private void readSchemaConstraints(final Connection connection, final String catalogName, final String schemaName,
			final List<String> tableNames, final Map<Identity, UniqueConstraint> map) throws SQLException {
		final String constraintsView = BigQueryMetadataSupport.informationSchemaView(catalogName, schemaName,
				"TABLE_CONSTRAINTS");
		final String keyUsageView = BigQueryMetadataSupport.informationSchemaView(catalogName, schemaName,
				"KEY_COLUMN_USAGE");
		final StringBuilder sql = new StringBuilder();
		sql.append("SELECT tc.table_catalog, tc.table_schema, tc.table_name, tc.constraint_name, ")
				.append("tc.constraint_type, tc.enforced, kcu.column_name, kcu.ordinal_position ")
				.append("FROM ").append(constraintsView).append(" tc ")
				.append("INNER JOIN ").append(keyUsageView).append(" kcu ")
				.append("ON tc.constraint_catalog = kcu.constraint_catalog ")
				.append("AND tc.constraint_schema = kcu.constraint_schema ")
				.append("AND tc.constraint_name = kcu.constraint_name ")
				.append("AND tc.table_name = kcu.table_name ")
				.append("WHERE tc.constraint_type IN ('PRIMARY KEY', 'UNIQUE')");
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
					final String type = rs.getString("constraint_type");
					final String enforced = rs.getString("enforced");
					final String colName = rs.getString("column_name");
					final Identity id = new Identity(cat, sch, tbl, name);
					final UniqueConstraint constraint = map.computeIfAbsent(id, k -> {
						final boolean isPk = "PRIMARY KEY".equalsIgnoreCase(type);
						final UniqueConstraint uc = new UniqueConstraint(name, isPk);
						uc.setCatalogName(cat);
						uc.setSchemaName(sch);
						uc.setTableName(tbl);
						uc.setEnforced("YES".equalsIgnoreCase(enforced));
						return uc;
					});
					constraint.getColumns().add(new ReferenceColumn(colName));
				}
			}
		}
	}
}
