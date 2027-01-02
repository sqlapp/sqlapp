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
import dev.sqlapp.data.db.metadata.FunctionReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.util.CommonUtils;

/**
 * BigQuery Function / Table-Valued Function metadata reader using
 * dataset-scoped {@code INFORMATION_SCHEMA.ROUTINES}.
 */
public class BigQueryFunctionReader extends FunctionReader {

	/** Specifics key of a routine type other than {@code FUNCTION}. */
	public static final String ROUTINE_TYPE = "bigquery.routine_type";

	public static final String TABLE_FUNCTION = "TABLE FUNCTION";

	protected BigQueryFunctionReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected dev.sqlapp.data.db.metadata.RoutineArgumentReader<?> newRoutineArgumentReader() {
		return null;
	}

	@Override
	protected List<Function> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<Function> result = list();
		try {
			final String catalogName = BigQueryMetadataSupport.resolveCatalog(connection, context);
			final List<String> schemas = BigQueryMetadataSupport.resolveSchemas(connection, context);
			final List<String> functionNames = BigQueryMetadataSupport.extractStrings(context, "functionName");
			for (String schemaName : schemas) {
				readSchemaFunctions(connection, catalogName, schemaName, functionNames, result);
			}
		} catch (SQLException e) {
			throw new RuntimeException("Failed to read BigQuery function metadata", e);
		}
		return result;
	}

	private void readSchemaFunctions(final Connection connection, final String catalogName, final String schemaName,
			final List<String> functionNames, final List<Function> result) throws SQLException {
		final String routinesView = BigQueryMetadataSupport.informationSchemaView(catalogName, schemaName, "ROUTINES");
		final StringBuilder sql = new StringBuilder();
		sql.append("SELECT routine_catalog, routine_schema, routine_name, specific_name, routine_type, ")
				.append("data_type, routine_body, routine_definition, external_language, ddl ")
				.append("FROM ").append(routinesView).append(" ")
				.append("WHERE routine_type IN ('FUNCTION', 'TABLE FUNCTION', 'AGGREGATE FUNCTION')");
		final List<Object> params = new ArrayList<>();
		BigQueryMetadataSupport.appendInFilter(sql, "routine_name", functionNames, params);
		sql.append(" ORDER BY routine_schema, routine_name");
		final List<Function> schemaFunctions = list();
		try (PreparedStatement ps = connection.prepareStatement(sql.toString())) {
			for (int i = 0; i < params.size(); i++) {
				ps.setObject(i + 1, params.get(i));
			}
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					final Function fn = new Function(rs.getString("routine_name"));
					fn.setCatalogName(rs.getString("routine_catalog"));
					fn.setSchemaName(rs.getString("routine_schema"));
					fn.setSpecificName(rs.getString("specific_name"));
					final String routineType = rs.getString("routine_type");
					if (!"FUNCTION".equals(routineType)) {
						fn.getSpecifics().put(ROUTINE_TYPE, routineType);
					}
					final String returnType = rs.getString("data_type");
					if (!CommonUtils.isEmpty(returnType)) {
						BigQueryMetadataSupport.applyRoutineDataType(getDialect(), fn.getReturning(), returnType);
					}
					final String body = rs.getString("routine_definition");
					if (!CommonUtils.isEmpty(body)) {
						fn.setStatement(body);
					}
					final String ddl = rs.getString("ddl");
					if (!CommonUtils.isEmpty(ddl)) {
						fn.setDefinition(ddl);
					}
					final String lang = rs.getString("external_language");
					if (!CommonUtils.isEmpty(lang)) {
						fn.setLanguage(lang);
					} else {
						fn.setLanguage(rs.getString("routine_body"));
					}
					schemaFunctions.add(fn);
				}
			}
		}
		BigQueryMetadataSupport.loadRoutineArguments(connection, getDialect(), catalogName, schemaName,
				schemaFunctions);
		result.addAll(schemaFunctions);
	}
}
