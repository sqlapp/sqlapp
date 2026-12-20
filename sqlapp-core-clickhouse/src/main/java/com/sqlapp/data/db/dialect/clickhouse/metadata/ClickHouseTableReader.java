/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-clickhouse.
 */
package com.sqlapp.data.db.dialect.clickhouse.metadata;

import static com.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.clickhouse.partition.ClickHousePartitionInspector;
import com.sqlapp.data.db.metadata.CheckConstraintReader;
import com.sqlapp.data.db.metadata.ColumnReader;
import com.sqlapp.data.db.metadata.ExcludeConstraintReader;
import com.sqlapp.data.db.metadata.ForeignKeyConstraintReader;
import com.sqlapp.data.db.metadata.IndexReader;
import com.sqlapp.data.db.metadata.TableReader;
import com.sqlapp.data.db.metadata.UniqueConstraintReader;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.ProductVersionInfo;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.ExResultSet;
import com.sqlapp.jdbc.sql.ResultSetNextHandler;
import com.sqlapp.jdbc.sql.node.SqlNode;

/** ClickHouse 24.8+ metadata reader. Complete object DDL is authoritative. */
public class ClickHouseTableReader extends TableReader {

	protected ClickHouseTableReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Table> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final SqlNode node = getSqlNodeCache().getString("tables.sql");
		final List<Table> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				final Table table = createTable(getString(rs, TABLE_NAME));

				table.setSchemaName(getString(rs, TABLE_SCHEMA));
				table.setRemarks(getString(rs, REMARKS));
				final String ddl = getString(rs, "create_table_query");
				if (ddl == null || ddl.isBlank()) {
					throw new SQLException("ClickHouse CREATE definition unavailable: " + table.getName());
				}
				table.setDefinition(ClickHouseViewReader.stripTerminator(ddl));
				for (final String field : List.of("engine", "engine_full", "partition_key", "sorting_key",
						"primary_key", "sampling_key")) {
					table.getSpecifics().put("clickhouse." + field, getString(rs, field));
				}
				result.add(table);
			}
		});
		return result;
	}

	@Override
	protected void setMetadataDetail(final Connection connection, final ParametersContext context,
			final List<Table> tableList) throws SQLException {
		super.setMetadataDetail(connection, context, tableList);
		if (!isReadDetachPending() || tableList == null || tableList.isEmpty()) {
			return;
		}
		List<Table> partitioned = new ArrayList<>();
		Set<String> allDatabases = new LinkedHashSet<>();
		Set<String> allNames = new LinkedHashSet<>();
		Set<String> partDatabases = new LinkedHashSet<>();
		Set<String> partNames = new LinkedHashSet<>();
		for (Table table : tableList) {
			if (table.getSchemaName() == null || table.getName() == null) {
				continue;
			}
			allDatabases.add(table.getSchemaName());
			allNames.add(table.getName());
			String pk = table.getSpecifics().get("clickhouse.partition_key");
			if (pk != null && !pk.isBlank()) {
				partitioned.add(table);
				partDatabases.add(table.getSchemaName());
				partNames.add(table.getName());
			}
		}
		if (allDatabases.isEmpty()) {
			return;
		}
		String allDbPlaceholders = allDatabases.stream().map(s -> "?").collect(Collectors.joining(", "));
		String allTblPlaceholders = allNames.stream().map(s -> "?").collect(Collectors.joining(", "));
		Map<String, String> uuids = new LinkedHashMap<>();
		Map<String, String> storagePolicies = new LinkedHashMap<>();
		String metaSql = "SELECT database, name, toString(uuid), storage_policy FROM system.tables"
				+ " WHERE is_temporary = 0 AND database IN (" + allDbPlaceholders + ")" + " AND name IN ("
				+ allTblPlaceholders + ")";
		try (PreparedStatement ps = connection.prepareStatement(metaSql)) {
			int idx = 1;
			for (String db : allDatabases) {
				ps.setString(idx++, db);
			}
			for (String tbl : allNames) {
				ps.setString(idx++, tbl);
			}
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					String key = rs.getString(1) + "\0" + rs.getString(2);
					uuids.put(key, rs.getString(3));
					storagePolicies.put(key, rs.getString(4));
				}
			}
		}
		for (Table table : tableList) {
			if (table.getSchemaName() == null || table.getName() == null) {
				continue;
			}
			String tableKey = table.getSchemaName() + "\0" + table.getName();
			String uuid = uuids.get(tableKey);
			if (uuid != null) {
				table.getSpecifics().put(ClickHousePartitionInspector.TABLE_UUID_KEY, uuid);
			}
			String sp = storagePolicies.get(tableKey);
			if (sp != null) {
				table.getSpecifics().put("clickhouse.storage_policy", sp);
			}
		}
		if (partitioned.isEmpty()) {
			return;
		}
		String serverTimeZone = null;
		try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery("SELECT serverTimeZone()")) {
			if (rs.next()) {
				serverTimeZone = rs.getString(1);
			}
		}
		String dbPlaceholders = partDatabases.stream().map(s -> "?").collect(Collectors.joining(", "));
		String tblPlaceholders = partNames.stream().map(s -> "?").collect(Collectors.joining(", "));
		String sql = "SELECT database, table, partition_id, partition FROM system.parts"
				+ " WHERE active = 1 AND rows > 0" + " AND database IN (" + dbPlaceholders + ")" + " AND table IN ("
				+ tblPlaceholders + ")" + " GROUP BY database, table, partition_id, partition"
				+ " ORDER BY database, table, partition_id";
		Map<String, StringBuilder> byTable = new LinkedHashMap<>();
		try (PreparedStatement ps = connection.prepareStatement(sql)) {
			int idx = 1;
			for (String db : partDatabases) {
				ps.setString(idx++, db);
			}
			for (String tbl : partNames) {
				ps.setString(idx++, tbl);
			}
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					String key = rs.getString(1) + "\0" + rs.getString(2);
					StringBuilder sb = byTable.computeIfAbsent(key, k -> new StringBuilder());
					if (sb.length() > 0) {
						sb.append('\n');
					}
					sb.append(rs.getString(3)).append('\t').append(rs.getString(4));
				}
			}
		}
		for (Table table : partitioned) {
			if (serverTimeZone != null) {
				table.getSpecifics().put(ClickHousePartitionInspector.SERVER_TIME_ZONE_KEY, serverTimeZone);
			}
			String tableKey = table.getSchemaName() + "\0" + table.getName();
			StringBuilder sb = byTable.get(tableKey);
			if (sb != null && sb.length() > 0) {
				table.getSpecifics().put(ClickHousePartitionInspector.ACTIVE_PARTITIONS_KEY, sb.toString());
			}
		}
	}

	@Override
	protected ColumnReader newColumnReader() {
		return new ClickHouseColumnReader(getDialect());
	}

	@Override
	protected IndexReader newIndexReader() {
		return new ClickHouseIndexReader(getDialect());
	}

	@Override
	protected UniqueConstraintReader newUniqueConstraintReader() {
		return null;
	}

	@Override
	protected CheckConstraintReader newCheckConstraintReader() {
		return null;
	}

	@Override
	protected ForeignKeyConstraintReader newForeignKeyConstraintReader() {
		return null;
	}

	@Override
	protected ExcludeConstraintReader newExcludeConstraintReader() {
		return null;
	}
}
