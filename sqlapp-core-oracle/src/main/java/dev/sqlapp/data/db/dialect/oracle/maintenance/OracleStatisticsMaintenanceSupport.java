/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.maintenance;

import static dev.sqlapp.data.db.dialect.oracle.maintenance.OracleIndexMaintenanceSupport.literal;
import static dev.sqlapp.data.db.dialect.oracle.maintenance.OracleIndexMaintenanceSupport.quote;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsMaintenanceSupport;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsMeasurement;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPolicy;

/**
 * Statistics maintenance on Oracle 12.2 (18c dialect) and later with
 * {@code DBMS_STATS.GATHER_TABLE_STATS}, which gathers the statistics of a
 * table, its columns and its indexes together.
 * <p>
 * The modifications are those that Oracle itself counts since the last
 * gathering. A partitioned table is an item, and so is each of its partitions,
 * named by the partition. Gathering the table also gathers its partitions; a
 * partition that is stale alone is gathered alone. The settings of
 * {@code DBMS_STATS.SET_TABLE_PREFS} stay in force.
 * </p>
 * <p>
 * {@code ALL_TAB_MODIFICATIONS} leaves out tables of other users without an
 * error, depending on the version and the privileges. Tables of other users are
 * therefore measured only with {@code DBA_TAB_MODIFICATIONS}.
 * </p>
 */
public class OracleStatisticsMaintenanceSupport implements StatisticsMaintenanceSupport {

	private static final int TABLE_OR_VIEW_DOES_NOT_EXIST = 942;
	private static final int INSUFFICIENT_PRIVILEGES = 1031;

	/**
	 * Counted modifications of a table, partition or subpartition.
	 *
	 * @param at time of the last one that was written to the dictionary, or
	 *           {@code null} when they are still in memory only, which gathering
	 *           writes too
	 */
	record Change(String partition, String subpartition, long inserts, long updates, long deletes, LocalDateTime at) {

		long total() {
			return inserts + updates + deletes;
		}

		/** @return whether it is not older than the statistics of the level above */
		boolean since(LocalDateTime analyzed) {
			return at == null || analyzed == null || at.isAfter(analyzed);
		}
	}

	/** Statistics of a table, or of a partition when it has a name. */
	record Gathered(String partition, int id, Long rows, LocalDateTime at, Duration age, boolean segment,
			boolean locked) {
	}

	private record CatalogTable(TableIdentity identity, boolean external, String granularity, Gathered gathered) {
	}

	@Override
	public String unsupportedReason(Connection connection) {
		return null;
	}

	@Override
	public List<TableIdentity> tables(Connection connection) throws SQLException {
		return OracleIndexMaintenanceSupport.userTables(connection);
	}

	@Override
	public List<StatisticsMeasurement> measure(Connection connection, Collection<Long> tableIds) throws SQLException {
		List<CatalogTable> tables = catalogTables(connection, new HashSet<>(tableIds));
		if (tables.isEmpty()) {
			return List.of();
		}
		TableIdentity only = tables.size() == 1 ? tables.getFirst().identity() : null;
		boolean all = canReadAllModifications(connection);
		String user = sessionUser(connection);
		Map<List<String>, List<Change>> changes = changes(connection, all, only);
		Map<List<String>, List<Gathered>> partitions = partitions(connection, only);
		List<StatisticsMeasurement> result = new ArrayList<>();
		for (CatalogTable table : tables) {
			TableIdentity identity = table.identity();
			List<String> key = List.of(identity.schemaName(), identity.tableName());
			result.addAll(measurements(table, partitions.getOrDefault(key, List.of()),
					changes.getOrDefault(key, List.of()), all || identity.schemaName().equals(user) ? null
							: "the modifications of the table of another user cannot be read; connect as "
									+ identity.schemaName() + " or grant SELECT on SYS.DBA_TAB_MODIFICATIONS"));
		}
		return result;
	}

	private static List<StatisticsMeasurement> measurements(CatalogTable table, List<Gathered> partitions,
			List<Change> changes, String problem) {
		List<StatisticsMeasurement> result = new ArrayList<>();
		String exclusion = table.external() ? "external table"
				: exclusion(table.gathered().locked(), table.granularity(), false);
		result.add(measurement(table.identity(), table.gathered(), changes, exclusion, problem));
		for (Gathered partition : partitions) {
			result.add(measurement(table.identity(), partition, changes,
					table.external() ? exclusion
							: exclusion(table.gathered().locked() || partition.locked(), table.granularity(), true),
					problem));
		}
		return result;
	}

	/** @param granularity the preference of a partitioned table, or {@code null} */
	static String exclusion(boolean locked, String granularity, boolean partition) {
		if (locked) {
			return "the statistics are locked";
		}
		boolean gathered = granularity == null || switch (granularity.toUpperCase(java.util.Locale.ROOT)) {
		case "GLOBAL" -> !partition;
		case "PARTITION", "SUBPARTITION" -> partition;
		default -> true;
		};
		return gathered ? null : "the GRANULARITY preference of the table is " + granularity;
	}

	static StatisticsMeasurement measurement(TableIdentity table, Gathered gathered, List<Change> changes,
			String exclusion, String problem) {
		Change change = change(changes, gathered.partition(), gathered.at());
		long growth = change.inserts() - change.deletes();
		boolean known = gathered.at() != null;
		long rows = gathered.rows() == null ? 0 : gathered.rows();
		// without statistics, the counted rows may be only a part: deleting statistics keeps no count
		long tableRows = known ? Math.max(0, rows + growth) : growth > 0 ? growth : gathered.segment() ? -1 : 0;
		return new StatisticsMeasurement(table.schemaName(), table.tableName(), table.id(), gathered.partition(),
				gathered.id(), tableRows, known ? rows : null, known ? change.total() : null, gathered.at(),
				gathered.age(), false, exclusion, problem);
	}

	/**
	 * The modifications of a partition, or of the table when {@code partition} is
	 * {@code null}. Until Oracle writes the counts from memory to the dictionary, it
	 * shows them for the lowest level only. So the sum of the level below is used when
	 * it is higher. Partitions whose own statistics are older than those of the table
	 * count what the table has seen already, unless it is newer.
	 */
	static Change change(List<Change> changes, String partition, LocalDateTime analyzed) {
		List<Change> own = changes.stream()
				.filter(c -> Objects.equals(c.partition(), partition) && c.subpartition() == null).toList();
		List<Change> below = partition == null
				? changes.stream().map(Change::partition).filter(Objects::nonNull).distinct()
						.map(p -> change(changes.stream().filter(c -> c.since(analyzed)).toList(), p, analyzed)).toList()
				: changes.stream().filter(c -> partition.equals(c.partition()) && c.subpartition() != null
						&& c.since(analyzed)).toList();
		Change ownSum = sum(partition, own);
		Change belowSum = sum(partition, below);
		return belowSum.total() > ownSum.total() ? belowSum : ownSum;
	}

	private static Change sum(String partition, List<Change> changes) {
		return new Change(partition, null, changes.stream().mapToLong(Change::inserts).sum(),
				changes.stream().mapToLong(Change::updates).sum(), changes.stream().mapToLong(Change::deletes).sum(),
				null);
	}

	private static final String AGE = "(SYSDATE - %s.LAST_ANALYZED) * 86400";

	/** A table, or a partition when the statistics have one, can have a row for each scope. */
	private static final String LOCKED = "EXISTS (SELECT 1 FROM ALL_TAB_STATISTICS s WHERE s.OWNER = %1$s "
			+ "AND s.TABLE_NAME = %2$s.TABLE_NAME AND s.OBJECT_TYPE = '%3$s' AND s.STATTYPE_LOCKED IS NOT NULL";

	private static List<CatalogTable> catalogTables(Connection connection, Set<Long> ids) throws SQLException {
		List<CatalogTable> result = new ArrayList<>();
		boolean one = ids.size() == 1;
		try (PreparedStatement ps = connection.prepareStatement("SELECT o.OBJECT_ID, t.OWNER, t.TABLE_NAME, t.EXTERNAL, "
				+ "CASE WHEN t.PARTITIONED = 'YES' THEN DBMS_STATS.GET_PREFS('GRANULARITY', '\"' || t.OWNER || '\"', "
				+ "'\"' || t.TABLE_NAME || '\"') END, t.NUM_ROWS, t.LAST_ANALYZED, " + AGE.formatted("t") + ", "
				+ "CASE WHEN t.PARTITIONED = 'NO' THEN t.SEGMENT_CREATED "
				+ "WHEN EXISTS (SELECT 1 FROM ALL_TAB_PARTITIONS p WHERE p.TABLE_OWNER = t.OWNER "
				+ "AND p.TABLE_NAME = t.TABLE_NAME AND p.SEGMENT_CREATED = 'YES') "
				+ "OR EXISTS (SELECT 1 FROM ALL_TAB_SUBPARTITIONS p WHERE p.TABLE_OWNER = t.OWNER "
				+ "AND p.TABLE_NAME = t.TABLE_NAME AND p.SEGMENT_CREATED = 'YES') THEN 'YES' END, "
				+ "CASE WHEN " + LOCKED.formatted("t.OWNER", "t", "TABLE") + ") THEN 1 ELSE 0 END "
				+ "FROM ALL_TABLES t JOIN ALL_USERS u ON u.USERNAME = t.OWNER AND u.ORACLE_MAINTAINED = 'N' "
				+ "JOIN ALL_OBJECTS o ON o.OWNER = t.OWNER AND o.OBJECT_NAME = t.TABLE_NAME AND o.OBJECT_TYPE = 'TABLE' "
				+ (one ? "WHERE o.OBJECT_ID = ? " : "") + "ORDER BY t.OWNER, t.TABLE_NAME")) {
			if (one) {
				ps.setLong(1, ids.iterator().next());
			}
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					if (ids.contains(rs.getLong(1))) {
						result.add(new CatalogTable(new TableIdentity(rs.getLong(1), rs.getString(2), rs.getString(3)),
								"YES".equals(rs.getString(4)), rs.getString(5), gathered(rs, null, 0, 6)));
					}
				}
			}
		}
		return result;
	}

	private static Map<List<String>, List<Gathered>> partitions(Connection connection, TableIdentity only)
			throws SQLException {
		Map<List<String>, List<Gathered>> result = new HashMap<>();
		try (PreparedStatement ps = connection.prepareStatement("SELECT p.TABLE_OWNER, p.TABLE_NAME, p.PARTITION_NAME, "
				+ "p.PARTITION_POSITION, p.NUM_ROWS, p.LAST_ANALYZED, " + AGE.formatted("p") + ", "
				+ "CASE WHEN p.SEGMENT_CREATED = 'YES' OR EXISTS (SELECT 1 FROM ALL_TAB_SUBPARTITIONS b "
				+ "WHERE b.TABLE_OWNER = p.TABLE_OWNER AND b.TABLE_NAME = p.TABLE_NAME "
				+ "AND b.PARTITION_NAME = p.PARTITION_NAME AND b.SEGMENT_CREATED = 'YES') THEN 'YES' END, "
				+ "CASE WHEN " + LOCKED.formatted("p.TABLE_OWNER", "p", "PARTITION")
				+ " AND s.PARTITION_NAME = p.PARTITION_NAME) THEN 1 ELSE 0 END FROM ALL_TAB_PARTITIONS p "
				+ "JOIN ALL_USERS u ON u.USERNAME = p.TABLE_OWNER AND u.ORACLE_MAINTAINED = 'N' "
				+ (only == null ? "" : "WHERE p.TABLE_OWNER = ? AND p.TABLE_NAME = ? ")
				+ "ORDER BY p.TABLE_OWNER, p.TABLE_NAME, p.PARTITION_POSITION")) {
			bind(ps, only);
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					result.computeIfAbsent(List.of(rs.getString(1), rs.getString(2)), k -> new ArrayList<>())
							.add(gathered(rs, rs.getString(3), rs.getInt(4), 5));
				}
			}
		}
		return result;
	}

	/** Reads rows, time, age, segment and lock from the column {@code first}. */
	private static Gathered gathered(ResultSet rs, String partition, int id, int first) throws SQLException {
		long rows = rs.getLong(first);
		Long knownRows = rs.wasNull() ? null : rows;
		Timestamp at = rs.getTimestamp(first + 1);
		return new Gathered(partition, id, knownRows, at == null ? null : at.toLocalDateTime(),
				at == null ? null : Duration.ofSeconds(Math.max(0, Math.round(rs.getDouble(first + 2)))),
				"YES".equals(rs.getString(first + 3)), rs.getInt(first + 4) == 1);
	}

	private static Map<List<String>, List<Change>> changes(Connection connection, boolean all, TableIdentity only)
			throws SQLException {
		Map<List<String>, List<Change>> result = new HashMap<>();
		try (PreparedStatement ps = connection.prepareStatement("SELECT m.TABLE_OWNER, m.TABLE_NAME, m.PARTITION_NAME, "
				+ "m.SUBPARTITION_NAME, m.INSERTS, m.UPDATES, m.DELETES, m.TIMESTAMP FROM "
				+ (all ? "SYS.DBA_TAB_MODIFICATIONS" : "ALL_TAB_MODIFICATIONS") + " m "
				+ "JOIN ALL_USERS u ON u.USERNAME = m.TABLE_OWNER AND u.ORACLE_MAINTAINED = 'N'"
				+ (only == null ? "" : " WHERE m.TABLE_OWNER = ? AND m.TABLE_NAME = ?"))) {
			bind(ps, only);
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					Timestamp at = rs.getTimestamp(8);
					result.computeIfAbsent(List.of(rs.getString(1), rs.getString(2)), k -> new ArrayList<>())
							.add(new Change(rs.getString(3), rs.getString(4), rs.getLong(5), rs.getLong(6),
									rs.getLong(7), at == null ? null : at.toLocalDateTime()));
				}
			}
		}
		return result;
	}

	private static void bind(PreparedStatement ps, TableIdentity only) throws SQLException {
		if (only != null) {
			ps.setString(1, only.schemaName());
			ps.setString(2, only.tableName());
		}
	}

	private static boolean canReadAllModifications(Connection connection) throws SQLException {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT 1 FROM SYS.DBA_TAB_MODIFICATIONS WHERE 1 = 0")) {
			return true;
		} catch (SQLException e) {
			if (e.getErrorCode() == TABLE_OR_VIEW_DOES_NOT_EXIST || e.getErrorCode() == INSUFFICIENT_PRIVILEGES) {
				return false;
			}
			throw e;
		}
	}

	private static String sessionUser(Connection connection) throws SQLException {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT SYS_CONTEXT('USERENV', 'SESSION_USER') FROM DUAL")) {
			rs.next();
			return rs.getString(1);
		}
	}

	/** From version 23 the privilege can be granted on a schema. */
	@Override
	public String updatePermissionProblem(Connection connection, TableIdentity table) throws SQLException {
		if (table.schemaName().equals(sessionUser(connection))) {
			return null;
		}
		boolean schemaPrivileges = connection.getMetaData().getDatabaseMajorVersion() >= 23;
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT PRIVILEGE FROM SESSION_PRIVS WHERE PRIVILEGE = 'ANALYZE ANY'" + (schemaPrivileges
						? " UNION ALL SELECT PRIVILEGE FROM SESSION_SCHEMA_PRIVS WHERE PRIVILEGE = 'ANALYZE ANY' AND SCHEMA = ?"
						: ""))) {
			if (schemaPrivileges) {
				ps.setString(1, table.schemaName());
			}
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next() ? null
						: "The user must own " + table.schemaName() + "." + table.tableName()
								+ " or have ANALYZE ANY to gather its statistics";
			}
		}
	}

	@Override
	public String sampleProblem(StatisticsPolicy.Sample sample) {
		return sample.mode() == StatisticsPolicy.SampleMode.RESAMPLE
				? "sample RESAMPLE: Oracle cannot repeat the sample of the last gathering; use DEFAULT, FULLSCAN or a percentage"
				: null;
	}

	/** Gathering a table gathers its partitions too. */
	@Override
	public boolean covers(StatisticsMeasurement updated, StatisticsMeasurement other) {
		return updated.tableId() == other.tableId() && updated.name() == null;
	}

	@Override
	public String update(StatisticsMeasurement m, StatisticsPolicy.Sample sample) {
		List<String> arguments = new ArrayList<>();
		arguments.add("ownname => " + literal(quote(m.schemaName())));
		arguments.add("tabname => " + literal(quote(m.tableName())));
		if (m.name() != null) {
			arguments.add("partname => " + literal(quote(m.name())));
			arguments.add("granularity => 'PARTITION'");
		}
		switch (sample.mode()) {
		case FULLSCAN -> arguments.add("estimate_percent => 100");
		case PERCENT -> arguments.add("estimate_percent => " + sample.percent());
		default -> {
			// the preference of the table, which is AUTO_SAMPLE_SIZE unless changed
		}
		}
		return arguments.stream().collect(Collectors.joining(", ", "BEGIN DBMS_STATS.GATHER_TABLE_STATS(", "); END;"));
	}
}
