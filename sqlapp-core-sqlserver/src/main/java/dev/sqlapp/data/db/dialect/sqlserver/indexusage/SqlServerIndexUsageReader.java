/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.indexusage;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.indexusage.IndexInfo;
import dev.sqlapp.data.db.indexusage.IndexInfo.Key;
import dev.sqlapp.data.db.indexusage.IndexInfo.Role;
import dev.sqlapp.data.db.indexusage.IndexUsageRead;
import dev.sqlapp.data.db.indexusage.IndexUsageRead.ForeignKeyInfo;
import dev.sqlapp.data.db.indexusage.IndexUsageReader;
import dev.sqlapp.data.diagnostics.DiagnosticTarget;

/**
 * Index definitions and statistics of SQL Server 2016 and later and Azure SQL.
 * The definitions need {@code VIEW DEFINITION}, otherwise rows are missing
 * without an error; the counters need {@code VIEW SERVER STATE}.
 */
public class SqlServerIndexUsageReader implements IndexUsageReader {

	/** Errors of a missing permission on a dynamic management view. */
	private static final Set<Integer> PERMISSION_ERRORS = Set.of(229, 262, 297, 300);

	/** Clustered, nonclustered, and clustered and nonclustered columnstore. */
	private static final Set<Integer> COUNTED_TYPES = Set.of(1, 2, 5, 6);

	private static final int NONCLUSTERED = 2;

	/** Local times of the server are read as seconds and moved to UTC in Java. */
	private static String seconds(final String expression) {
		return "DATEDIFF_BIG(SECOND, CONVERT(datetime2, '19700101'), " + expression + ")";
	}

	static final String ENVIRONMENT = "SELECT HAS_PERMS_BY_NAME(NULL, 'DATABASE', 'VIEW DEFINITION') AS complete, "
			+ seconds("SYSUTCDATETIME()") + " AS utc_now, " + seconds("SYSDATETIME()") + " AS local_now, "
			+ "(SELECT " + seconds("d.create_date") + " FROM sys.databases d WHERE d.database_id = DB_ID()) AS created, "
			+ "(SELECT CAST(d.is_auto_close_on AS int) FROM sys.databases d WHERE d.database_id = DB_ID()) AS auto_close";

	static final String STARTED = "SELECT " + seconds("sqlserver_start_time") + " FROM sys.dm_os_sys_info";

	static final String COUNTERS = "SELECT u.object_id, u.index_id, u.user_seeks + u.user_scans + u.user_lookups AS reads, "
			+ "u.user_updates AS writes, (SELECT " + seconds("MAX(v.t)")
			+ " FROM (VALUES (u.last_user_seek), (u.last_user_scan), (u.last_user_lookup)) v(t)) AS last_read "
			+ "FROM sys.dm_db_index_usage_stats u WHERE u.database_id = DB_ID()";

	/** One row for each index column; keys come first. */
	static final String INDEXES = "SELECT i.object_id, i.index_id, s.name AS table_schema, o.name AS table_name, "
			+ "i.name AS index_name, i.type, i.type_desc, i.is_unique, i.ignore_dup_key, i.is_primary_key, "
			+ "i.is_unique_constraint, i.is_disabled, i.filter_definition, " + seconds("o.create_date")
			+ " AS table_created, COALESCE(t.is_memory_optimized, 0) AS is_memory_optimized, "
			+ "CASE WHEN ds.type = 'PS' THEN ds.name END AS partition_scheme, "
			+ "CASE WHEN EXISTS (SELECT 1 FROM sys.foreign_keys f WHERE f.referenced_object_id = i.object_id "
			+ "AND f.key_index_id = i.index_id) THEN 1 ELSE 0 END AS is_referenced, z.size_bytes, "
			+ "c.name AS column_name, ic.key_ordinal, ic.is_descending_key FROM sys.indexes i "
			+ "JOIN sys.objects o ON o.object_id = i.object_id JOIN sys.schemas s ON s.schema_id = o.schema_id "
			+ "LEFT JOIN sys.tables t ON t.object_id = i.object_id "
			+ "LEFT JOIN sys.data_spaces ds ON ds.data_space_id = i.data_space_id "
			+ "LEFT JOIN (SELECT p.object_id, p.index_id, SUM(a.used_pages) * 8192 AS size_bytes "
			+ "FROM sys.partitions p JOIN sys.allocation_units a ON a.container_id = "
			+ "CASE WHEN a.type = 2 THEN p.partition_id ELSE p.hobt_id END GROUP BY p.object_id, p.index_id) z "
			+ "ON z.object_id = i.object_id AND z.index_id = i.index_id "
			+ "LEFT JOIN sys.index_columns ic ON ic.object_id = i.object_id AND ic.index_id = i.index_id "
			+ "LEFT JOIN sys.columns c ON c.object_id = ic.object_id AND c.column_id = ic.column_id "
			+ "WHERE o.type IN ('U', 'V') AND o.is_ms_shipped = 0 AND i.index_id > 0 AND i.is_hypothetical = 0 "
			+ "ORDER BY s.name, o.name, i.object_id, i.index_id, CASE WHEN ic.key_ordinal = 0 THEN 1 ELSE 0 END, "
			+ "ic.key_ordinal, c.name";

	static final String FOREIGN_KEYS = "SELECT f.object_id, s.name AS table_schema, t.name AS table_name, "
			+ "f.name AS key_name, c.name AS column_name FROM sys.foreign_keys f "
			+ "JOIN sys.tables t ON t.object_id = f.parent_object_id JOIN sys.schemas s ON s.schema_id = t.schema_id "
			+ "JOIN sys.foreign_key_columns k ON k.constraint_object_id = f.object_id "
			+ "JOIN sys.columns c ON c.object_id = k.parent_object_id AND c.column_id = k.parent_column_id "
			+ "ORDER BY f.object_id, k.constraint_column_id";

	private record Counter(long reads, long writes, Instant lastRead) {
	}

	private record IndexId(long object, int index) {
	}

	@Override
	public IndexUsageRead read(final Connection connection, final int timeoutSeconds) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(timeoutSeconds);
			final boolean complete;
			final long offset;
			final Instant readAt;
			final Instant created;
			final boolean autoClose;
			try (ResultSet rs = statement.executeQuery(ENVIRONMENT)) {
				rs.next();
				complete = rs.getInt("complete") == 1;
				readAt = Instant.ofEpochSecond(rs.getLong("utc_now"));
				offset = offset(rs.getLong("utc_now"), rs.getLong("local_now"));
				created = instant(rs, "created", offset);
				autoClose = rs.getInt("auto_close") == 1;
			}
			Instant since = null;
			String unavailable = null;
			final Map<IndexId, Counter> counters = new HashMap<>();
			try {
				try (ResultSet rs = statement.executeQuery(COUNTERS)) {
					while (rs.next()) {
						counters.put(new IndexId(rs.getLong("object_id"), rs.getInt("index_id")), new Counter(
								rs.getLong("reads"), rs.getLong("writes"), instant(rs, "last_read", offset)));
					}
				}
				try (ResultSet rs = statement.executeQuery(STARTED)) {
					rs.next();
					since = since(Instant.ofEpochSecond(rs.getLong(1) + offset), created, autoClose);
				}
			} catch (final SQLException e) {
				if (!PERMISSION_ERRORS.contains(e.getErrorCode())) {
					throw e;
				}
				unavailable = "The counters cannot be read without the permission VIEW SERVER STATE "
						+ "(VIEW SERVER PERFORMANCE STATE from SQL Server 2022): " + e.getMessage();
			}
			final List<String> notes = new ArrayList<>(List.of(
					"The counters are lost when the instance restarts and when the database is detached or closed.",
					"SQL Server does not record when an index was created. An index created recently also has no reads."));
			if (autoClose) {
				notes.add("AUTO_CLOSE is on, so the counters are lost whenever the last user disconnects.");
			}
			return new IndexUsageRead(indexes(statement, unavailable == null ? counters : null, offset),
					foreignKeys(statement), false, readAt, since, unavailable, false,
					complete ? null
							: "The user does not have VIEW DEFINITION on the database, so the catalog views can leave "
									+ "out indexes without notice.",
					List.of("sys.indexes", "sys.index_columns", "sys.foreign_keys", "sys.partitions",
							"sys.allocation_units", "sys.dm_db_index_usage_stats", "sys.dm_os_sys_info"),
					notes);
		}
	}

	/** Seconds from local time to UTC, without the difference of the two reads. */
	static long offset(final long utc, final long local) {
		return Math.round((utc - local) / 60d) * 60;
	}

	/** The counters start with the instance, or later with the database. */
	static Instant since(final Instant started, final Instant created, final boolean autoClose) {
		if (autoClose || created == null) {
			return null;
		}
		return created.isAfter(started) ? created : started;
	}

	private static Instant instant(final ResultSet rs, final String column, final long offset) throws SQLException {
		final long seconds = rs.getLong(column);
		return rs.wasNull() ? null : Instant.ofEpochSecond(seconds + offset);
	}

	private static List<ForeignKeyInfo> foreignKeys(final Statement statement) throws SQLException {
		final List<ForeignKeyInfo> foreignKeys = new ArrayList<>();
		try (ResultSet rs = statement.executeQuery(FOREIGN_KEYS)) {
			long current = 0;
			String[] names = null;
			List<String> columns = new ArrayList<>();
			while (rs.next()) {
				if (names == null || rs.getLong("object_id") != current) {
					if (names != null) {
						foreignKeys.add(new ForeignKeyInfo(names[0], names[1], names[2], columns));
					}
					current = rs.getLong("object_id");
					names = new String[] { rs.getString("table_schema"), rs.getString("table_name"),
							rs.getString("key_name") };
					columns = new ArrayList<>();
				}
				columns.add(rs.getString("column_name"));
			}
			if (names != null) {
				foreignKeys.add(new ForeignKeyInfo(names[0], names[1], names[2], columns));
			}
		}
		return foreignKeys;
	}

	/** @param counters counters, or {@code null} when they cannot be read */
	private static List<IndexInfo> indexes(final Statement statement, final Map<IndexId, Counter> counters,
			final long offset) throws SQLException {
		final List<IndexInfo> indexes = new ArrayList<>();
		try (ResultSet rs = statement.executeQuery(INDEXES)) {
			IndexId current = null;
			IndexInfo index = null;
			List<Key> keys = new ArrayList<>();
			List<String> included = new ArrayList<>();
			while (rs.next()) {
				final IndexId id = new IndexId(rs.getLong("object_id"), rs.getInt("index_id"));
				if (!id.equals(current)) {
					add(indexes, index, keys, included);
					current = id;
					keys = new ArrayList<>();
					included = new ArrayList<>();
					index = index(rs, id, counters, offset);
				}
				final String column = rs.getString("column_name");
				if (column == null) {
					continue;
				}
				if (rs.getInt("key_ordinal") > 0) {
					keys.add(new Key(column, rs.getBoolean("is_descending_key") ? column + " DESC" : column));
				} else {
					// Included, or the partitioning column that the server adds.
					included.add(column);
				}
			}
			add(indexes, index, keys, included);
		}
		return indexes;
	}

	private static void add(final List<IndexInfo> indexes, final IndexInfo index, final List<Key> keys,
			final List<String> included) {
		if (index != null) {
			indexes.add(new IndexInfo(index.target(), index.method(), index.comparable(), index.prefixSearch(), keys,
					included, index.condition(), index.enforces(), index.role(), index.usable(), index.sizeBytes(),
					index.reads(), index.writes(), index.lastRead(), index.notBefore()));
		}
	}

	private static IndexInfo index(final ResultSet rs, final IndexId id, final Map<IndexId, Counter> counters,
			final long offset) throws SQLException {
		final int type = rs.getInt("type");
		final boolean memoryOptimized = rs.getBoolean("is_memory_optimized");
		// The view has no row for memory-optimized and spatial indexes, and otherwise
		// none for an index that was never used.
		final boolean counted = counters != null && !memoryOptimized && COUNTED_TYPES.contains(type);
		final Counter counter = counted ? counters.getOrDefault(id, new Counter(0, 0, null)) : null;
		final String scheme = rs.getString("partition_scheme");
		final long size = rs.getLong("size_bytes");
		final Long sizeBytes = rs.wasNull() || memoryOptimized ? null : size;
		final Role role = rs.getBoolean("is_primary_key") ? Role.PRIMARY_KEY
				: rs.getBoolean("is_unique_constraint") ? Role.CONSTRAINT
						: rs.getInt("is_referenced") == 1 ? Role.FOREIGN_KEY_TARGET
								: type == 1 || type == 5 ? Role.CLUSTERED : Role.NONE;
		return new IndexInfo(
				new DiagnosticTarget(null, rs.getString("table_schema"), "INDEX", rs.getString("table_name"),
						rs.getString("index_name")),
				rs.getString("type_desc") + (scheme == null ? "" : " ON " + scheme), type == NONCLUSTERED,
				type == NONCLUSTERED, List.of(), List.of(), rs.getString("filter_definition"),
				rs.getBoolean("is_unique") ? "UNIQUE" + (rs.getBoolean("ignore_dup_key") ? " IGNORE_DUP_KEY" : "")
						: null,
				role, !rs.getBoolean("is_disabled"), sizeBytes, counter == null ? null : counter.reads(),
				counter == null ? null : counter.writes(), counter == null ? null : counter.lastRead(),
				instant(rs, "table_created", offset));
	}
}
