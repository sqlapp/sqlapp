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
import dev.sqlapp.data.db.metadata.ProcedureReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Procedure;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.util.CommonUtils;

/**
 * BigQuery Stored Procedure metadata reader using dataset-scoped
 * {@code INFORMATION_SCHEMA.ROUTINES}.
 */
public class BigQueryProcedureReader extends ProcedureReader {

	protected BigQueryProcedureReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected dev.sqlapp.data.db.metadata.RoutineArgumentReader<?> newRoutineArgumentReader() {
		return null;
	}

	@Override
	protected List<Procedure> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<Procedure> result = list();
		try {
			final String catalogName = BigQueryMetadataSupport.resolveCatalog(connection, context);
			final List<String> schemas = BigQueryMetadataSupport.resolveSchemas(connection, context);
			final List<String> procNames = BigQueryMetadataSupport.extractStrings(context, "procedureName");
			for (String schemaName : schemas) {
				readSchemaProcedures(connection, catalogName, schemaName, procNames, result);
			}
		} catch (SQLException e) {
			throw new RuntimeException("Failed to read BigQuery procedure metadata", e);
		}
		return result;
	}

	private void readSchemaProcedures(final Connection connection, final String catalogName, final String schemaName,
			final List<String> procNames, final List<Procedure> result) throws SQLException {
		final String routinesView = BigQueryMetadataSupport.informationSchemaView(catalogName, schemaName, "ROUTINES");
		final StringBuilder sql = new StringBuilder();
		sql.append("SELECT routine_catalog, routine_schema, routine_name, specific_name, ")
				.append("routine_body, routine_definition, external_language, ddl ")
				.append("FROM ").append(routinesView).append(" ")
				.append("WHERE routine_type = 'PROCEDURE'");
		final List<Object> params = new ArrayList<>();
		BigQueryMetadataSupport.appendInFilter(sql, "routine_name", procNames, params);
		sql.append(" ORDER BY routine_schema, routine_name");
		final List<Procedure> schemaProcs = list();
		try (PreparedStatement ps = connection.prepareStatement(sql.toString())) {
			for (int i = 0; i < params.size(); i++) {
				ps.setObject(i + 1, params.get(i));
			}
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					final Procedure proc = new Procedure(rs.getString("routine_name"));
					proc.setCatalogName(rs.getString("routine_catalog"));
					proc.setSchemaName(rs.getString("routine_schema"));
					proc.setSpecificName(rs.getString("specific_name"));
					final String body = rs.getString("routine_definition");
					if (!CommonUtils.isEmpty(body)) {
						proc.setStatement(body);
					}
					final String ddl = rs.getString("ddl");
					if (!CommonUtils.isEmpty(ddl)) {
						proc.setDefinition(ddl);
					}
					final String lang = rs.getString("external_language");
					if (!CommonUtils.isEmpty(lang)) {
						proc.setLanguage(lang);
					} else {
						proc.setLanguage(rs.getString("routine_body"));
					}
					schemaProcs.add(proc);
				}
			}
		}
		BigQueryMetadataSupport.loadRoutineArguments(connection, getDialect(), catalogName, schemaName, schemaProcs);
		result.addAll(schemaProcs);
	}
}
