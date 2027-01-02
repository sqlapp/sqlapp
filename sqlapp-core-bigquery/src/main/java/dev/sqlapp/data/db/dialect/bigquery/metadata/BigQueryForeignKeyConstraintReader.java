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
		// The columns are matched by schema and name, so the table prefix has to stay until here.
		result.forEach(fk -> fk.setName(constraintName(fk.getTableName(), fk.getName())));
		return result;
	}

	/** BigQuery reports the constraint {@code fk1} of the table {@code t} as {@code t.fk1}. */
	static String constraintName(final String tableName, final String reportedName) {
		final String prefix = tableName + ".";
		return reportedName != null && reportedName.startsWith(prefix) ? reportedName.substring(prefix.length())
				: reportedName;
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
		sql.append("WITH fk_target AS ( ")
				.append("SELECT DISTINCT constraint_catalog, constraint_schema, constraint_name, ")
				.append("table_catalog AS ref_catalog, table_schema AS ref_schema, table_name AS ref_table ")
				.append("FROM ").append(refUsageView).append(" ) ")
				.append("SELECT tc.table_catalog, tc.table_schema, tc.table_name, tc.constraint_name, tc.enforced, ")
				.append("kcu.column_name, kcu.ordinal_position, ")
				.append("ft.ref_catalog AS referenced_table_catalog, ")
				.append("ft.ref_schema AS referenced_table_schema, ")
				.append("ft.ref_table AS referenced_table_name, ")
				.append("ref_kcu.column_name AS referenced_column_name ")
				.append("FROM ").append(constraintsView).append(" tc ")
				.append("INNER JOIN ").append(keyUsageView).append(" kcu ")
				.append("ON tc.constraint_catalog = kcu.constraint_catalog ")
				.append("AND tc.constraint_schema = kcu.constraint_schema ")
				.append("AND tc.constraint_name = kcu.constraint_name ")
				.append("AND tc.table_name = kcu.table_name ")
				.append("INNER JOIN fk_target ft ")
				.append("ON tc.constraint_catalog = ft.constraint_catalog ")
				.append("AND tc.constraint_schema = ft.constraint_schema ")
				.append("AND tc.constraint_name = ft.constraint_name ")
				.append("INNER JOIN ").append(constraintsView).append(" ref_tc ")
				.append("ON ref_tc.table_catalog = ft.ref_catalog ")
				.append("AND ref_tc.table_schema = ft.ref_schema ")
				.append("AND ref_tc.table_name = ft.ref_table ")
				.append("AND ref_tc.constraint_type = 'PRIMARY KEY' ")
				.append("INNER JOIN ").append(keyUsageView).append(" ref_kcu ")
				.append("ON ref_tc.constraint_catalog = ref_kcu.constraint_catalog ")
				.append("AND ref_tc.constraint_schema = ref_kcu.constraint_schema ")
				.append("AND ref_tc.constraint_name = ref_kcu.constraint_name ")
				.append("AND ref_tc.table_name = ref_kcu.table_name ")
				.append("AND ref_kcu.ordinal_position = kcu.position_in_unique_constraint ")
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
