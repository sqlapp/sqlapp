/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.indexusage;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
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
 * Index definitions of Oracle Database 12c and later, and usage from 12.2. No view
 * that needs the Diagnostics Pack, such as {@code DBA_HIST_*}, is read. The views
 * are read one by one and combined here: an expression is a {@code LONG}, which
 * cannot be joined or aggregated.
 */
public class OracleIndexUsageReader implements IndexUsageReader {

	/** The user cannot see the object, or may not read it. */
	private static final Set<Integer> PERMISSION_ERRORS = Set.of(942, 1031, 41900);

	private static final int FETCH_SIZE = 1000;

	private static final String CLOCK = "SELECT " + seconds("CAST(SYS_EXTRACT_UTC(SYSTIMESTAMP) AS DATE)")
			+ " AS utc_now, " + seconds("SYSDATE") + " AS local_now FROM DUAL";

	/**
	 * The counters survive a restart. They cannot be older than their table, the
	 * database or the pluggable database. The start of the instance is a bound too,
	 * because the kind of collection can have changed with it.
	 */
	private static final String COLLECTION = "SELECT u.INDEX_STATS_ENABLED AS enabled, "
			+ "u.INDEX_STATS_COLLECTION_TYPE AS sampled, " + seconds("GREATEST(d.CREATED, i.STARTUP_TIME, "
					+ "(SELECT MAX(o.CREATED) FROM DBA_OBJECTS o WHERE o.OWNER = 'SYS' "
					+ "AND o.OBJECT_NAME = 'WRI$_INDEX_USAGE' AND o.OBJECT_TYPE = 'TABLE'), "
					+ "NVL((SELECT MAX(CAST(p.CREATION_TIME AS DATE)) FROM V$PDBS p "
					+ "WHERE p.CON_ID = TO_NUMBER(SYS_CONTEXT('USERENV', 'CON_ID'))), d.CREATED))")
			+ " AS since, d.DATABASE_ROLE AS role, (SELECT COUNT(*) FROM V$SYSTEM_PARAMETER p "
			+ "WHERE p.NAME IN ('_iut_enable', '_iut_stat_collection_type') AND p.ISMODIFIED <> 'FALSE') AS changed "
			+ "FROM V$INDEX_USAGE_INFO u CROSS JOIN V$DATABASE d CROSS JOIN V$INSTANCE i";

	private static String seconds(final String date) {
		return "ROUND((" + date + " - DATE '1970-01-01') * 86400)";
	}

	private static String userSchemas(final String column) {
		return column + " IN (SELECT USERNAME FROM ALL_USERS WHERE ORACLE_MAINTAINED = 'N')";
	}

	private static String indexSql(final String views) {
		return "SELECT i.OWNER, i.INDEX_NAME, i.TABLE_OWNER, i.TABLE_NAME, i.INDEX_TYPE, i.UNIQUENESS, i.STATUS, "
				+ "i.VISIBILITY, i.FUNCIDX_STATUS, i.INDEXING, i.JOIN_INDEX, p.LOCALITY FROM " + views
				+ "INDEXES i LEFT JOIN " + views + "PART_INDEXES p ON p.OWNER = i.OWNER AND p.INDEX_NAME = i.INDEX_NAME "
				+ "WHERE i.INDEX_TYPE <> 'LOB' AND i.SECONDARY = 'N' AND i.DROPPED = 'NO' "
				// Tables that hold the data of a vector index.
				+ "AND i.TABLE_NAME NOT LIKE 'VECTOR$%' AND " + userSchemas("i.OWNER")
				+ " ORDER BY i.TABLE_OWNER, i.TABLE_NAME, i.INDEX_NAME, i.OWNER";
	}

	@Override
	public IndexUsageRead read(final Connection connection, final int timeoutSeconds) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(timeoutSeconds);
			statement.setFetchSize(FETCH_SIZE);
			final long utcNow;
			final long localNow;
			try (ResultSet rs = statement.executeQuery(CLOCK)) {
				rs.next();
				utcNow = rs.getLong("utc_now");
				localNow = rs.getLong("local_now");
			}
			// The dictionary has the local time of the server.
			final long offset = Math.round((utcNow - localNow) / 60d) * 60;
			final boolean dictionary = canRead(statement, "DBA_INDEXES");
			final String views = dictionary ? "DBA_" : "ALL_";
			final Map<List<String>, Row> rows = rows(statement, views);
			keys(statement, views, rows);
			unusablePartitions(statement, views, rows);
			roles(statement, views, rows);
			created(statement, views, rows, offset);
			final List<String> notes = new ArrayList<>();
			sizes(statement, dictionary, rows, notes);
			final Usage usage = usage(connection.getMetaData(), statement, rows, offset, notes);
			final Set<String> uncounted = new TreeSet<>();
			final List<IndexInfo> indexes = new ArrayList<>();
			for (final Row row : rows.values()) {
				if (!row.isCounted()) {
					uncounted.add(row.type);
				}
				indexes.add(row.build(usage.read));
			}
			for (final String type : uncounted) {
				notes.add("Reads of " + type + " indexes are not known to be counted, so these indexes are not judged "
						+ "by reads.");
			}
			return new IndexUsageRead(indexes, foreignKeys(statement, views), false, Instant.ofEpochSecond(utcNow),
					usage.since, usage.unavailable, false,
					dictionary ? null
							: "The user cannot read the DBA_ views, so only indexes of tables that the user can access "
									+ "are visible.",
					List.of(views + "INDEXES", views + "IND_COLUMNS", views + "IND_EXPRESSIONS", views + "CONSTRAINTS",
							views + "OBJECTS", "DBA_SEGMENTS", "DBA_INDEX_USAGE", "V$INDEX_USAGE_INFO"),
					notes);
		}
	}

	private static boolean canRead(final Statement statement, final String view) throws SQLException {
		try (ResultSet rs = statement.executeQuery("SELECT 1 FROM " + view + " WHERE 1 = 0")) {
			return true;
		} catch (final SQLException e) {
			if (!PERMISSION_ERRORS.contains(e.getErrorCode())) {
				throw e;
			}
			return false;
		}
	}

	private static Map<List<String>, Row> rows(final Statement statement, final String views) throws SQLException {
		final Map<List<String>, Row> rows = new LinkedHashMap<>();
		try (ResultSet rs = statement.executeQuery(indexSql(views))) {
			while (rs.next()) {
				rows.put(List.of(rs.getString("OWNER"), rs.getString("INDEX_NAME")), new Row(rs));
			}
		}
		return rows;
	}

	private static void keys(final Statement statement, final String views, final Map<List<String>, Row> rows)
			throws SQLException {
		final Map<List<Object>, String> expressions = new HashMap<>();
		try (ResultSet rs = statement.executeQuery("SELECT INDEX_OWNER, INDEX_NAME, COLUMN_POSITION, COLUMN_EXPRESSION "
				+ "FROM " + views + "IND_EXPRESSIONS WHERE " + userSchemas("INDEX_OWNER"))) {
			while (rs.next()) {
				expressions.put(List.of(rs.getString(1), rs.getString(2), rs.getInt(3)), rs.getString(4));
			}
		}
		try (ResultSet rs = statement.executeQuery("SELECT INDEX_OWNER, INDEX_NAME, COLUMN_POSITION, COLUMN_NAME, "
				+ "DESCEND FROM " + views + "IND_COLUMNS WHERE " + userSchemas("INDEX_OWNER")
				+ " ORDER BY INDEX_OWNER, INDEX_NAME, COLUMN_POSITION")) {
			while (rs.next()) {
				final Row row = rows.get(List.of(rs.getString(1), rs.getString(2)));
				if (row != null) {
					row.keys.add(key(rs.getString("COLUMN_NAME"),
							expressions.get(List.of(rs.getString(1), rs.getString(2), rs.getInt(3))),
							"DESC".equals(rs.getString("DESCEND"))));
				}
			}
		}
	}

	/** A descending column is stored as an expression that is only its quoted name. */
	static Key key(final String column, final String expression, final boolean descending) {
		String name = expression == null ? column : null;
		if (expression != null && expression.matches("\"[^\"]+\"")) {
			name = expression.substring(1, expression.length() - 1);
		}
		return new Key(name, (name == null ? expression : name) + (descending ? " DESC" : ""));
	}

	/** Queries can fail on an index of which one partition is not usable. */
	private static void unusablePartitions(final Statement statement, final String views,
			final Map<List<String>, Row> rows) throws SQLException {
		for (final String view : List.of("IND_PARTITIONS", "IND_SUBPARTITIONS")) {
			try (ResultSet rs = statement.executeQuery("SELECT DISTINCT INDEX_OWNER, INDEX_NAME FROM " + views + view
					+ " WHERE STATUS = 'UNUSABLE' AND " + userSchemas("INDEX_OWNER"))) {
				while (rs.next()) {
					final Row row = rows.get(List.of(rs.getString(1), rs.getString(2)));
					if (row != null) {
						row.usable = false;
					}
				}
			}
		}
	}

	private static void roles(final Statement statement, final String views, final Map<List<String>, Row> rows)
			throws SQLException {
		try (ResultSet rs = statement.executeQuery("SELECT NVL(INDEX_OWNER, OWNER), INDEX_NAME, CONSTRAINT_TYPE FROM "
				+ views + "CONSTRAINTS WHERE CONSTRAINT_TYPE IN ('P', 'U') AND INDEX_NAME IS NOT NULL AND "
				+ userSchemas("OWNER"))) {
			while (rs.next()) {
				final Row row = rows.get(List.of(rs.getString(1), rs.getString(2)));
				if (row != null && row.role != Role.PRIMARY_KEY) {
					row.role = "P".equals(rs.getString(3)) ? Role.PRIMARY_KEY : Role.CONSTRAINT;
				}
			}
		}
	}

	private static void created(final Statement statement, final String views, final Map<List<String>, Row> rows,
			final long offset) throws SQLException {
		try (ResultSet rs = statement.executeQuery("SELECT OWNER, OBJECT_NAME, " + seconds("CREATED") + " FROM " + views
				+ "OBJECTS WHERE OBJECT_TYPE = 'INDEX' AND " + userSchemas("OWNER"))) {
			while (rs.next()) {
				final Row row = rows.get(List.of(rs.getString(1), rs.getString(2)));
				if (row != null) {
					row.created = Instant.ofEpochSecond(rs.getLong(3) + offset);
				}
			}
		}
	}

	private static void sizes(final Statement statement, final boolean dictionary, final Map<List<String>, Row> rows,
			final List<String> notes) throws SQLException {
		if (!dictionary || !canRead(statement, "DBA_SEGMENTS")) {
			notes.add("Sizes are not known. They need access to DBA_SEGMENTS.");
			return;
		}
		// An index without a segment has no row and needs no space yet.
		rows.values().forEach(row -> row.size = 0L);
		try (ResultSet rs = statement.executeQuery("SELECT OWNER, SEGMENT_NAME, SUM(BYTES) FROM DBA_SEGMENTS "
				+ "WHERE SEGMENT_TYPE LIKE 'INDEX%' AND " + userSchemas("OWNER") + " GROUP BY OWNER, SEGMENT_NAME")) {
			while (rs.next()) {
				final Row row = rows.get(List.of(rs.getString(1), rs.getString(2)));
				if (row != null) {
					row.size = rs.getLong(3);
				}
			}
		}
	}

	private record Usage(boolean read, Instant since, String unavailable) {
	}

	private static Usage usage(final DatabaseMetaData metaData, final Statement statement,
			final Map<List<String>, Row> rows, final long offset, final List<String> notes) throws SQLException {
		if (metaData.getDatabaseMajorVersion() == 12 && metaData.getDatabaseMinorVersion() < 2) {
			return new Usage(false, null, "Oracle Database tracks the usage of indexes from 12.2.");
		}
		try {
			boolean enabled = false;
			boolean sampled = false;
			boolean changed = false;
			Instant since = null;
			try (ResultSet rs = statement.executeQuery(COLLECTION)) {
				if (rs.next()) {
					enabled = rs.getInt("enabled") == 1;
					sampled = rs.getInt("sampled") != 0;
					changed = rs.getInt("changed") > 0;
					since = Instant.ofEpochSecond(rs.getLong("since") + offset);
					if (!"PRIMARY".equals(rs.getString("role"))) {
						notes.add("This database is a standby. Reads on other databases are not included.");
					}
				}
			}
			try (ResultSet rs = statement.executeQuery("SELECT OWNER, NAME, TOTAL_ACCESS_COUNT, " + seconds("LAST_USED")
					+ " AS last_used FROM DBA_INDEX_USAGE")) {
				while (rs.next()) {
					final Row row = rows.get(List.of(rs.getString("OWNER"), rs.getString("NAME")));
					if (row != null) {
						row.reads += rs.getLong("TOTAL_ACCESS_COUNT");
						final long lastUsed = rs.getLong("last_used");
						row.lastRead = rs.wasNull() ? null : Instant.ofEpochSecond(lastUsed + offset);
					}
				}
			}
			notes.add("Oracle Database writes the usage every 15 minutes. Newer reads are not included.");
			return new Usage(enabled, changed ? null : since, undecided(enabled, sampled));
		} catch (final SQLException e) {
			if (!PERMISSION_ERRORS.contains(e.getErrorCode())) {
				throw e;
			}
			return new Usage(false, null, "The usage needs the role SELECT_CATALOG_ROLE or the privilege "
					+ "SELECT ANY DICTIONARY: " + e.getMessage().strip());
		}
	}

	/** Why an index without a read cannot be called unused, or {@code null}. */
	static String undecided(final boolean enabled, final boolean sampled) {
		if (!enabled) {
			return "The tracking of index usage is off.";
		}
		return sampled
				? "Oracle Database tracks only a sample of the executions (INDEX_STATS_COLLECTION_TYPE of "
						+ "V$INDEX_USAGE_INFO is 1, the default), so an index without a recorded read can be in use."
				: null;
	}

	private static List<ForeignKeyInfo> foreignKeys(final Statement statement, final String views)
			throws SQLException {
		final Map<List<String>, List<String>> columns = new LinkedHashMap<>();
		try (ResultSet rs = statement.executeQuery("SELECT c.OWNER, c.TABLE_NAME, c.CONSTRAINT_NAME, k.COLUMN_NAME FROM "
				+ views + "CONSTRAINTS c JOIN " + views + "CONS_COLUMNS k ON k.OWNER = c.OWNER "
				+ "AND k.CONSTRAINT_NAME = c.CONSTRAINT_NAME WHERE c.CONSTRAINT_TYPE = 'R' AND "
				+ userSchemas("c.OWNER") + " ORDER BY c.OWNER, c.TABLE_NAME, c.CONSTRAINT_NAME, k.POSITION")) {
			while (rs.next()) {
				columns.computeIfAbsent(List.of(rs.getString(1), rs.getString(2), rs.getString(3)),
						key -> new ArrayList<>()).add(rs.getString(4));
			}
		}
		final List<ForeignKeyInfo> foreignKeys = new ArrayList<>();
		columns.forEach((key, names) -> foreignKeys.add(new ForeignKeyInfo(key.get(0), key.get(1), key.get(2), names)));
		return foreignKeys;
	}

	private static final class Row {
		private final DiagnosticTarget target;
		private final String type;
		private final String locality;
		private final boolean unique;
		private final boolean partial;
		private final boolean comparable;
		private final List<Key> keys = new ArrayList<>();
		private Role role;
		private boolean usable;
		private Long size;
		private long reads;
		private Instant lastRead;
		private Instant created;

		private Row(final ResultSet rs) throws SQLException {
			final String owner = rs.getString("OWNER");
			final String tableOwner = rs.getString("TABLE_OWNER");
			final String name = rs.getString("INDEX_NAME");
			target = new DiagnosticTarget(null, tableOwner, "INDEX", rs.getString("TABLE_NAME"),
					owner.equals(tableOwner) ? name : owner + "." + name);
			type = rs.getString("INDEX_TYPE");
			locality = rs.getString("LOCALITY");
			unique = "UNIQUE".equals(rs.getString("UNIQUENESS"));
			partial = "PARTIAL".equals(rs.getString("INDEXING"));
			// The partitions of a global index and the join of a bitmap join index are not read.
			comparable = isCounted() && !"GLOBAL".equals(locality) && !"YES".equals(rs.getString("JOIN_INDEX"));
			role = type.startsWith("IOT") || "CLUSTER".equals(type) ? Role.CLUSTERED : Role.NONE;
			usable = !"UNUSABLE".equals(rs.getString("STATUS")) && !"INVISIBLE".equals(rs.getString("VISIBILITY"))
					&& !"DISABLED".equals(rs.getString("FUNCIDX_STATUS"));
		}

		private boolean isCounted() {
			return !type.contains("DOMAIN") && !type.contains("VECTOR");
		}

		/** An index with a descending column is a function-based one, but the same kind. */
		private String method() {
			return type.replace("FUNCTION-BASED ", "") + (locality == null ? "" : " " + locality);
		}

		private IndexInfo build(final boolean usageRead) {
			final boolean counted = usageRead && isCounted();
			return new IndexInfo(target, method(), comparable, method().startsWith("NORMAL")
					&& !method().startsWith("NORMAL/REV"), keys, List.of(), partial ? "INDEXING PARTIAL" : null,
					unique ? "UNIQUE" : null, role, usable, size, counted ? Long.valueOf(reads) : null, null,
					counted ? lastRead : null, created);
		}
	}
}
