/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.bulk;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.sqlserver.SqlServer2005;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.migration.AtomicTableReplacementProvider;

/** Transactional row replacement; never renames or exchanges physical tables. */
public final class SqlServerAtomicTableReplacementProvider implements AtomicTableReplacementProvider {
	@Override public boolean supports(Dialect dialect) {
		return dialect instanceof SqlServer2005 && "Microsoft SQL Server".equals(dialect.getProductName());
	}

	@Override public void validate(Connection connection) throws SQLException {
		var metadata = connection.getMetaData();
		if (!metadata.supportsTransactions()
				|| !metadata.supportsTransactionIsolationLevel(Connection.TRANSACTION_SERIALIZABLE))
			throw new SQLException("SQL Server staged replacement requires SERIALIZABLE transactions");
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(
				"SELECT HAS_PERMS_BY_NAME(DB_NAME(), 'DATABASE', 'VIEW DEFINITION')")) {
			if (!rows.next() || rows.getInt(1) != 1)
				throw new SQLException("SQL Server staged replacement requires database VIEW DEFINITION to inspect side effects");
		}
	}

	@Override public List<String> lockSql(Dialect dialect, List<Table> tables) {
		return tables.stream().map(table -> {
			if (table.getSchemaName() == null || table.getSchemaName().isBlank()
					|| table.getName() == null || table.getName().isBlank() || table.getName().startsWith("#"))
				throw new IllegalArgumentException("SQL Server replacement needs resolved permanent table names");
			return "SELECT TOP (1) 1 FROM " + identifier(table.getSchemaName()) + "." + identifier(table.getName())
					+ " WITH (TABLOCKX, HOLDLOCK)";
		}).distinct().sorted().toList();
	}

	/** SQL Server takes an alias only in a second FROM clause. */
	@Override public String deleteFrom(String table, String alias) {
		return "DELETE " + table + " FROM " + table + " " + alias;
	}

	private static String identifier(String name) {
		if (name.length() > 128 || name.indexOf('\0') >= 0)
			throw new IllegalArgumentException("Invalid SQL Server table identifier");
		return "[" + name.replace("]", "]]") + "]";
	}

	@Override public void validateTables(Connection connection, List<Table> tables) throws SQLException {
		if (tables.isEmpty()) return;
		validate(connection);
		int major = connection.getMetaData().getDatabaseMajorVersion();
		var selected = new HashSet<List<String>>();
		for (var table : tables) selected.add(List.of(table.getSchemaName(), table.getName()));
		// One catalog query for the requested set, independent of its table count.
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(catalogSql(major))) {
			while (rows.next()) {
				if (selected.remove(List.of(rows.getString(1), rows.getString(2))) && !rows.getBoolean(3))
					throw new IllegalArgumentException("SQL Server staged replacement requires ordinary disk tables without triggers, generated columns, indexed views, security policies, replication or history capture");
			}
		}
		if (!selected.isEmpty()) throw new IllegalArgumentException("SQL Server replacement metadata missing or names differ from catalog spelling; review again");
	}

	static String catalogSql(int major) {
		String extra = major >= 10 ? " AND NOT EXISTS (SELECT 1 FROM sys.change_tracking_tables x WHERE x.object_id=t.object_id) AND t.is_tracked_by_cdc=0" : "";
		if (major >= 11) extra += " AND t.is_filetable=0";
		if (major >= 12) extra += " AND t.is_memory_optimized=0";
		if (major >= 13) extra += " AND t.temporal_type=0 AND NOT EXISTS (SELECT 1 FROM sys.security_predicates p WHERE p.target_object_id=t.object_id) AND NOT EXISTS (SELECT 1 FROM sys.external_tables e WHERE e.object_id=t.object_id)";
		if (major >= 14) extra += " AND t.is_node=0 AND t.is_edge=0";
		if (major >= 16) extra += " AND t.ledger_type=0";
		return "SELECT s.name,t.name,CASE WHEN t.is_ms_shipped=0 AND t.is_replicated=0 AND t.is_merge_published=0 AND t.is_sync_tran_subscribed=0"
				+ " AND NOT EXISTS (SELECT 1 FROM sys.triggers r WHERE r.parent_id=t.object_id)"
				+ " AND NOT EXISTS (SELECT 1 FROM sys.columns c WHERE c.object_id=t.object_id AND (c.is_computed=1 OR c.system_type_id=189))"
				+ " AND NOT EXISTS (SELECT 1 FROM sys.sql_dependencies d JOIN sys.views v ON v.object_id=d.object_id JOIN sys.indexes i ON i.object_id=v.object_id WHERE d.referenced_major_id=t.object_id AND i.index_id>0)"
				+ extra + " THEN 1 ELSE 0 END FROM sys.tables t JOIN sys.schemas s ON s.schema_id=t.schema_id";
	}
}
