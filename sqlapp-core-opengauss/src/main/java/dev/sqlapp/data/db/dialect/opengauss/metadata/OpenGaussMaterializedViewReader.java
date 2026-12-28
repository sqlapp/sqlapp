/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.metadata;

import java.sql.SQLException;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.metadata.Postgres93MaterializedViewReader;
import dev.sqlapp.data.db.metadata.ExcludeConstraintReader;
import dev.sqlapp.data.db.metadata.IndexReader;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.ExResultSet;

/**
 * Reads openGauss materialized views from {@code pg_matviews}. openGauss ends
 * the stored query with a semicolon, which is removed, and marks incremental
 * materialized views with {@link #INCREMENTAL_SPECIFIC}.
 */
public class OpenGaussMaterializedViewReader extends Postgres93MaterializedViewReader {
	/** {@code true} for a {@code CREATE INCREMENTAL MATERIALIZED VIEW}. */
	public static final String INCREMENTAL_SPECIFIC = "opengauss.incremental";

	public OpenGaussMaterializedViewReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected Table createTable(final ExResultSet rs) throws SQLException {
		final Table table = super.createTable(rs);
		final String definition = getString(rs, "definition");
		if (definition != null) {
			String query = definition.strip();
			while (query.endsWith(";")) {
				query = query.substring(0, query.length() - 1).strip();
			}
			table.setStatement(query);
		}
		if (rs.getBoolean("isincremental")) {
			table.getSpecifics().put(INCREMENTAL_SPECIFIC, "true");
		}
		return table;
	}

	/** openGauss has no EXCLUDE constraints. */
	@Override
	protected ExcludeConstraintReader newExcludeConstraintReader() {
		return null;
	}

	@Override
	protected IndexReader newIndexReader() {
		return new OpenGaussIndexReader(this.getDialect());
	}
}
