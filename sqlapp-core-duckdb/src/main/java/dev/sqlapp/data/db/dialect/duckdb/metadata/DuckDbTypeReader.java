/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.duckdb.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.TypeColumnReader;
import dev.sqlapp.data.db.metadata.TypeReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Type;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/**
 * Reads named DuckDB types other than ENUM ({@link DuckDbEnumReader}), such as
 * {@code CREATE TYPE p AS STRUCT(...)}. {@link Type#getStatement()} is the type
 * after {@code AS}. DuckDB stores it with nested named types already expanded,
 * so a type never depends on another one.
 */
public class DuckDbTypeReader extends TypeReader {

	protected DuckDbTypeReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Type> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<Type> result = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("types.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				final Type type = new Type(getString(rs, "type_name"));
				type.setDialect(getDialect());
				type.setCatalogName(getString(rs, "type_catalog"));
				type.setSchemaName(getString(rs, "type_schema"));
				type.setRemarks(getString(rs, REMARKS));
				result.add(type);
			}
		});
		if (!result.isEmpty()) {
			readStatements(connection, result);
		}
		return result;
	}

	/**
	 * No catalog function has the text of a type, so {@code typeof} describes a NULL
	 * of each type, for all types in one query.
	 */
	private void readStatements(final Connection connection, final List<Type> types) {
		final StringBuilder sql = new StringBuilder("SELECT * FROM (VALUES ");
		for (int i = 0; i < types.size(); i++) {
			final Type type = types.get(i);
			sql.append(i == 0 ? "(" : ", (").append(i).append(", typeof(CAST(NULL AS ")
					.append(quote(type.getCatalogName())).append('.').append(quote(type.getSchemaName())).append('.')
					.append(quote(type.getName())).append(")))");
		}
		sql.append(") t(i, statement)");
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql.toString())) {
			while (rows.next()) {
				types.get(rows.getInt(1)).setStatement(rows.getString(2));
			}
		} catch (final SQLException e) {
			throw new IllegalStateException("Could not read the definitions of the DuckDB types", e);
		}
	}

	private static String quote(final String name) {
		return '"' + name.replace("\"", "\"\"") + '"';
	}

	@Override
	protected TypeColumnReader newColumnFactory() {
		return null;
	}
}
