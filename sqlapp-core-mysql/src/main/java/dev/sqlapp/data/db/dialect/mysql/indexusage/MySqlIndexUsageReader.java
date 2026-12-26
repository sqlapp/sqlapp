/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.indexusage;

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

import dev.sqlapp.data.db.indexusage.IndexInfo;
import dev.sqlapp.data.db.indexusage.IndexInfo.Key;
import dev.sqlapp.data.db.indexusage.IndexInfo.Role;
import dev.sqlapp.data.db.indexusage.IndexUsageRead;
import dev.sqlapp.data.db.indexusage.IndexUsageRead.ForeignKeyInfo;
import dev.sqlapp.data.db.indexusage.IndexUsageReader;
import dev.sqlapp.data.diagnostics.DiagnosticTarget;

/**
 * Index definitions and statistics of MySQL 5.7 and later, and the base for
 * MariaDB. The counters come from the performance schema. The views are read one by one and combined here,
 * because their name columns ignore case, so a join would mix tables whose names
 * differ only in case.
 */
public class MySqlIndexUsageReader implements IndexUsageReader {

	private static final String USER_SCHEMAS = " NOT IN ('mysql', 'sys', 'performance_schema', 'information_schema')";

	private static final String VARIABLES = "SHOW GLOBAL VARIABLES WHERE Variable_name IN ('performance_schema', "
			+ "'read_only', 'partial_revokes', 'innodb_page_size', 'lower_case_table_names')";

	private static final String STATUS = "SHOW GLOBAL STATUS WHERE Variable_name IN ('Uptime', "
			+ "'Performance_schema_index_stat_lost', 'Performance_schema_table_instances_lost')";

	/** The privilege on every database; one that comes from a role is not listed. */
	private static final String GLOBAL_SELECT = "SELECT COUNT(*) FROM information_schema.USER_PRIVILEGES "
			+ "WHERE PRIVILEGE_TYPE = 'SELECT' AND GRANTEE = CONCAT(QUOTE(LEFT(CURRENT_USER(), "
			+ "CHAR_LENGTH(CURRENT_USER()) - CHAR_LENGTH(SUBSTRING_INDEX(CURRENT_USER(), '@', -1)) - 1)), '@', "
			+ "QUOTE(SUBSTRING_INDEX(CURRENT_USER(), '@', -1)))";

	private static final String SWITCHES = "SELECT (SELECT ENABLED FROM performance_schema.setup_instruments "
			+ "WHERE NAME = 'wait/io/table/sql/handler') AS instrument, (SELECT ENABLED FROM "
			+ "performance_schema.setup_consumers WHERE NAME = 'global_instrumentation') AS consumer";

	private static final String OBJECT_RULES = "SELECT OBJECT_SCHEMA, OBJECT_NAME, ENABLED "
			+ "FROM performance_schema.setup_objects WHERE OBJECT_TYPE = 'TABLE'";

	/** The row without an index name counts inserts and reads without an index. */
	private static final String COUNTERS = "SELECT OBJECT_SCHEMA, OBJECT_NAME, INDEX_NAME, COUNT_READ, COUNT_WRITE "
			+ "FROM performance_schema.table_io_waits_summary_by_index_usage WHERE OBJECT_TYPE = 'TABLE' "
			+ "AND OBJECT_SCHEMA" + USER_SCHEMAS;

	private static final String SIZES = "SELECT database_name, table_name, index_name, stat_value "
			+ "FROM mysql.innodb_index_stats WHERE stat_name = 'size'";

	private static final String INDEX_COLUMNS = "SELECT UPPER(COLUMN_NAME) FROM information_schema.COLUMNS "
			+ "WHERE TABLE_SCHEMA = 'information_schema' AND TABLE_NAME = 'STATISTICS'";

	private static final String TABLES = "SELECT TABLE_SCHEMA, TABLE_NAME, UNIX_TIMESTAMP(CREATE_TIME) AS created "
			+ "FROM information_schema.TABLES WHERE TABLE_TYPE IN ('BASE TABLE', 'SYSTEM VERSIONED') AND TABLE_SCHEMA" + USER_SCHEMAS;

	private static final String FOREIGN_KEYS = "SELECT TABLE_SCHEMA, TABLE_NAME, CONSTRAINT_NAME, COLUMN_NAME, "
			+ "REFERENCED_TABLE_SCHEMA, REFERENCED_TABLE_NAME, REFERENCED_COLUMN_NAME "
			+ "FROM information_schema.KEY_COLUMN_USAGE WHERE REFERENCED_TABLE_NAME IS NOT NULL "
			+ "AND TABLE_SCHEMA" + USER_SCHEMAS + " ORDER BY ORDINAL_POSITION";

	/** Types whose searches are counted; a search of a FULLTEXT index is not. */
	private static final Set<String> COUNTED_TYPES = Set.of("BTREE", "HASH", "SPATIAL");

	/** SELECT, EXECUTE and other access denied. */
	private static final Set<Integer> PERMISSION_ERRORS = Set.of(1044, 1142, 1143, 1227);

	/**
	 * The visibility exists from 8.0, expressions from 8.0.13 and the counterpart of
	 * the visibility in MariaDB from 10.6.
	 */
	static String indexSql(final Set<String> columns) {
		final String visible = columns.contains("IS_VISIBLE") ? "IS_VISIBLE"
				: columns.contains("IGNORED") ? "CASE IGNORED WHEN 'YES' THEN 'NO' ELSE 'YES' END" : "'YES'";
		return "SELECT TABLE_SCHEMA, TABLE_NAME, INDEX_NAME, SEQ_IN_INDEX, NON_UNIQUE, COLUMN_NAME, COLLATION, "
				+ "SUB_PART, INDEX_TYPE, COMMENT, " + visible + " AS visible, " + (columns.contains("EXPRESSION") ? "EXPRESSION" : "NULL")
				+ " AS key_expression FROM information_schema.STATISTICS WHERE TABLE_SCHEMA" + USER_SCHEMAS
				+ " ORDER BY TABLE_SCHEMA, TABLE_NAME, INDEX_NAME, SEQ_IN_INDEX";
	}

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
			final List<String> notes = new ArrayList<>();
			Counters counters = null;
			String unavailable = null;
			if (isOn(variables, "performance_schema")) {
				try {
					counters = counters(statement, names, lost(status));
					if (!counters.enabled) {
						unavailable = "The performance schema does not count table reads: the instrument "
								+ "wait/io/table/sql/handler or the consumer global_instrumentation is off.";
					}
				} catch (final SQLException e) {
					if (!PERMISSION_ERRORS.contains(e.getErrorCode())) {
						throw e;
					}
					unavailable = "The counters need the privilege SELECT on performance_schema: " + e.getMessage();
				}
			} else {
				unavailable = "The performance schema is off, so reads are not counted.";
			}
			final Map<List<String>, Long> sizes = sizes(statement, names, variables, notes);
			final Collection<Row> rows = rows(statement, names);
			final Set<UniqueIndex> withoutOverlaps = withoutOverlaps(statement, rows);
			final List<ForeignKey> foreignKeys = foreignKeys(statement, names, rows);
			final Map<List<String>, Instant> created = created(statement, names);
			final Set<Row> targets = foreignKeyTargets(rows, foreignKeys);
			final List<IndexInfo> indexes = new ArrayList<>();
			boolean uncounted = false;
			final Set<String> uncountedTypes = new TreeSet<>();
			for (final Row row : rows) {
				final boolean countedType = COUNTED_TYPES.contains(row.type);
				final Long reads = unavailable == null && countedType ? counters.reads(row) : null;
				uncounted |= unavailable == null && countedType && reads == null;
				if (!countedType) {
					uncountedTypes.add(row.type);
				}
				indexes.add(row.build(withoutOverlaps.contains(row.unique()), targets.contains(row), sizes.get(row.id), reads,
						unavailable == null ? counters.writes.get(row.table()) : null, created.get(row.table())));
			}
			if (uncounted) {
				notes.add("Reads of some tables are not counted: setup_objects of the performance schema leaves them "
						+ "out, or it ran out of memory for them. Their indexes are not judged by reads.");
			}
			for (final String type : uncountedTypes) {
				notes.add("Searches of " + type + " indexes are not counted, so these indexes are not judged by reads.");
			}
			notes.add("The server leaves no trace when the counters are cleared by RENAME TABLE or by truncating the "
					+ "performance schema, or when they were switched on after the start of the server.");
			if (!countsLookupsWithoutRow(connection.getMetaData().getDatabaseMajorVersion())) {
				notes.add("This server does not count a lookup that finds no row.");
			}
			if (!Set.of("OFF", "0").contains(variables.getOrDefault("read_only", "OFF"))) {
				notes.add("This server is read-only, so it can be a replica. Reads on other servers are not included.");
			}
			return new IndexUsageRead(indexes, foreignKeys.stream().map(ForeignKey::info).toList(), true, readAt,
					readAt.minusSeconds(Long.parseLong(status.get("Uptime"))), unavailable, true,
					incompleteReason(statement, variables),
					List.of("information_schema.STATISTICS", "information_schema.TABLES",
							"information_schema.KEY_COLUMN_USAGE",
							"performance_schema.table_io_waits_summary_by_index_usage", "mysql.innodb_index_stats"),
					notes);
		}
	}

	/** Whether a lookup that finds no row is counted as a read. */
	protected boolean countsLookupsWithoutRow(final int majorVersion) {
		return majorVersion >= 8;
	}

	/** A unique index. */
	public record UniqueIndex(String schema, String table, String name) {
	}

	/**
	 * Finds unique indexes that also forbid overlapping periods. MySQL has none.
	 *
	 * @param candidates unique indexes with the keys of another unique index of the
	 *                   same table; only for them the difference matters
	 */
	protected Set<UniqueIndex> withoutOverlaps(final Statement statement, final List<UniqueIndex> candidates)
			throws SQLException {
		return Set.of();
	}

	private Set<UniqueIndex> withoutOverlaps(final Statement statement, final Collection<Row> rows)
			throws SQLException {
		final Map<List<Object>, List<UniqueIndex>> sameKeys = new LinkedHashMap<>();
		for (final Row row : rows) {
			if (row.unique && row.keys.size() > 1) {
				sameKeys.computeIfAbsent(List.of(row.table(), row.keys), key -> new ArrayList<>()).add(row.unique());
			}
		}
		final List<UniqueIndex> candidates = sameKeys.values().stream().filter(indexes -> indexes.size() > 1)
				.flatMap(List::stream).toList();
		return candidates.isEmpty() ? Set.of() : withoutOverlaps(statement, candidates);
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

	private static boolean isOn(final Map<String, String> variables, final String name) {
		return "ON".equalsIgnoreCase(variables.get(name)) || "1".equals(variables.get(name));
	}

	private static boolean lost(final Map<String, String> status) {
		return status.entrySet().stream()
				.anyMatch(entry -> entry.getKey().endsWith("_lost") && !"0".equals(entry.getValue()));
	}

	private static String incompleteReason(final Statement statement, final Map<String, String> variables)
			throws SQLException {
		try (ResultSet rs = statement.executeQuery(GLOBAL_SELECT)) {
			rs.next();
			return rs.getInt(1) > 0 && !isOn(variables, "partial_revokes") ? null
					: "The user is not known to have SELECT on every database, and the server leaves out tables "
							+ "without a privilege without notice.";
		}
	}

	private static Counters counters(final Statement statement, final Names names, final boolean lost)
			throws SQLException {
		final Counters counters = new Counters(names, lost);
		try (ResultSet rs = statement.executeQuery(SWITCHES)) {
			rs.next();
			counters.enabled = "YES".equals(rs.getString("instrument")) && "YES".equals(rs.getString("consumer"));
		}
		try (ResultSet rs = statement.executeQuery(OBJECT_RULES)) {
			while (rs.next()) {
				counters.rules.put(names.table(rs.getString("OBJECT_SCHEMA"), rs.getString("OBJECT_NAME")),
						"YES".equals(rs.getString("ENABLED")));
			}
		}
		try (ResultSet rs = statement.executeQuery(COUNTERS)) {
			while (rs.next()) {
				final String schema = rs.getString("OBJECT_SCHEMA");
				final String table = rs.getString("OBJECT_NAME");
				final String index = rs.getString("INDEX_NAME");
				if (index != null) {
					counters.reads.put(names.index(schema, table, index), rs.getLong("COUNT_READ"));
				}
				counters.writes.merge(names.table(schema, table), rs.getLong("COUNT_WRITE"), Long::sum);
			}
		}
		return counters;
	}

	private static Map<List<String>, Long> sizes(final Statement statement, final Names names,
			final Map<String, String> variables, final List<String> notes) throws SQLException {
		final Map<List<String>, Long> sizes = new HashMap<>();
		final long pageSize = Long.parseLong(variables.getOrDefault("innodb_page_size", "16384"));
		try (ResultSet rs = statement.executeQuery(SIZES)) {
			while (rs.next()) {
				sizes.merge(names.index(rs.getString("database_name"), withoutPartition(rs.getString("table_name")),
						rs.getString("index_name")), rs.getLong("stat_value") * pageSize, Long::sum);
			}
		} catch (final SQLException e) {
			if (!PERMISSION_ERRORS.contains(e.getErrorCode())) {
				throw e;
			}
			notes.add("Sizes are not known. They need the privilege SELECT on mysql.innodb_index_stats.");
		}
		return sizes;
	}

	/** The statistics name a partition {@code table#P#partition}, in 8.0 in lower case. */
	static String withoutPartition(final String table) {
		final int partition = table.toLowerCase(Locale.ROOT).indexOf("#p#");
		return partition < 0 ? table : table.substring(0, partition);
	}

	private static Collection<Row> rows(final Statement statement, final Names names) throws SQLException {
		final Set<String> columns = new HashSet<>();
		try (ResultSet rs = statement.executeQuery(INDEX_COLUMNS)) {
			while (rs.next()) {
				columns.add(rs.getString(1));
			}
		}
		final Map<List<String>, Row> rows = new LinkedHashMap<>();
		try (ResultSet rs = statement.executeQuery(indexSql(columns))) {
			while (rs.next()) {
				final List<String> id = names.index(rs.getString("TABLE_SCHEMA"), rs.getString("TABLE_NAME"),
						rs.getString("INDEX_NAME"));
				Row row = rows.get(id);
				if (row == null) {
					row = new Row(id, rs);
					rows.put(id, row);
				}
				final String column = rs.getString("COLUMN_NAME");
				row.keys.add(new Key(column, keyText(column, rs.getString("key_expression"),
						"SPATIAL".equals(row.type) ? null : rs.getString("SUB_PART"), rs.getString("COLLATION"))));
			}
		}
		return rows.values();
	}

	/** Column with the length of its prefix, or expression, and a descending order. */
	static String keyText(final String column, final String expression, final String length, final String order) {
		return (column == null ? expression : column) + (length == null ? "" : "(" + length + ")")
				+ ("D".equals(order) ? " DESC" : "");
	}

	/** The first time from which the counters of a table can be complete. */
	private static Map<List<String>, Instant> created(final Statement statement, final Names names)
			throws SQLException {
		final Map<List<String>, Instant> created = new HashMap<>();
		try (ResultSet rs = statement.executeQuery(TABLES)) {
			while (rs.next()) {
				final long seconds = rs.getLong("created");
				if (!rs.wasNull()) {
					created.put(names.table(rs.getString("TABLE_SCHEMA"), rs.getString("TABLE_NAME")),
							Instant.ofEpochSecond(seconds));
				}
			}
		}
		return created;
	}

	private static List<ForeignKey> foreignKeys(final Statement statement, final Names names,
			final Collection<Row> rows) throws SQLException {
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
					foreignKey = new ForeignKey(schema, table, name, names.table(rs.getString("REFERENCED_TABLE_SCHEMA"),
							rs.getString("REFERENCED_TABLE_NAME")), new ArrayList<>(), new HashSet<>());
					foreignKeys.put(id, foreignKey);
				}
				foreignKey.columns.add(rs.getString("COLUMN_NAME"));
				foreignKey.referencedColumns.add(rs.getString("REFERENCED_COLUMN_NAME").toLowerCase(Locale.ROOT));
			}
		}
		return List.copyOf(foreignKeys.values());
	}

	/**
	 * InnoDB lets a foreign key refer to an index that is not unique. Such an index
	 * is needed unless a unique one starts with the same columns.
	 */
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

	/** Names as keys of a map; index names never depend on case. */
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

	private static final class Counters {
		private final Names names;
		private final boolean lost;
		private boolean enabled;
		private final Map<List<String>, Boolean> rules = new HashMap<>();
		private final Map<List<String>, Long> reads = new HashMap<>();
		private final Map<List<String>, Long> writes = new HashMap<>();

		private Counters(final Names names, final boolean lost) {
			this.names = names;
			this.lost = lost;
		}

		/** A table that was not opened since the start has no counters: no reads. */
		private Long reads(final Row row) {
			if (!isCounted(row.target.schema(), row.target.parent())) {
				return null;
			}
			final Long count = reads.get(row.id);
			return count == null && !lost ? Long.valueOf(0) : count;
		}

		/** The most specific rule decides; without a rule nothing is counted. */
		private boolean isCounted(final String schema, final String table) {
			for (final List<String> key : List.of(names.table(schema, table), names.table(schema, "%"),
					names.table("%", "%"))) {
				final Boolean rule = rules.get(key);
				if (rule != null) {
					return rule;
				}
			}
			return false;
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
			// MyISAM after DISABLE KEYS, and invisible indexes.
			usable = "YES".equals(rs.getString("visible")) && !"disabled".equals(rs.getString("COMMENT"));
		}

		private List<String> table() {
			return id.subList(0, 2);
		}

		private UniqueIndex unique() {
			return new UniqueIndex(target.schema(), target.parent(), target.name());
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

		/** Other types have properties, such as a parser, that are not in the view. */
		private IndexInfo build(final boolean withoutOverlaps, final boolean foreignKeyTarget, final Long size,
				final Long reads, final Long writes, final Instant notBefore) {
			final Role role = "PRIMARY".equals(target.name()) ? Role.PRIMARY_KEY
					: foreignKeyTarget ? Role.FOREIGN_KEY_TARGET : Role.NONE;
			return new IndexInfo(target, type, COUNTED_TYPES.contains(type), "BTREE".equals(type), keys, List.of(), null,
					unique ? withoutOverlaps ? "UNIQUE WITHOUT OVERLAPS" : "UNIQUE" : null, role, usable, size, reads, writes, null, notBefore);
		}
	}
}
