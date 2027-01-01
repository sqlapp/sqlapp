/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.maintenance;

import static dev.sqlapp.data.db.dialect.db2.maintenance.Db2IndexMaintenanceSupport.adminCmd;
import static dev.sqlapp.data.db.dialect.db2.maintenance.Db2IndexMaintenanceSupport.quote;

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
import java.util.Set;

import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsMaintenanceSupport;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsMeasurement;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPolicy;

/**
 * Statistics maintenance on Db2 LUW 11.5 and later with {@code RUNSTATS}, which
 * collects the statistics of a table, all its data partitions and its indexes
 * together. Each table is one item.
 * <p>
 * The modifications are {@code STATS_ROWS_MODIFIED} of {@code MON_GET_TABLE},
 * which Db2 counts since the last {@code RUNSTATS}. Db2 keeps the count when the
 * database is deactivated, although less exactly, but shows it only for data
 * partitions that were read or changed since the activation. Without that row, a
 * stale table would look unchanged. The tables without it are therefore opened by
 * reading a minimal sample of their pages. No catalog view or administrative
 * function opens tables, so this takes one statement for each of those tables.
 * </p>
 * <p>
 * The instance remembers which measured tables have a statistics profile, and so
 * belongs to one plan or apply.
 * </p>
 */
public class Db2StatisticsMaintenanceSupport implements StatisticsMaintenanceSupport {

	private static final int NOT_AUTHORIZED = -551;

	/** A table of the catalog. */
	record CatalogTable(TableIdentity identity, boolean external, boolean columnOrganized, boolean profile,
			int partitions, long cardinality, LocalDateTime at, Duration age) {
	}

	/** The counters of the open data partitions of a table. */
	static final class Counter {
		private final Set<Integer> partitions = new HashSet<>();
		private long modifications;

		/** @param count rows, or a negative number after the rows were replaced as a whole */
		void add(int partition, long count) {
			partitions.add(partition);
			modifications = modifications < 0 || count < 0 ? -1 : modifications + count;
		}
	}

	private final Set<Long> profiles = new HashSet<>();

	@Override
	public String unsupportedReason(Connection connection) {
		return null;
	}

	@Override
	public List<TableIdentity> tables(Connection connection) throws SQLException {
		return new Db2IndexMaintenanceSupport().tables(connection);
	}

	@Override
	public List<StatisticsMeasurement> measure(Connection connection, Collection<Long> tableIds) throws SQLException {
		Set<Long> ids = new HashSet<>(tableIds);
		Map<List<String>, TableIdentity> identities = new HashMap<>();
		for (TableIdentity table : tables(connection)) {
			if (ids.contains(table.id())) {
				identities.put(key(table), table);
			}
		}
		if (identities.isEmpty()) {
			return List.of();
		}
		TableIdentity only = identities.size() == 1 ? identities.values().iterator().next() : null;
		List<CatalogTable> tables = catalogTables(connection, identities, only);
		Map<Long, String> problems = new HashMap<>();
		Map<List<String>, Counter> counters = Map.of();
		try {
			counters = counters(connection, only);
			if (open(connection, tables, counters, problems)) {
				counters = counters(connection, only);
			}
		} catch (SQLException e) {
			if (e.getErrorCode() != NOT_AUTHORIZED) {
				throw e;
			}
			tables.forEach(t -> problems.put(t.identity().id(), "the modifications cannot be read: "
					+ "GRANT EXECUTE ON FUNCTION SYSPROC.MON_GET_TABLE to the user"));
		}
		List<StatisticsMeasurement> result = new ArrayList<>();
		for (CatalogTable table : tables) {
			if (table.profile()) {
				profiles.add(table.identity().id());
			}
			result.add(measurement(table, counters.get(key(table.identity())), problems.get(table.identity().id())));
		}
		return result;
	}

	private static List<String> key(TableIdentity table) {
		return List.of(table.schemaName(), table.tableName());
	}

	static StatisticsMeasurement measurement(CatalogTable table, Counter counter, String problem) {
		TableIdentity identity = table.identity();
		String unknown = problem == null && !complete(table, counter)
				? "Db2 does not show the modifications of every data partition"
				: problem;
		boolean known = table.at() != null;
		long modifications = counter == null ? 0 : counter.modifications;
		// Db2 counts inserts, updates and deletes together, so the rows of a changed table are not known
		long tableRows = modifications == 0 ? Math.max(0, table.cardinality())
				: !known && table.cardinality() > 0 ? table.cardinality() : -1;
		return new StatisticsMeasurement(identity.schemaName(), identity.tableName(), identity.id(), null, 0, tableRows,
				known ? table.cardinality() : null, known ? modifications : null, table.at(), table.age(), false,
				table.external() ? "external table" : null, unknown);
	}

	private static boolean complete(CatalogTable table, Counter counter) {
		return counter != null && counter.partitions.size() >= table.partitions();
	}

	private static List<CatalogTable> catalogTables(Connection connection, Map<List<String>, TableIdentity> identities,
			TableIdentity only) throws SQLException {
		List<CatalogTable> result = new ArrayList<>();
		// position 27 of PROPERTY marks an external table; detached data partitions have another status
		try (PreparedStatement ps = connection.prepareStatement("SELECT TRIM(t.TABSCHEMA), t.TABNAME, "
				+ "SUBSTR(t.PROPERTY, 27, 1), t.TABLEORG, CASE WHEN t.STATISTICS_PROFILE IS NULL THEN 0 ELSE 1 END, "
				+ "(SELECT COUNT(*) FROM SYSCAT.DATAPARTITIONS p WHERE p.TABSCHEMA = t.TABSCHEMA "
				+ "AND p.TABNAME = t.TABNAME AND p.STATUS IN ('', 'A')), t.CARD, t.STATS_TIME, CURRENT TIMESTAMP "
				+ "FROM SYSCAT.TABLES t WHERE t.TYPE = 'T' AND t.TABSCHEMA NOT LIKE 'SYS%' "
				+ (only == null ? "" : "AND t.TABSCHEMA = ? AND t.TABNAME = ? ")
				+ "ORDER BY t.TABSCHEMA, t.TABNAME")) {
			bind(ps, only);
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					TableIdentity identity = identities.get(List.of(rs.getString(1), rs.getString(2)));
					if (identity != null) {
						Timestamp at = rs.getTimestamp(8);
						Duration age = at == null ? null
								: Duration.between(at.toLocalDateTime(), rs.getTimestamp(9).toLocalDateTime());
						result.add(new CatalogTable(identity, "Y".equals(rs.getString(3)), "C".equals(rs.getString(4)),
								rs.getInt(5) == 1, Math.max(1, rs.getInt(6)), rs.getLong(7),
								at == null ? null : at.toLocalDateTime(),
								age == null || age.isNegative() ? (at == null ? null : Duration.ZERO) : age));
					}
				}
			}
		}
		return result;
	}

	private static Map<List<String>, Counter> counters(Connection connection, TableIdentity only) throws SQLException {
		Map<List<String>, Counter> result = new HashMap<>();
		// Db2 also returns rows of objects that have no name
		try (PreparedStatement ps = connection.prepareStatement("SELECT TRIM(TABSCHEMA), TABNAME, DATA_PARTITION_ID, "
				+ "STATS_ROWS_MODIFIED FROM TABLE(SYSPROC.MON_GET_TABLE("
				+ (only == null ? "NULL, NULL" : "CAST(? AS VARCHAR(128)), CAST(? AS VARCHAR(128))") + ", -2)) "
				+ "WHERE TABSCHEMA IS NOT NULL AND TABNAME IS NOT NULL")) {
			bind(ps, only);
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					result.computeIfAbsent(List.of(rs.getString(1), rs.getString(2)), k -> new Counter())
							.add(rs.getInt(3), rs.getLong(4));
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

	/**
	 * Opens the tables whose counters are not shown.
	 *
	 * @param problems receives why a table cannot be opened
	 * @return whether a table was opened
	 */
	private static boolean open(Connection connection, List<CatalogTable> tables, Map<List<String>, Counter> counters,
			Map<Long, String> problems) throws SQLException {
		boolean opened = false;
		try (Statement st = connection.createStatement()) {
			for (CatalogTable table : tables) {
				if (table.external() || complete(table, counters.get(key(table.identity())))) {
					continue;
				}
				try (ResultSet rs = st.executeQuery(openSql(table))) {
					rs.next();
					opened = true;
				} catch (SQLException e) {
					if (e.getSQLState() != null && e.getSQLState().startsWith("08")) {
						throw e;
					}
					problems.put(table.identity().id(), "Db2 shows the modifications only after the table was read, and"
							+ " reading it failed; the user needs SELECT on the table: " + e.getMessage());
				}
			}
		}
		return opened;
	}

	/** A scan of a minimal sample opens every data partition and reads a few pages of each. */
	static String openSql(CatalogTable table) {
		String name = quote(table.identity().schemaName()) + "." + quote(table.identity().tableName());
		return table.columnOrganized() ? "SELECT 1 FROM " + name + " FETCH FIRST 1 ROW ONLY WITH UR"
				: "SELECT COUNT(*) FROM " + name + " TABLESAMPLE SYSTEM(0.0001) WITH UR";
	}

	@Override
	public String updatePermissionProblem(Connection connection, TableIdentity table) {
		// the server decides: authority can come from an operating system group of the instance
		return null;
	}

	@Override
	public String sampleProblem(StatisticsPolicy.Sample sample) {
		return sample.mode() == StatisticsPolicy.SampleMode.RESAMPLE
				? "sample RESAMPLE: Db2 cannot repeat the sample of the last RUNSTATS; use DEFAULT, FULLSCAN or a percentage"
				: null;
	}

	/** Db2 accepts no other option together with the statistics profile of a table. */
	@Override
	public String update(StatisticsMeasurement m, StatisticsPolicy.Sample sample) {
		String command = "RUNSTATS ON TABLE " + quote(m.schemaName()) + "." + quote(m.tableName());
		if (sample.mode() == StatisticsPolicy.SampleMode.DEFAULT && profiles.contains(m.tableId())) {
			return adminCmd(command + " USE PROFILE");
		}
		return adminCmd(command + " WITH DISTRIBUTION AND SAMPLED DETAILED INDEXES ALL ALLOW WRITE ACCESS"
				+ (sample.mode() == StatisticsPolicy.SampleMode.PERCENT
						? " TABLESAMPLE BERNOULLI(" + sample.percent() + ")"
						: ""));
	}
}
