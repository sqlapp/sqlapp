/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.metadata;

import java.sql.*;
import java.util.*;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.metadata.PostgresTableReader;
import dev.sqlapp.data.db.metadata.ColumnReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.*;

public class CockroachTableReader extends PostgresTableReader {
	public CockroachTableReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected dev.sqlapp.data.db.metadata.IndexReader newIndexReader() {
		return new CockroachIndexReader(getDialect());
	}

	@Override
	protected ColumnReader newColumnReader() {
		return new CockroachColumnReader(getDialect());
	}

	@Override
	protected List<Table> doGetAll(Connection c, ParametersContext context, ProductVersionInfo version) {
		var result = new ArrayList<Table>();
		try (var sql = c.createStatement();
				var rows = sql.executeQuery(
						"SELECT n.nspname,c.relname,c.oid,obj_description(c.oid,'pg_class') FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid=c.relnamespace WHERE c.relkind='r' ORDER BY n.nspname,c.relname")) {
			while (rows.next()) {
				String schema = rows.getString(1), name = rows.getString(2);
				if (!CockroachMetadata.userSchema(schema) || !CockroachMetadata.matches(context, "schemaName", schema)
						|| !CockroachMetadata.matches(context, "tableName", name))
					continue;
				result.add(
						createTable(name).setSchemaName(schema).setId(rows.getString(3)).setRemarks(rows.getString(4)));
			}
		} catch (SQLException e) {
			throw new IllegalStateException("Cannot read CockroachDB tables", e);
		}
		return result;
	}

	@Override
	protected void setMetadataDetail(Connection c, ParametersContext context, List<Table> tables) throws SQLException {
		super.setMetadataDetail(c, context, tables);
		var definitions = tables.isEmpty() ? java.util.Map.<java.util.List<String>, String>of()
				: CockroachMetadata.definitions(c, "TABLE", context);
		var partitionsByTable = tables.isEmpty() ? Map.<String, Partitioning>of() : readPartitions(c, tables);
		for (var table : tables) {
			table.setDefinition(CockroachMetadata.definition(definitions, table.getSchemaName(), table.getName()));
			String locality = dev.sqlapp.data.db.dialect.cockroach.util.CockroachPlacement
					.readLocality(String.join("\n", table.getDefinition()));
			if (locality != null)
				table.getSpecifics().put("COCKROACH_LOCALITY", locality);
			Partitioning partitioning = partitionsByTable.get(table.getId());
			if (partitioning != null) {
				table.setPartitioning(partitioning);
			}
		}
	}

	private static Map<String, Partitioning> readPartitions(Connection c, List<Table> tables) throws SQLException {
		Map<String, Table> byId = new HashMap<>();
		for (Table table : tables) {
			if (table.getId() != null) {
				byId.put(table.getId(), table);
			}
		}
		Map<String, Partitioning> result = new HashMap<>();
		try (var sql = c.createStatement();
				var rows = sql.executeQuery(
						"SELECT p.table_id, p.name, p.column_names, p.list_value, p.range_value "
								+ "FROM crdb_internal.partitions p "
								+ "JOIN crdb_internal.table_indexes i ON i.descriptor_id = p.table_id AND i.index_id = p.index_id "
								+ "WHERE i.index_type = 'primary' AND p.parent_name IS NULL "
								+ "ORDER BY p.table_id, p.name")) {
			while (rows.next()) {
				String tableId = rows.getString("table_id");
				Table table = byId.get(tableId);
				if (table == null) {
					continue;
				}
				String listValue = rows.getString("list_value");
				String rangeValue = rows.getString("range_value");
				String colNames = rows.getString("column_names");
				Partitioning partitioning = result.computeIfAbsent(tableId, k -> {
					Partitioning p = new Partitioning();
					p.setPartitioningType(listValue != null ? PartitioningType.List : PartitioningType.Range);
					if (colNames != null && !colNames.isBlank()) {
						for (String col : colNames.split(",")) {
							String trimmed = col.trim();
							if (!trimmed.isEmpty()) {
								Column cModel = table.getColumns().get(trimmed);
								p.getPartitioningColumns().add(cModel != null ? cModel.clone() : new Column(trimmed));
							}
						}
					}
					return p;
				});
				Partition partition = new Partition(rows.getString("name"));
				if (listValue != null) {
					partition.setHighValue(listValue);
				} else if (rangeValue != null) {
					List<String> bounds = rangeBounds(rangeValue);
					partition.setLowValue(bounds.getFirst());
					partition.setHighValue(bounds.getLast());
				}
				partitioning.getPartitions().add(partition);
			}
		}
		return result;
	}

	/** Splits the catalog's two SQL tuples without splitting quoted values. */
	static List<String> rangeBounds(String value) {
		int depth = 0;
		char quote = 0;
		boolean backslashEscapes = false;
		for (int i = 0; i < value.length(); i++) {
			char ch = value.charAt(i);
			if (quote != 0) {
				if (backslashEscapes && ch == '\\') {
					i++;
				} else if (ch == quote) {
					if (i + 1 < value.length() && value.charAt(i + 1) == quote)
						i++;
					else
						quote = 0;
				}
			} else if (ch == '\'' || ch == '"') {
				quote = ch;
				backslashEscapes = ch == '\'' && i > 0
						&& (value.charAt(i - 1) == 'e' || value.charAt(i - 1) == 'E');
			} else if (ch == '(') {
				depth++;
			} else if (ch == ')') {
				depth--;
			} else if (depth == 0 && value.startsWith(" TO ", i)) {
				return List.of(value.substring(0, i).trim(), value.substring(i + 4).trim());
			}
		}
		throw new IllegalStateException("Invalid CockroachDB partition range: " + value);
	}
}
