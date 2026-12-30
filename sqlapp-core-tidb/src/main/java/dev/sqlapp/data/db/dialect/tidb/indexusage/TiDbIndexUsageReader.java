/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.indexusage;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import dev.sqlapp.data.db.dialect.tidb.health.TiDbHealthCatalogReader;
import dev.sqlapp.data.db.indexusage.IndexInfo;
import dev.sqlapp.data.db.indexusage.IndexInfo.Key;
import dev.sqlapp.data.db.indexusage.IndexInfo.Role;
import dev.sqlapp.data.db.indexusage.IndexUsageRead;
import dev.sqlapp.data.db.indexusage.IndexUsageRead.ForeignKeyInfo;
import dev.sqlapp.data.db.indexusage.IndexUsageReader;
import dev.sqlapp.data.diagnostics.DiagnosticTarget;

/**
 * Index definitions and usage statistics of TiDB 7.5 and later.
 * <p>
 * Index definitions, table creation times and foreign keys are read from
 * {@code information_schema.STATISTICS}, {@code information_schema.TABLES} and
 * {@code information_schema.KEY_COLUMN_USAGE}. Usage counters are read from
 * {@code information_schema.CLUSTER_TIDB_INDEX_USAGE} when available (TiDB 8.0
 * and later); on TiDB 7.5, or when privileges to read usage statistics are
 * missing, duplicate and redundant indexes are still reported and unused index
 * detection is marked unavailable.
 */
public class TiDbIndexUsageReader implements IndexUsageReader {

	private static final Set<String> SYSTEM_SCHEMAS = Set.of("mysql", "sys", "performance_schema",
			"information_schema", "metrics_schema");

	private static final String USER_SCHEMAS = "LOWER(TABLE_SCHEMA) NOT IN ('mysql', 'sys', 'performance_schema', "
			+ "'information_schema', 'metrics_schema')";

	private static final String VARIABLES = "SHOW GLOBAL VARIABLES WHERE Variable_name IN ("
			+ "'read_only', 'partial_revokes', 'lower_case_table_names')";

	private static final String STATUS = "SHOW GLOBAL STATUS WHERE Variable_name = 'Uptime'";

	private static final String HAS_INDEX_USAGE = "SELECT COUNT(*) FROM information_schema.TABLES "
			+ "WHERE UPPER(TABLE_SCHEMA) = 'INFORMATION_SCHEMA' AND UPPER(TABLE_NAME) = 'CLUSTER_TIDB_INDEX_USAGE'";

	private static final String INDEX_USAGE = "SELECT TABLE_SCHEMA, TABLE_NAME, INDEX_NAME, "
			+ "SUM(QUERY_TOTAL) AS query_total, MAX(UNIX_TIMESTAMP(LAST_ACCESS_TIME)) AS last_access "
			+ "FROM information_schema.CLUSTER_TIDB_INDEX_USAGE WHERE " + USER_SCHEMAS
			+ " GROUP BY TABLE_SCHEMA, TABLE_NAME, INDEX_NAME";

	private static final String CLUSTER_START = "SELECT MAX(UNIX_TIMESTAMP(START_TIME)) "
			+ "FROM information_schema.CLUSTER_INFO WHERE LOWER(TYPE) = 'tidb'";

	private static final String INDEXES = "SELECT TABLE_SCHEMA, TABLE_NAME, INDEX_NAME, SEQ_IN_INDEX, NON_UNIQUE, "
			+ "COLUMN_NAME, COLLATION, SUB_PART, INDEX_TYPE, COMMENT, IS_VISIBLE, EXPRESSION "
			+ "FROM information_schema.STATISTICS WHERE " + USER_SCHEMAS
			+ " ORDER BY TABLE_SCHEMA, TABLE_NAME, INDEX_NAME, SEQ_IN_INDEX";

	private static final String TABLES = "SELECT TABLE_SCHEMA, TABLE_NAME, UNIX_TIMESTAMP(CREATE_TIME) AS created "
			+ "FROM information_schema.TABLES WHERE TABLE_TYPE = 'BASE TABLE' AND " + USER_SCHEMAS;

	private static final String FOREIGN_KEYS = "SELECT TABLE_SCHEMA, TABLE_NAME, CONSTRAINT_NAME, COLUMN_NAME, "
			+ "REFERENCED_TABLE_SCHEMA, REFERENCED_TABLE_NAME, REFERENCED_COLUMN_NAME "
			+ "FROM information_schema.KEY_COLUMN_USAGE WHERE REFERENCED_TABLE_NAME IS NOT NULL AND " + USER_SCHEMAS
			+ " ORDER BY ORDINAL_POSITION";

	private static final Set<String> COUNTED_TYPES = Set.of("BTREE");

	/** SELECT, PROCESS and other access denied error codes. */
	private static final Set<Integer> PERMISSION_ERRORS = Set.of(1044, 1142, 1143, 1227);

	static final String UNAVAILABLE_BEFORE_80 = "TiDB index usage statistics require TiDB 8.0 or later "
			+ "(information_schema.CLUSTER_TIDB_INDEX_USAGE is not available on this server).";

	@Override
	public IndexUsageRead read(final Connection connection, final int timeoutSeconds) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(timeoutSeconds);
			final Map<String, String> variables = pairs(statement, VARIABLES);
			final Map<String, String> status = pairs(statement, STATUS);
			final Instant readAt;
			try (ResultSet rs = statement.executeQuery("SELECT UNIX_TIMESTAMP()")) {
				rs.next();
				readAt = Instant.ofEpochSecond(rs.getLong(1));
			}
			final Names names = new Names(!"0".equals(variables.get("lower_case_table_names")));
			final List<String> sources = new ArrayList<>(List.of("information_schema.STATISTICS",
					"information_schema.TABLES", "information_schema.KEY_COLUMN_USAGE"));
			final List<String> notes = new ArrayList<>();
			notes.add("Per-index sizes and write counts are not available from TiDB catalog views and remain unknown.");

			final boolean hasUsageTable = hasIndexUsageTable(statement);
			Map<List<String>, Usage> usage = null;
			String unavailable = null;
			Instant countersSince = null;
			if (hasUsageTable) {
				try {
					usage = readUsage(statement, names);
					sources.add("information_schema.CLUSTER_TIDB_INDEX_USAGE");
					countersSince = clusterStartTime(statement, readAt, status, sources, notes);
					notes.add("CLUSTER_TIDB_INDEX_USAGE is synchronized periodically by TiDB "
							+ "(performance.index-usage-sync-lease), so very recent queries may not yet be reflected, "
							+ "and counters reset when a TiDB SQL node restarts.");
				} catch (final SQLException e) {
					if (!PERMISSION_ERRORS.contains(e.getErrorCode())) {
						throw e;
					}
					unavailable = "Index usage counters need privileges to read "
							+ "information_schema.CLUSTER_TIDB_INDEX_USAGE: " + e.getMessage();
				}
			} else {
				unavailable = UNAVAILABLE_BEFORE_80;
			}

			final Collection<Row> rows = rows(statement, names);
			final List<ForeignKey> foreignKeys = foreignKeys(statement, names);
			final Map<List<String>, Instant> created = created(statement, names);
			final Set<Row> targets = foreignKeyTargets(rows, foreignKeys);
			final List<IndexInfo> indexes = new ArrayList<>();
			final Set<String> uncountedTypes = new TreeSet<>();
			for (final Row row : rows) {
				final boolean countedType = COUNTED_TYPES.contains(row.type);
				if (!countedType) {
					uncountedTypes.add(row.type);
				}
				Long reads = null;
				Instant lastRead = null;
				if (unavailable == null && countedType) {
					final Usage u = usage.get(row.id);
					if (u != null) {
						reads = u.reads;
						lastRead = u.lastRead;
					} else if (!"PRIMARY".equals(row.target.name())) {
						// CLUSTER_TIDB_INDEX_USAGE tracks secondary indexes; a newly created index
						// without a recorded row yet has zero observed reads.
						reads = 0L;
					}
				}
				indexes.add(row.build(targets.contains(row), reads, lastRead, created.get(row.table())));
			}
			for (final String type : uncountedTypes) {
				notes.add("Searches of " + type + " indexes are not counted, so these indexes are not judged by reads.");
			}
			if (!Set.of("OFF", "0").contains(variables.getOrDefault("read_only", "OFF"))) {
				notes.add("This server is read-only. Reads on other clusters are not included.");
			}
			return new IndexUsageRead(indexes, foreignKeys.stream().map(ForeignKey::info).toList(), true, readAt,
					countersSince, unavailable, false, incompleteReason(statement, variables), sources, notes);
		}
	}

	private static boolean hasIndexUsageTable(final Statement statement) throws SQLException {
		try (ResultSet rs = statement.executeQuery(HAS_INDEX_USAGE)) {
			rs.next();
			return rs.getInt(1) > 0;
		}
	}

	private static Map<List<String>, Usage> readUsage(final Statement statement, final Names names)
			throws SQLException {
		final Map<List<String>, Usage> map = new HashMap<>();
		try (ResultSet rs = statement.executeQuery(INDEX_USAGE)) {
			while (rs.next()) {
				final long reads = rs.getLong("query_total");
				final long lastAccess = rs.getLong("last_access");
				final Instant lastRead = rs.wasNull() || lastAccess <= 0 ? null : Instant.ofEpochSecond(lastAccess);
				map.put(names.index(rs.getString("TABLE_SCHEMA"), rs.getString("TABLE_NAME"),
						rs.getString("INDEX_NAME")), new Usage(reads, lastRead));
			}
		}
		return map;
	}

	private static Instant clusterStartTime(final Statement statement, final Instant readAt,
			final Map<String, String> status, final List<String> sources, final List<String> notes)
			throws SQLException {
		try (ResultSet rs = statement.executeQuery(CLUSTER_START)) {
			if (rs.next()) {
				final long seconds = rs.getLong(1);
				if (!rs.wasNull() && seconds > 0) {
					sources.add("information_schema.CLUSTER_INFO");
					return Instant.ofEpochSecond(seconds);
				}
			}
		} catch (final SQLException e) {
			if (!PERMISSION_ERRORS.contains(e.getErrorCode())) {
				throw e;
			}
			notes.add("Cluster node start times could not be read from information_schema.CLUSTER_INFO; "
					+ "falling back to the connected node Uptime.");
		}
		final String uptime = status.get("Uptime");
		return uptime == null ? null : readAt.minusSeconds(Long.parseLong(uptime));
	}

	private static String incompleteReason(final Statement statement, final Map<String, String> variables)
			throws SQLException {
		final List<String> grants = new ArrayList<>();
		try (ResultSet rs = statement.executeQuery("SHOW GRANTS")) {
			while (rs.next()) {
				grants.add(rs.getString(1));
			}
		}
		final boolean partialRevokes = "ON".equalsIgnoreCase(variables.get("partial_revokes"));
		if (TiDbHealthCatalogReader.hasGlobalSelect(grants, partialRevokes, SYSTEM_SCHEMAS)) {
			return null;
		}
		return "The user is not known to have SELECT on every database, and the server leaves out tables "
				+ "without a privilege without notice.";
	}

	private static Map<String, String> pairs(final Statement statement, final String sql) throws SQLException {
		final Map<String, String> pairs = new HashMap<>();
		try (ResultSet rs = statement.executeQuery(sql)) {
			while (rs.next()) {
				pairs.put(rs.getString(1), rs.getString(2));
			}
		}
		return pairs;
	}

	private static Collection<Row> rows(final Statement statement, final Names names) throws SQLException {
		final Map<List<String>, Row> rows = new LinkedHashMap<>();
		try (ResultSet rs = statement.executeQuery(INDEXES)) {
			while (rs.next()) {
				final List<String> id = names.index(rs.getString("TABLE_SCHEMA"), rs.getString("TABLE_NAME"),
						rs.getString("INDEX_NAME"));
				Row row = rows.get(id);
				if (row == null) {
					row = new Row(id, rs);
					rows.put(id, row);
				}
				final String column = rs.getString("COLUMN_NAME");
				row.keys.add(new Key(column, keyText(column, rs.getString("EXPRESSION"),
						rs.getString("SUB_PART"), rs.getString("COLLATION"))));
			}
		}
		return rows.values();
	}

	static String keyText(final String column, final String expression, final String length, final String order) {
		return (column == null ? expression : column) + (length == null ? "" : "(" + length + ")")
				+ ("D".equals(order) ? " DESC" : "");
	}

	private static Map<List<String>, Instant> created(final Statement statement, final Names names)
			throws SQLException {
		final Map<List<String>, Instant> created = new HashMap<>();
		try (ResultSet rs = statement.executeQuery(TABLES)) {
			while (rs.next()) {
				final long seconds = rs.getLong("created");
				if (!rs.wasNull() && seconds > 0) {
					created.put(names.table(rs.getString("TABLE_SCHEMA"), rs.getString("TABLE_NAME")),
							Instant.ofEpochSecond(seconds));
				}
			}
		}
		return created;
	}

	private static List<ForeignKey> foreignKeys(final Statement statement, final Names names) throws SQLException {
		final Map<List<String>, ForeignKey> foreignKeys = new LinkedHashMap<>();
		try (ResultSet rs = statement.executeQuery(FOREIGN_KEYS)) {
			while (rs.next()) {
				final String schema = rs.getString("TABLE_SCHEMA");
				final String table = rs.getString("TABLE_NAME");
				final String name = rs.getString("CONSTRAINT_NAME");
				final List<String> id = new ArrayList<>(names.table(schema, table));
				id.add(name);
				ForeignKey foreignKey = foreignKeys.get(id);
				if (foreignKey == null) {
					foreignKey = new ForeignKey(schema, table, name,
							names.table(rs.getString("REFERENCED_TABLE_SCHEMA"),
									rs.getString("REFERENCED_TABLE_NAME")),
							new ArrayList<>(), new HashSet<>());
					foreignKeys.put(id, foreignKey);
				}
				foreignKey.columns.add(rs.getString("COLUMN_NAME"));
				foreignKey.referencedColumns.add(rs.getString("REFERENCED_COLUMN_NAME").toLowerCase(Locale.ROOT));
			}
		}
		return List.copyOf(foreignKeys.values());
	}

	private static Set<Row> foreignKeyTargets(final Collection<Row> rows, final List<ForeignKey> foreignKeys) {
		final Map<List<String>, List<Row>> tables = new HashMap<>();
		rows.forEach(row -> tables.computeIfAbsent(row.table(), key -> new ArrayList<>()).add(row));
		final Set<Row> targets = new HashSet<>();
		for (final ForeignKey foreignKey : foreignKeys) {
			final List<Row> matching = tables.getOrDefault(foreignKey.referencedTable, List.of()).stream()
					.filter(row -> row.startsWith(foreignKey.referencedColumns)).toList();
			if (matching.stream().noneMatch(row -> row.unique)) {
				targets.addAll(matching);
			}
		}
		return targets;
	}

	private record Usage(long reads, Instant lastRead) {
	}

	private record Names(boolean ignoreCase) {
		private String fold(final String name) {
			return ignoreCase ? name.toLowerCase(Locale.ROOT) : name;
		}

		private List<String> table(final String schema, final String table) {
			return List.of(fold(schema), fold(table));
		}

		private List<String> index(final String schema, final String table, final String index) {
			return List.of(fold(schema), fold(table), index.toLowerCase(Locale.ROOT));
		}
	}

	private record ForeignKey(String schema, String table, String name, List<String> referencedTable,
			List<String> columns, Set<String> referencedColumns) {
		private ForeignKeyInfo info() {
			return new ForeignKeyInfo(schema, table, name, columns);
		}
	}

	private static final class Row {
		private final List<String> id;
		private final DiagnosticTarget target;
		private final String type;
		private final boolean unique;
		private final boolean usable;
		private final List<Key> keys = new ArrayList<>();

		private Row(final List<String> id, final ResultSet rs) throws SQLException {
			this.id = id;
			target = new DiagnosticTarget(null, rs.getString("TABLE_SCHEMA"), "INDEX", rs.getString("TABLE_NAME"),
					rs.getString("INDEX_NAME"));
			type = rs.getString("INDEX_TYPE");
			unique = rs.getInt("NON_UNIQUE") == 0;
			usable = "YES".equalsIgnoreCase(rs.getString("IS_VISIBLE"));
		}

		private List<String> table() {
			return id.subList(0, 2);
		}

		private boolean startsWith(final Set<String> columns) {
			if (!"BTREE".equals(type) || columns.size() > keys.size()) {
				return false;
			}
			final Set<String> leading = new HashSet<>();
			for (final Key key : keys.subList(0, columns.size())) {
				leading.add(key.column() == null ? null : key.column().toLowerCase(Locale.ROOT));
			}
			return leading.equals(columns);
		}

		private IndexInfo build(final boolean foreignKeyTarget, final Long reads, final Instant lastRead,
				final Instant notBefore) {
			final Role role = "PRIMARY".equals(target.name()) ? Role.PRIMARY_KEY
					: foreignKeyTarget ? Role.FOREIGN_KEY_TARGET : Role.NONE;
			return new IndexInfo(target, type, COUNTED_TYPES.contains(type), "BTREE".equals(type), keys, List.of(),
					null, unique ? "UNIQUE" : null, role, usable, null, reads, null, lastRead, notBefore);
		}
	}
}
