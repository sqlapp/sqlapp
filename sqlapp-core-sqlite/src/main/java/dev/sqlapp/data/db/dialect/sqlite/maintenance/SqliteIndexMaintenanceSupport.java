/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlite.maintenance;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.index.IndexEnvironment;
import dev.sqlapp.data.db.maintenance.index.IndexMaintenanceSupport;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.IndexKind;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.PausedRebuild;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy;

/**
 * Index maintenance on SQLite 3.37 and later with {@code REINDEX}.
 * <p>
 * The fragmentation is the unused percent of the pages of an index, which the
 * virtual table {@code dbstat} reports: {@code REINDEX} packs the pages again and
 * brings it near 0. The order of the pages in the file is not used, because
 * {@code REINDEX} takes free pages where it finds them and can leave it as it was.
 * {@code dbstat} is a compile option, which the SQLite JDBC driver has. Without it
 * only {@code strategy: REBUILD} is possible.
 * </p>
 * <p>
 * {@code REINDEX} holds the write lock of the whole database, so a rebuild is
 * never online. The indexes of {@code PRIMARY KEY} and {@code UNIQUE} constraints
 * are included; the primary key of a {@code WITHOUT ROWID} table is the table
 * itself and is not. Each attached database is read with one query for its tables
 * and one for its indexes.
 * </p>
 */
public class SqliteIndexMaintenanceSupport implements IndexMaintenanceSupport {

	@Override
	public IndexEnvironment environment(Connection connection) throws SQLException {
		return new IndexEnvironment("SQLite", connection.getMetaData().getDatabaseMajorVersion(), false, false, false,
				false, false, false, false);
	}

	@Override
	public String readPermissionProblem(Connection connection) {
		return null;
	}

	@Override
	public String alterPermissionProblem(Connection connection, TableIdentity table) {
		// a read-only file is reported by REINDEX
		return null;
	}

	@Override
	public List<TableIdentity> tables(Connection connection) throws SQLException {
		List<TableIdentity> result = new ArrayList<>();
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT schema, name FROM pragma_table_list WHERE type = 'table' "
						+ "AND schema <> 'temp' AND name NOT LIKE 'sqlite\\_%' ESCAPE '\\' ORDER BY schema, name")) {
			while (rs.next()) {
				result.add(identity(rs.getString(1), rs.getString(2)));
			}
		}
		Set<Long> ids = new HashSet<>();
		for (TableIdentity table : result) {
			if (!ids.add(table.id())) {
				throw new SQLException("Two tables have the same identifier; rename " + table.tableName());
			}
		}
		return result;
	}

	@Override
	public List<IndexMeasurement> measure(Connection connection, Collection<Long> tableIds, IndexPolicy.ScanMode mode)
			throws SQLException {
		Map<String, Map<String, TableIdentity>> schemas = new HashMap<>();
		for (TableIdentity table : tables(connection)) {
			if (tableIds.contains(table.id())) {
				schemas.computeIfAbsent(table.schemaName(), k -> new HashMap<>()).put(lower(table.tableName()), table);
			}
		}
		boolean measured = hasStatistics(connection);
		List<IndexMeasurement> result = new ArrayList<>();
		for (Map.Entry<String, Map<String, TableIdentity>> schema : schemas.entrySet()) {
			measure(connection, schema.getKey(), schema.getValue(), measured, result);
		}
		return result;
	}

	private static void measure(Connection connection, String schema, Map<String, TableIdentity> tables,
			boolean measured, List<IndexMeasurement> result) throws SQLException {
		String sql = "SELECT m.tbl_name, m.name, " + (measured ? "s.pageno, s.unused, s.pgsize" : "0, 0, 0") + " FROM "
				+ quote(schema) + ".sqlite_master m "
				+ (measured ? "LEFT JOIN dbstat(?, 1) s ON s.name = m.name " : "")
				+ "WHERE m.type = 'index' ORDER BY m.tbl_name, m.name";
		try (var statement = connection.prepareStatement(sql)) {
			if (measured) {
				statement.setString(1, schema);
			}
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					TableIdentity table = tables.get(lower(rs.getString(1)));
					if (table == null) {
						continue;
					}
					long pages = rs.getLong(3);
					long bytes = rs.getLong(5);
					double unused = bytes <= 0 ? 0 : 100d * rs.getLong(4) / bytes;
					String name = rs.getString(2);
					result.add(new IndexMeasurement(table.schemaName(), table.tableName(), table.id(), name,
							lower(name).hashCode(), IndexKind.NONCLUSTERED, 1, 1, bytes > 0, unused, pages,
							bytes > 0 ? 100 - unused : null, 1, false, false, false, false, false, false, null, null));
				}
			}
		}
	}

	private static boolean hasStatistics(Connection connection) throws SQLException {
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT 1 FROM pragma_module_list WHERE name = 'dbstat'")) {
			return rs.next();
		}
	}

	@Override
	public String rebuild(IndexPlanItem item, IndexPolicy.Rebuild settings, long maxDurationMinutes) {
		IndexMeasurement m = item.measurement();
		return "REINDEX " + quote(m.schemaName()) + "." + quote(m.indexName());
	}

	@Override
	public String reorganize(IndexMeasurement measurement) {
		throw new UnsupportedOperationException("SQLite has no REORGANIZE");
	}

	@Override
	public String resume(IndexMeasurement measurement, long maxDurationMinutes) {
		throw new UnsupportedOperationException("SQLite has no resumable rebuild");
	}

	@Override
	public String abort(IndexMeasurement measurement) {
		throw new UnsupportedOperationException("SQLite has no resumable rebuild");
	}

	@Override
	public PausedRebuild paused(Connection connection, IndexMeasurement measurement) {
		return null;
	}

	/** SQLite has no table identifier, so one is derived from the schema and name. */
	private static TableIdentity identity(String schema, String table) {
		long hash = 0xcbf29ce484222325L;
		String key = lower(schema) + "." + lower(table);
		for (int i = 0; i < key.length(); i++) {
			hash = (hash ^ key.charAt(i)) * 0x100000001b3L;
		}
		return new TableIdentity(hash, schema, table, key);
	}

	private static String lower(String name) {
		return name.toLowerCase(Locale.ROOT);
	}

	private static String quote(String name) {
		return "\"" + name.replace("\"", "\"\"") + "\"";
	}
}
