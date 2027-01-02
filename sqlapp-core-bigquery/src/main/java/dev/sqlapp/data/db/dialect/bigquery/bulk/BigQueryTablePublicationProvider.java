/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.bulk;

import static dev.sqlapp.jdbc.bulk.migration.TablePublicationProvider.identity;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.bigquery.BigQuery;
import dev.sqlapp.data.db.dialect.bigquery.DialectHolder;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.migration.TablePublicationProvider;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.MessageDigests;

/**
 * Atomic per-table replacement for Google BigQuery using
 * {@code CREATE TABLE ... LIKE} for staging and
 * {@code CREATE OR REPLACE TABLE ... CLONE} for zero-copy atomic publication.
 */
public final class BigQueryTablePublicationProvider implements TablePublicationProvider {

	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof BigQuery;
	}

	private static String qualifiedName(final Table table) {
		final Dialect dialect = DialectHolder.defaultDialect;
		if (CommonUtils.isEmpty(table.getSchemaName())) {
			throw new IllegalArgumentException("Resolve the BigQuery dataset (schema) before TABLE_REPLACE: "
					+ table.getName());
		}
		return dialect.quote(table.getSchemaName()) + "." + dialect.quote(table.getName());
	}

	@Override
	public Map<String, Snapshot> inspect(final Connection connection, final List<Table> tables) throws SQLException {
		if (!connection.getAutoCommit()) {
			throw new IllegalArgumentException("BigQuery TABLE_REPLACE requires auto-commit.");
		}
		final Map<String, Snapshot> result = new LinkedHashMap<>();
		if (tables.isEmpty()) {
			return result;
		}
		final Map<String, Set<String>> bySchema = new LinkedHashMap<>();
		for (Table table : tables) {
			if (CommonUtils.isEmpty(table.getSchemaName())) {
				throw new IllegalArgumentException(
						"Resolve the BigQuery dataset (schema) before TABLE_REPLACE: " + table.getName());
			}
			bySchema.computeIfAbsent(table.getSchemaName(), k -> new LinkedHashSet<>()).add(table.getName());
		}
		final Dialect dialect = DialectHolder.defaultDialect;
		for (Map.Entry<String, Set<String>> entry : bySchema.entrySet()) {
			final String schema = entry.getKey();
			final List<String> names = new ArrayList<>(entry.getValue());
			final String tablesView = dialect.quote(schema) + ".INFORMATION_SCHEMA.TABLES";
			final String sql = "SELECT table_schema, table_name, table_type, CAST(creation_time AS STRING), ddl "
					+ "FROM " + tablesView + " WHERE table_name IN ("
					+ String.join(",", Collections.nCopies(names.size(), "?")) + ")";
			try (PreparedStatement ps = connection.prepareStatement(sql)) {
				for (int i = 0; i < names.size(); i++) {
					ps.setString(i + 1, names.get(i));
				}
				try (ResultSet rs = ps.executeQuery()) {
					while (rs.next()) {
						final String tblSchema = rs.getString(1);
						final String tblName = rs.getString(2);
						final String tblType = rs.getString(3);
						final String created = rs.getString(4);
						final String ddl = rs.getString(5);
						final String key = identity(new Table(tblName).setSchemaName(tblSchema));
						if (!"BASE TABLE".equalsIgnoreCase(tblType) && !"CLONE".equalsIgnoreCase(tblType)) {
							throw new IllegalArgumentException(
									"BigQuery TABLE_REPLACE requires a BASE TABLE or CLONE (found " + tblType + "): "
											+ key);
						}
						final String objectId = tblSchema + "." + tblName + "@" + (created == null ? "" : created);
						final String ddlHash = "sha256:" + MessageDigests.SHA256
								.checksumAsString((ddl == null ? "" : ddl).getBytes(StandardCharsets.UTF_8));
						result.put(key, new Snapshot(objectId, ddlHash));
					}
				}
			}
		}
		return Map.copyOf(result);
	}

	@Override
	public void createStage(final Connection connection, final Table target, final Table stage) throws SQLException {
		try (Statement st = connection.createStatement()) {
			st.execute("CREATE TABLE " + qualifiedName(stage) + " LIKE " + qualifiedName(target));
		}
	}

	@Override
	public void publish(final Connection connection, final Table target, final Table stage,
			final Snapshot expectedTarget, final Snapshot expectedStage) throws SQLException {
		final Map<String, Snapshot> before = inspect(connection, List.of(target, stage));
		if (!expectedTarget.equals(before.get(identity(target)))
				|| !expectedStage.equals(before.get(identity(stage)))) {
			throw new IllegalStateException(
					"BigQuery table identity or structure changed before publication: " + identity(target));
		}
		try (Statement st = connection.createStatement()) {
			st.execute("CREATE OR REPLACE TABLE " + qualifiedName(target) + " CLONE " + qualifiedName(stage));
		}
		final Map<String, Snapshot> after = inspect(connection, List.of(target));
		if (after.get(identity(target)) == null) {
			throw new SQLException("BigQuery table replacement outcome is uncertain: " + identity(target));
		}
	}

	@Override
	public void dropStage(final Connection connection, final Table stage, final String expectedObjectId)
			throws SQLException {
		final Snapshot actual = inspect(connection, List.of(stage)).get(identity(stage));
		if (actual == null) {
			return;
		}
		if (!expectedObjectId.equals(actual.objectId())) {
			throw new IllegalStateException("BigQuery stage identity changed; refusing cleanup: " + identity(stage));
		}
		try (Statement st = connection.createStatement()) {
			st.execute("DROP TABLE " + qualifiedName(stage));
		}
	}
}
