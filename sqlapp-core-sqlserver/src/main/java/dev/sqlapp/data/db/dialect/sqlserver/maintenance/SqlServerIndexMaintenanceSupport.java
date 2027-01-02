/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.maintenance;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.index.IndexEnvironment;
import dev.sqlapp.data.db.maintenance.index.IndexMaintenanceSupport;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.IndexKind;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.PausedRebuild;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy;

/**
 * Index maintenance on SQL Server 2005 and later and Azure SQL.
 * <p>
 * One statement measures every index partition of up to 1000 tables with
 * {@code sys.dm_db_index_physical_stats}, normalized to exactly one row for
 * each index partition: the leaf level ({@code index_level = 0}) of
 * {@code IN_ROW_DATA}. The same statement reads the facts of online and
 * resumable rebuilds (LOB data, computed and {@code timestamp} key columns, LOB
 * included columns), memory-optimized tables (2014 and later) and paused
 * resumable rebuilds (2017 and later). Indexes that are not maintained are
 * listed without measurement so that their exclusion is reported.
 * </p>
 * <p>
 * Features by version: online rebuilds in Enterprise, Developer and Evaluation
 * ({@code EngineEdition = 3}) and Azure SQL (5, 8); online rebuilds of
 * {@code (max)} and {@code xml} data from 2012; online rebuilds of one
 * partition and {@code WAIT_AT_LOW_PRIORITY} from 2014; {@code RESUMABLE} and
 * {@code MAX_DURATION} from 2017; {@code VIEW DATABASE PERFORMANCE STATE} from
 * 2022. Azure SQL reports version 12 and has every feature.
 * </p>
 */
public class SqlServerIndexMaintenanceSupport implements IndexMaintenanceSupport {

	/** Tables measured by one statement. */
	static final int TABLES_PER_STATEMENT = 1000;

	private volatile IndexEnvironment environment;

	@Override
	public IndexEnvironment environment(Connection connection) throws SQLException {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT CAST(SERVERPROPERTY('EngineEdition') AS int), "
						+ "CAST(SERVERPROPERTY('ProductVersion') AS nvarchar(64))")) {
			rs.next();
			IndexEnvironment read = environment(rs.getInt(1), rs.getString(2));
			this.environment = read;
			return read;
		}
	}

	/** The features of an edition and a {@code ProductVersion}. */
	static IndexEnvironment environment(int engineEdition, String productVersion) {
		boolean azure = engineEdition == 5 || engineEdition == 8;
		int major = major(productVersion);
		int effective = azure ? Integer.MAX_VALUE : major;
		return new IndexEnvironment(azure ? "Azure SQL" : "SQL Server", major, engineEdition == 3 || azure,
				effective >= 11, effective >= 12, effective >= 12, effective >= 14);
	}

	static int major(String productVersion) {
		try {
			return Integer.parseInt(productVersion.substring(0, productVersion.indexOf('.')));
		} catch (RuntimeException e) {
			return 0;
		}
	}

	private IndexEnvironment environment() {
		IndexEnvironment read = environment;
		if (read == null) {
			throw new IllegalStateException("environment(Connection) must be read first");
		}
		return read;
	}

	@Override
	public List<TableIdentity> tables(Connection connection) throws SQLException {
		return userTables(connection);
	}

	static List<TableIdentity> userTables(Connection connection) throws SQLException {
		List<TableIdentity> tables = new ArrayList<>();
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT t.object_id, s.name, t.name FROM sys.tables t "
						+ "JOIN sys.schemas s ON s.schema_id = t.schema_id WHERE t.is_ms_shipped = 0 "
						+ "ORDER BY s.name, t.name")) {
			while (rs.next()) {
				tables.add(new TableIdentity(rs.getLong(1), rs.getString(2), rs.getString(3)));
			}
		}
		return tables;
	}

	@Override
	public List<IndexMeasurement> measure(Connection connection, Collection<Long> tableIds, IndexPolicy.ScanMode mode)
			throws SQLException {
		if (environment == null) {
			environment(connection);
		}
		List<Long> ids = List.copyOf(tableIds);
		List<IndexMeasurement> result = new ArrayList<>();
		for (int from = 0; from < ids.size(); from += TABLES_PER_STATEMENT) {
			List<Long> chunk = ids.subList(from, Math.min(ids.size(), from + TABLES_PER_STATEMENT));
			try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery(measureSql(chunk, mode))) {
				while (rs.next()) {
					result.add(measurement(rs));
				}
			}
		}
		return result;
	}

	/** The measuring statement; table IDs are numbers, written as literals. */
	String measureSql(List<Long> tableIds, IndexPolicy.ScanMode mode) {
		boolean memoryOptimized = environment().majorVersion() >= 12 || "Azure SQL".equals(environment().product());
		boolean resumable = environment().resumable();
		StringBuilder in = new StringBuilder();
		for (Long id : tableIds) {
			if (!in.isEmpty()) {
				in.append(", ");
			}
			in.append(id.longValue());
		}
		String memory = memoryOptimized ? "t.is_memory_optimized" : "CAST(0 AS bit)";
		return "SELECT s.name AS schema_name, t.name AS table_name, t.object_id, i.name AS index_name, i.index_id, "
				+ "i.type, i.is_disabled, i.is_hypothetical, i.allow_page_locks, " + memory + " AS memory_optimized, "
				+ "p.partition_number, pc.partition_count, ps.row_count, ps.fragmentation, ps.page_count, ps.density, "
				+ "lob.legacy_lob, lob.max_lob, k.computed_key, k.timestamp_key, k.lob_include, "
				+ (resumable ? "ro.start_time, ro.percent_complete " : "NULL AS start_time, NULL AS percent_complete ")
				+ "FROM sys.tables t JOIN sys.schemas s ON s.schema_id = t.schema_id "
				+ "JOIN sys.indexes i ON i.object_id = t.object_id "
				+ "JOIN sys.partitions p ON p.object_id = i.object_id AND p.index_id = i.index_id "
				+ "CROSS APPLY (SELECT COUNT(*) AS partition_count FROM sys.partitions p2 "
				+ "WHERE p2.object_id = i.object_id AND p2.index_id = i.index_id) pc "
				+ "OUTER APPLY (SELECT COUNT(*) AS row_count, MAX(x.avg_fragmentation_in_percent) AS fragmentation, "
				+ "MAX(x.page_count) AS page_count, MAX(x.avg_page_space_used_in_percent) AS density "
				+ "FROM sys.dm_db_index_physical_stats(DB_ID(), t.object_id, i.index_id, p.partition_number, '"
				+ mode.name() + "') x WHERE i.type IN (1, 2) AND i.is_disabled = 0 AND i.is_hypothetical = 0"
				+ (memoryOptimized ? " AND t.is_memory_optimized = 0" : "")
				+ " AND x.index_level = 0 AND x.alloc_unit_type_desc = 'IN_ROW_DATA') ps "
				+ "OUTER APPLY (SELECT MAX(CASE WHEN ty.name IN ('text', 'ntext', 'image') THEN 1 ELSE 0 END) AS legacy_lob, "
				+ "MAX(CASE WHEN c.max_length = -1 OR ty.name = 'xml' THEN 1 ELSE 0 END) AS max_lob "
				+ "FROM sys.columns c JOIN sys.types ty ON ty.user_type_id = c.user_type_id "
				+ "WHERE c.object_id = t.object_id AND (i.type = 1 OR c.column_id IN (SELECT ic.column_id "
				+ "FROM sys.index_columns ic WHERE ic.object_id = i.object_id AND ic.index_id = i.index_id))) lob "
				+ "OUTER APPLY (SELECT MAX(CASE WHEN ic.is_included_column = 0 AND c.is_computed = 1 THEN 1 ELSE 0 END) AS computed_key, "
				+ "MAX(CASE WHEN ic.is_included_column = 0 AND ty.name = 'timestamp' THEN 1 ELSE 0 END) AS timestamp_key, "
				+ "MAX(CASE WHEN ic.is_included_column = 1 AND (c.max_length = -1 OR ty.name IN ('text', 'ntext', 'image', 'xml')) "
				+ "THEN 1 ELSE 0 END) AS lob_include "
				+ "FROM sys.index_columns ic JOIN sys.columns c ON c.object_id = ic.object_id AND c.column_id = ic.column_id "
				+ "JOIN sys.types ty ON ty.user_type_id = c.user_type_id "
				+ "WHERE ic.object_id = i.object_id AND ic.index_id = i.index_id) k "
				+ (resumable
						? "OUTER APPLY (SELECT TOP 1 r.start_time, r.percent_complete FROM sys.index_resumable_operations r "
								+ "WHERE r.object_id = i.object_id AND r.index_id = i.index_id AND r.state = 1) ro "
						: "")
				+ "WHERE t.is_ms_shipped = 0 AND t.object_id IN (" + in + ") "
				+ "ORDER BY s.name, t.name, i.index_id, p.partition_number";
	}

	private static IndexMeasurement measurement(ResultSet rs) throws SQLException {
		int type = rs.getInt("type");
		IndexKind kind = switch (type) {
		case 0 -> IndexKind.HEAP;
		case 1 -> IndexKind.CLUSTERED;
		case 2 -> IndexKind.NONCLUSTERED;
		case 3 -> IndexKind.XML;
		case 4 -> IndexKind.SPATIAL;
		case 5, 6 -> IndexKind.COLUMNSTORE;
		case 7 -> IndexKind.HASH;
		default -> IndexKind.OTHER;
		};
		int rows = rs.getInt("row_count");
		boolean measured = rows > 0;
		double fragmentation = rs.getDouble("fragmentation");
		long pages = rs.getLong("page_count");
		double density = rs.getDouble("density");
		Double pageDensity = rs.wasNull() ? null : density;
		String restriction = null;
		if (rs.getInt("computed_key") == 1) {
			restriction = "the index has a computed key column";
		} else if (rs.getInt("timestamp_key") == 1) {
			restriction = "the index has a timestamp (rowversion) key column";
		} else if (rs.getInt("lob_include") == 1) {
			restriction = "the index has LOB included columns";
		}
		Timestamp started = rs.getTimestamp("start_time");
		PausedRebuild paused = started == null ? null
				: new PausedRebuild(started.toInstant(), rs.getDouble("percent_complete"));
		return new IndexMeasurement(rs.getString("schema_name"), rs.getString("table_name"), rs.getLong("object_id"),
				rs.getString("index_name"), rs.getInt("index_id"), kind, rs.getInt("partition_number"),
				rs.getInt("partition_count"), measured, fragmentation, pages, pageDensity, measured ? rows : 1,
				rs.getBoolean("is_disabled"), rs.getBoolean("is_hypothetical"), rs.getBoolean("allow_page_locks"),
				rs.getBoolean("memory_optimized"), rs.getInt("legacy_lob") == 1, rs.getInt("max_lob") == 1, restriction,
				paused);
	}

	@Override
	public String readPermissionProblem(Connection connection) throws SQLException {
		boolean performanceState = environment == null ? false : environment.majorVersion() >= 16;
		String sql = "SELECT HAS_PERMS_BY_NAME(NULL, 'DATABASE', 'VIEW DATABASE STATE')"
				+ (performanceState ? ", HAS_PERMS_BY_NAME(NULL, 'DATABASE', 'VIEW DATABASE PERFORMANCE STATE')" : "");
		try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery(sql)) {
			rs.next();
			if (rs.getInt(1) == 1 || performanceState && rs.getInt(2) == 1) {
				return null;
			}
		}
		return "The user needs VIEW DATABASE STATE" + (performanceState ? " or VIEW DATABASE PERFORMANCE STATE" : "")
				+ " to measure indexes";
	}

	@Override
	public String alterPermissionProblem(Connection connection, TableIdentity table) throws SQLException {
		return alterProblem(connection, table);
	}

	static String alterProblem(Connection connection, TableIdentity table) throws SQLException {
		try (PreparedStatement ps = connection
				.prepareStatement("SELECT HAS_PERMS_BY_NAME(QUOTENAME(?) + '.' + QUOTENAME(?), 'OBJECT', 'ALTER')")) {
			ps.setString(1, table.schemaName());
			ps.setString(2, table.tableName());
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next() && rs.getInt(1) == 1) {
					return null;
				}
			}
		}
		return "The user needs ALTER on " + table.schemaName() + "." + table.tableName();
	}

	static String quote(String name) {
		return "[" + name.replace("]", "]]") + "]";
	}

	private static String target(IndexMeasurement m) {
		return "ALTER INDEX " + quote(m.indexName()) + " ON " + quote(m.schemaName()) + "." + quote(m.tableName());
	}

	private static String partition(IndexMeasurement m) {
		return m.partitioned() ? " PARTITION = " + m.partitionNumber() : "";
	}

	@Override
	public String reorganize(IndexMeasurement measurement) {
		return target(measurement) + " REORGANIZE" + partition(measurement);
	}

	@Override
	public String rebuild(IndexPlanItem item, IndexPolicy.Rebuild settings, long maxDurationMinutes) {
		IndexMeasurement m = item.measurement();
		List<String> options = new ArrayList<>();
		if (item.online()) {
			String online = "ONLINE = ON";
			IndexPolicy.LowPriority low = settings.waitAtLowPriority();
			if (low != null && environment().waitAtLowPriority()) {
				online += " (WAIT_AT_LOW_PRIORITY (MAX_DURATION = " + low.maxDuration().toMinutes()
						+ " MINUTES, ABORT_AFTER_WAIT = " + low.abortAfterWait().name() + "))";
			}
			options.add(online);
		}
		// offline is the default; before 2014 a single partition rebuild does not
		// accept the ONLINE option at all
		if (item.resumable()) {
			options.add("RESUMABLE = ON");
			options.add("MAX_DURATION = " + Math.max(1, maxDurationMinutes) + " MINUTES");
		} else if (settings.sortInTempdb()) {
			options.add("SORT_IN_TEMPDB = ON");
		}
		if (settings.maxDop() != null) {
			options.add("MAXDOP = " + settings.maxDop());
		}
		return target(m) + " REBUILD" + partition(m)
				+ (options.isEmpty() ? "" : " WITH (" + String.join(", ", options) + ")");
	}

	@Override
	public String resume(IndexMeasurement measurement, long maxDurationMinutes) {
		return target(measurement) + " RESUME WITH (MAX_DURATION = " + Math.max(1, maxDurationMinutes) + " MINUTES)";
	}

	@Override
	public String abort(IndexMeasurement measurement) {
		return target(measurement) + " ABORT";
	}

	@Override
	public PausedRebuild paused(Connection connection, IndexMeasurement measurement) throws SQLException {
		if (environment != null && !environment.resumable()) {
			return null;
		}
		try (PreparedStatement ps = connection.prepareStatement("SELECT TOP 1 start_time, percent_complete "
				+ "FROM sys.index_resumable_operations WHERE object_id = ? AND index_id = ? AND state = 1")) {
			ps.setLong(1, measurement.tableId());
			ps.setInt(2, measurement.indexId());
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next() ? new PausedRebuild(rs.getTimestamp(1).toInstant(), rs.getDouble(2)) : null;
			}
		}
	}
}
