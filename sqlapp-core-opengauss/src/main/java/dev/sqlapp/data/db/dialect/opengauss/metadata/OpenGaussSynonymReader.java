/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.SynonymReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Synonym;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/**
 * Reads openGauss synonyms ({@code CREATE SYNONYM}) from {@code pg_synonym}.
 * The catalog keeps the target as a schema and object name without checking
 * that the object exists, so a synonym can point to an object that was dropped
 * or not yet created.
 */
public class OpenGaussSynonymReader extends SynonymReader {
	public OpenGaussSynonymReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Synonym> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<Synonym> result = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("synonyms.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				final Synonym synonym = new Synonym(getString(rs, "synonym_name"));
				synonym.setCatalogName(getString(rs, "catalog_name"));
				synonym.setSchemaName(getString(rs, "schema_name"));
				synonym.setObjectSchemaName(getString(rs, "object_schema_name"));
				synonym.setObjectName(getString(rs, "object_name"));
				result.add(synonym);
			}
		});
		return result;
	}
}
