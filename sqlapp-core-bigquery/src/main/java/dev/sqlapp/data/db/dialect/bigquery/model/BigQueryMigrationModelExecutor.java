/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.model;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelUnitTestDefinition;
import dev.sqlapp.jdbc.transform.AbstractMigrationModelExecutor;
import dev.sqlapp.util.CommonUtils;

/**
 * Google BigQuery (GoogleSQL) model executor for sqlapp Transform.
 * <p>
 * BigQuery DDL runs outside multi-statement transactions, so
 * {@link #supportsTransactions()} returns {@code false}. Each {@code VIEW} or
 * {@code TABLE} model is published atomically via
 * {@code CREATE OR REPLACE VIEW} or {@code CREATE OR REPLACE TABLE ... AS}.
 * Incremental builds record their lineage fingerprint in a table label
 * ({@code sqlapp_lineage_fp}) and merge into the existing table by primary key.
 * </p>
 */
public class BigQueryMigrationModelExecutor extends AbstractMigrationModelExecutor {

	static final String LINEAGE_OPTION_PREFIX = "sqlapp_lineage_fp:";

	public BigQueryMigrationModelExecutor(final Dialect dialect) {
		super(dialect);
	}

	@Override
	public boolean supportsTransactions() {
		return false;
	}

	@Override
	public String identifier(final String name) {
		final String bare = dialect.unquote(Objects.requireNonNull(name, "name"));
		if (bare.isEmpty() || bare.indexOf('`') >= 0) {
			throw new IllegalArgumentException(
					"BigQuery model identifiers must not be empty or contain a backquote: " + name);
		}
		return "`" + bare + "`";
	}

	/** GoogleSQL has no VALUES table constructor. */
	@Override
	public String fixtureRelation(final MigrationModelUnitTestDefinition.Fixture fixture) {
		return unionFixtureRelation(fixture);
	}

	@Override
	protected String literal(final Object value) {
		if (value instanceof CharSequence || value instanceof Character) {
			return dialect.toStringLiteral(value.toString());
		}
		return super.literal(value);
	}

	@Override
	public String dataTestLiteral(final Object value) {
		if (value instanceof Number || value instanceof Boolean) {
			return value.toString();
		}
		return dialect.toStringLiteral(value.toString());
	}

	@Override
	public void materialize(final Connection connection, final MigrationModel model, final String selectSql)
			throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(model, "model");
		Objects.requireNonNull(selectSql, "selectSql");
		final String target = relation(model);
		final String sql;
		if (model.materialization() == MigrationModel.Materialization.VIEW) {
			sql = "CREATE OR REPLACE VIEW " + target + " AS\n" + selectSql;
		} else {
			sql = "CREATE OR REPLACE TABLE " + target + " AS\n" + selectSql;
		}
		execute(connection, sql, model.parameters());
	}

	@Override
	public IncrementalState incrementalState(final Connection connection, final MigrationModel model)
			throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(model, "model");
		final String schema = resolveSchema(connection, model);
		final String tablesView = identifier(schema) + ".INFORMATION_SCHEMA.TABLES";
		final String optionsView = identifier(schema) + ".INFORMATION_SCHEMA.TABLE_OPTIONS";
		final String sql = "SELECT t.table_type, o.option_value "
				+ "FROM " + tablesView + " t "
				+ "LEFT JOIN " + optionsView + " o "
				+ "ON t.table_name = o.table_name AND o.option_name = 'description' "
				+ "WHERE t.table_name = ?";
		try (PreparedStatement ps = connection.prepareStatement(sql)) {
			ps.setString(1, model.name());
			try (ResultSet rs = ps.executeQuery()) {
				if (!rs.next()) {
					return new IncrementalState(false, null);
				}
				final String tableType = rs.getString(1);
				if (!"BASE TABLE".equalsIgnoreCase(tableType) && !"CLONE".equalsIgnoreCase(tableType)) {
					return new IncrementalState(true, null);
				}
				final String fp = extractFingerprint(rs.getString(2));
				return new IncrementalState(true, fp);
			}
		}
	}

	@Override
	public void materializeIncremental(final Connection connection, final MigrationModel model, final String selectSql,
			final boolean incremental, final String fingerprint) throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(model, "model");
		Objects.requireNonNull(selectSql, "selectSql");
		final String target = relation(model);
		final String marker = fingerprint == null ? "" : LINEAGE_OPTION_PREFIX + fingerprint;
		if (!incremental) {
			final String sql = "CREATE OR REPLACE TABLE " + target
					+ " OPTIONS(description=" + dialect.toStringLiteral(marker) + ") AS\n" + selectSql;
			execute(connection, sql, model.parameters());
			return;
		}
		final List<String> pk = model.primaryKey();
		if (pk == null || pk.isEmpty()) {
			throw new IllegalArgumentException(
					"BigQuery incremental model requires primaryKey columns: " + model.name());
		}
		final String schema = resolveSchema(connection, model);
		final List<String> allColumns = readTableColumns(connection, schema, model.name());
		if (allColumns.isEmpty()) {
			throw new SQLException("Target table has no columns for incremental merge: " + target);
		}
		final String mergeSql = buildIncrementalMergeSql(target, selectSql, pk, allColumns);
		execute(connection, mergeSql, model.parameters());
		if (fingerprint != null) {
			final String alterSql = "ALTER TABLE " + target + " SET OPTIONS(description="
					+ dialect.toStringLiteral(marker) + ")";
			execute(connection, alterSql, java.util.Map.of());
		}
	}

	String buildIncrementalMergeSql(final String target, final String selectSql, final List<String> primaryKey,
			final List<String> allColumns) {
		final StringBuilder sql = new StringBuilder();
		sql.append("MERGE ").append(target).append(" AS target_\n")
				.append("USING (\n").append(selectSql).append("\n) AS source_\n")
				.append("ON ");
		for (int i = 0; i < primaryKey.size(); i++) {
			if (i > 0) {
				sql.append(" AND ");
			}
			final String q = identifier(primaryKey.get(i));
			sql.append("target_.").append(q).append(" = source_.").append(q);
		}
		final List<String> nonKey = allColumns.stream()
				.filter(col -> primaryKey.stream().noneMatch(k -> k.equalsIgnoreCase(col)))
				.toList();
		if (!nonKey.isEmpty()) {
			sql.append("\nWHEN MATCHED THEN UPDATE SET ");
			for (int i = 0; i < nonKey.size(); i++) {
				if (i > 0) {
					sql.append(", ");
				}
				final String q = identifier(nonKey.get(i));
				sql.append(q).append(" = source_.").append(q);
			}
		}
		sql.append("\nWHEN NOT MATCHED THEN INSERT (");
		for (int i = 0; i < allColumns.size(); i++) {
			if (i > 0) {
				sql.append(", ");
			}
			sql.append(identifier(allColumns.get(i)));
		}
		sql.append(") VALUES (");
		for (int i = 0; i < allColumns.size(); i++) {
			if (i > 0) {
				sql.append(", ");
			}
			sql.append("source_.").append(identifier(allColumns.get(i)));
		}
		sql.append(')');
		return sql.toString();
	}

	private List<String> readTableColumns(final Connection connection, final String schema, final String tableName)
			throws SQLException {
		final String columnsView = identifier(schema) + ".INFORMATION_SCHEMA.COLUMNS";
		final List<String> cols = new ArrayList<>();
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT column_name FROM " + columnsView + " WHERE table_name = ? ORDER BY ordinal_position")) {
			ps.setString(1, tableName);
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					cols.add(rs.getString(1));
				}
			}
		}
		return cols;
	}

	private static String resolveSchema(final Connection connection, final MigrationModel model) throws SQLException {
		if (!CommonUtils.isEmpty(model.schemaName())) {
			return model.schemaName();
		}
		final String current = connection.getSchema();
		if (!CommonUtils.isEmpty(current)) {
			return current;
		}
		throw new IllegalArgumentException(
				"BigQuery incremental model requires a dataset (schemaName) on the model or connection: " + model.name());
	}

	static String extractFingerprint(final String rawOptionValue) {
		if (rawOptionValue == null) {
			return null;
		}
		String text = rawOptionValue.trim();
		if ((text.startsWith("\"") && text.endsWith("\"") && text.length() >= 2)
				|| (text.startsWith("'") && text.endsWith("'") && text.length() >= 2)) {
			text = text.substring(1, text.length() - 1);
		}
		if (text.startsWith(LINEAGE_OPTION_PREFIX)) {
			final String fp = text.substring(LINEAGE_OPTION_PREFIX.length()).trim();
			return fp.isEmpty() ? null : fp;
		}
		return null;
	}
}
