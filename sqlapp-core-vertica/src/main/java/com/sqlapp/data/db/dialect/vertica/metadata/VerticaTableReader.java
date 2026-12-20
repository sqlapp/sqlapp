/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-virtica.
 *
 * sqlapp-core-virtica is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-virtica is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-virtica.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.vertica.metadata;

import static com.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import com.sqlapp.jdbc.ExResultSet;
import com.sqlapp.jdbc.sql.ResultSetNextHandler;
import com.sqlapp.jdbc.sql.node.SqlNode;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.vertica.partition.VerticaPartitionInspector;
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
import com.sqlapp.data.schemas.Table.TableDataStoreType;
import com.sqlapp.data.schemas.Table.TableType;

/**
 * Virtica Table Reader
 * 
 * @author satoh
 * 
 */
public class VerticaTableReader extends TableReader {

	protected VerticaTableReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Table> doGetAll(final Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlNode(productVersionInfo);
		final List<Table> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				Table table = createTable(rs);
				result.add(table);
			}
		});
		return result;
	}

	protected Table createTable(ExResultSet rs) throws SQLException {
		Table obj = createTable(getString(rs, TABLE_NAME));
		obj.setDialect(getDialect());
		obj.setSchemaName(getString(rs, "TABLE_SCHEMA"));
		obj.setCreatedAt(rs.getTimestamp("CREATE_TIME"));
		obj.setId(rs.getString("TABLE_ID"));
		if (rs.getBoolean("IS_TEMP_TABLE")) {
			obj.setTableType(TableType.Temporary);
		}
		if (rs.getBoolean("IS_FLEXTABLE")) {
			obj.setTableType(TableType.Flex);
		}
		obj.setTableDataStoreType(TableDataStoreType.Column);
		obj.setCreatedAt(rs.getTimestamp("CREATE_TIME"));
		obj.setRemarks(this.getString(rs, "COMMENT"));
		obj.getSpecifics().put("IS_TEMP_TABLE", rs.getBoolean("IS_TEMP_TABLE"));
		obj.getSpecifics().put("IS_FLEXTABLE", rs.getBoolean("IS_FLEXTABLE"));
		setSpecifics(rs, "COMMIT_ACTION", obj);
		setSpecifics(rs, "IS_SHARED", obj);
		setSpecifics(rs, "HAS_AGGREGATE_PROJECTION", obj);
		setSpecifics(rs, "RECOVER_PRIORITY", obj);
		setSpecifics(rs, "IMMUTABLE_ROWS_SINCE_EPOCH", obj);
		setSpecifics(rs, "PARTITION_EXPRESSION", obj);
		setSpecifics(rs, "PARTITION_GROUP_EXPRESSION", obj);
		String partitionExpression = obj.getSpecifics().get("PARTITION_EXPRESSION");
		if (partitionExpression != null && !partitionExpression.isBlank())
			obj.setPartitioning(new com.sqlapp.data.schemas.Partitioning().setExpression(partitionExpression));
		setSpecifics(rs, "TABLE_DEFINITION", obj);
		return obj;
	}

	@Override
	protected void setMetadataDetail(final Connection connection, final ParametersContext context,
			final List<Table> tableList) throws SQLException {
		super.setMetadataDetail(connection, context, tableList);
		if (!isReadDetachPending() || tableList == null || tableList.isEmpty()) {
			return;
		}
		List<Table> partitioned = new ArrayList<>();
		List<Long> tableIds = new ArrayList<>();
		for (Table table : tableList) {
			String expr = table.getSpecifics().get("PARTITION_EXPRESSION");
			if (expr == null || expr.isBlank() || table.getId() == null || table.getId().isBlank()) {
				continue;
			}
			try {
				long id = Long.parseLong(table.getId().trim());
				partitioned.add(table);
				tableIds.add(id);
			} catch (NumberFormatException ignored) {
				// Ignore non-numeric table IDs
			}
		}
		if (tableIds.isEmpty()) {
			return;
		}
		String placeholders = tableIds.stream().map(id -> "?").collect(Collectors.joining(", "));
		String sql = "SELECT pr.anchor_table_id, p.partition_key"
				+ " FROM v_monitor.partitions p"
				+ " JOIN v_catalog.projections pr ON pr.projection_id = p.projection_id"
				+ " WHERE pr.anchor_table_id IN (" + placeholders + ")"
				+ " GROUP BY pr.anchor_table_id, p.partition_key"
				+ " ORDER BY pr.anchor_table_id, p.partition_key";
		Map<Long, List<String>> keysByTableId = new LinkedHashMap<>();
		try (PreparedStatement ps = connection.prepareStatement(sql)) {
			for (int i = 0; i < tableIds.size(); i++) {
				ps.setLong(i + 1, tableIds.get(i));
			}
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					long anchorTableId = rs.getLong(1);
					String key = rs.getString(2);
					keysByTableId.computeIfAbsent(anchorTableId, k -> new ArrayList<>())
							.add(key == null ? "" : key);
				}
			}
		}
		for (int i = 0; i < partitioned.size(); i++) {
			Table table = partitioned.get(i);
			List<String> keys = keysByTableId.get(tableIds.get(i));
			if (keys == null || keys.isEmpty()) {
				continue;
			}
			StringBuilder sb = new StringBuilder();
			boolean hasEmpty = false;
			for (String key : keys) {
				if (key.isEmpty()) {
					hasEmpty = true;
				} else {
					if (sb.length() > 0) {
						sb.append('\n');
					}
					sb.append(key);
				}
			}
			if (sb.length() > 0) {
				table.getSpecifics().put(VerticaPartitionInspector.ACTIVE_PARTITIONS_KEY, sb.toString());
			}
			if (hasEmpty) {
				table.getSpecifics().put(VerticaPartitionInspector.HAS_EMPTY_PARTITION_KEY, "true");
			}
		}
	}

	protected SqlNode getSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("tables.sql");
	}

	@Override
	protected ColumnReader newColumnReader() {
		return new VerticaColumnReader(this.getDialect());
	}

	@Override
	protected IndexReader newIndexReader() {
		return new VerticaIndexReader(this.getDialect());
	}

	@Override
	protected UniqueConstraintReader newUniqueConstraintReader() {
		return new VerticaUniqueConstraintReader(this.getDialect());
	}

	@Override
	protected CheckConstraintReader newCheckConstraintReader() {
		return new VerticaCheckConstraintReader(this.getDialect());
	}

	@Override
	protected ForeignKeyConstraintReader newForeignKeyConstraintReader() {
		return new VerticaForeignKeyConstraintReader(this.getDialect());
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see
	 * com.sqlapp.data.db.dialect.metadata.TableReader#newExcludeConstraintReader ()
	 */
	@Override
	protected ExcludeConstraintReader newExcludeConstraintReader() {
		return null;
	}

}
