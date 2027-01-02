/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.maintenance;

import static dev.sqlapp.data.db.dialect.postgres.maintenance.PostgresIndexMaintenanceSupport.LEAVES;
import static dev.sqlapp.data.db.dialect.postgres.maintenance.PostgresIndexMaintenanceSupport.quote;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsMaintenanceSupport;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsMeasurement;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPolicy;

/**
 * Statistics maintenance on PostgreSQL 10 and later with {@code ANALYZE}, which
 * updates all statistics of a table together.
 * <p>
 * The measurement is that of autovacuum: the rows modified since the last
 * {@code ANALYZE}, manual or automatic. Each partition is measured on its own.
 * Autovacuum never analyzes the partitioned table itself, so it is measured too:
 * its modifications are the difference between the rows of the partitions and
 * its own row count, which its last {@code ANALYZE} wrote, plus the
 * modifications the partitions still count. PostgreSQL keeps that row count and
 * time from version 14. {@code ANALYZE} of a partitioned table also analyzes
 * its partitions.
 * </p>
 * <p>
 * {@code ANALYZE} without permission only warns and succeeds, so the permission
 * is checked before.
 * </p>
 */
public class PostgresStatisticsMaintenanceSupport implements StatisticsMaintenanceSupport {

	private final Set<String> productSchemas;

	/**
	 * @param productSchemas schemas with tables of the product itself, which are left
	 *                       out: the owner of the application tables does not own
	 *                       them, so a policy for the whole database would always
	 *                       fail on them
	 */
	public PostgresStatisticsMaintenanceSupport(String... productSchemas) {
		this.productSchemas = Set.of(productSchemas);
	}

	@Override
	public String unsupportedReason(Connection connection) {
		return null;
	}

	@Override
	public List<TableIdentity> tables(Connection connection) throws SQLException {
		return PostgresIndexMaintenanceSupport.userTables(connection).stream()
				.filter(t -> !productSchemas.contains(t.schemaName())).toList();
	}

	@Override
	public List<StatisticsMeasurement> measure(Connection connection, Collection<Long> tableIds) throws SQLException {
		int majorVersion = connection.getMetaData().getDatabaseMajorVersion();
		List<StatisticsMeasurement> result = new ArrayList<>();
		try (PreparedStatement ps = connection.prepareStatement(MEASURE)) {
			Array ids = connection.createArrayOf("bigint", tableIds.toArray());
			try {
				ps.setArray(1, ids);
				try (ResultSet rs = ps.executeQuery()) {
					while (rs.next()) {
						result.add(measurement(rs, majorVersion));
					}
				}
			} finally {
				ids.free();
			}
		}
		return result;
	}

	/**
	 * {@code reltuples} is -1, or 0 before PostgreSQL 14, when it is unknown. The
	 * times can be NULL, which GREATEST ignores on PostgreSQL but not on EDB
	 * Postgres Advanced Server in Oracle compatibility mode, so MAX takes the later.
	 */
	private static final String MEASURE = LEAVES + ", measured AS (SELECT l.root_id, l.id, l.nspname, l.relname, "
			+ "GREATEST(c.reltuples, 0)::bigint AS analyzed_rows, "
			+ "pg_catalog.pg_stat_get_live_tuples(l.id) AS live_rows, "
			+ "pg_catalog.pg_stat_get_mod_since_analyze(l.id) AS modifications "
			+ "FROM leaves l JOIN pg_catalog.pg_class c ON c.oid = l.id), "
			+ "items AS (SELECT root_id, id, nspname, relname, false AS partitioned, "
			+ "GREATEST(analyzed_rows, live_rows) AS table_rows, analyzed_rows, modifications FROM measured "
			+ "UNION ALL SELECT c.oid, c.oid, n.nspname, c.relname, true, "
			+ "COALESCE(SUM(GREATEST(m.analyzed_rows, m.live_rows)), 0), GREATEST(c.reltuples, 0)::bigint, "
			+ "ABS(COALESCE(SUM(m.analyzed_rows), 0) - GREATEST(c.reltuples, 0)::bigint) "
			+ "+ COALESCE(SUM(m.modifications), 0) "
			+ "FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
			+ "LEFT JOIN measured m ON m.root_id = c.oid WHERE c.relkind = 'p' "
			+ "AND c.oid IN (SELECT root_id FROM tree) GROUP BY c.oid, n.nspname, c.relname, c.reltuples) "
			+ "SELECT i.nspname, i.relname, i.root_id::bigint, i.id::bigint, i.partitioned, i.table_rows::bigint, "
			+ "i.analyzed_rows, i.modifications::bigint, a.last_analyze::timestamp, "
			+ "EXTRACT(EPOCH FROM pg_catalog.clock_timestamp() - a.last_analyze)::bigint, "
			+ "COALESCE((SELECT NOT o.option_value::boolean FROM pg_catalog.pg_options_to_table(c.reloptions) o "
			+ "WHERE o.option_name = 'autovacuum_enabled'), false) "
			+ "FROM items i JOIN pg_catalog.pg_class c ON c.oid = i.id CROSS JOIN LATERAL (SELECT MAX(t.analyzed) "
			+ "AS last_analyze FROM (VALUES (pg_catalog.pg_stat_get_last_analyze_time(i.id)), "
			+ "(pg_catalog.pg_stat_get_last_autoanalyze_time(i.id))) t(analyzed)) a ORDER BY i.partitioned DESC, i.nspname, i.relname";

	private static StatisticsMeasurement measurement(ResultSet rs, int majorVersion) throws SQLException {
		boolean partitioned = rs.getBoolean(5);
		Timestamp last = rs.getTimestamp(9);
		boolean known = last != null;
		return new StatisticsMeasurement(rs.getString(1), rs.getString(2), rs.getLong(3), null, (int) rs.getLong(4),
				rs.getLong(6), known ? rs.getLong(7) : null, known ? rs.getLong(8) : null,
				known ? last.toLocalDateTime() : null, known ? Duration.ofSeconds(Math.max(0, rs.getLong(10))) : null,
				rs.getBoolean(11), partitioned ? partitionedExclusion(majorVersion) : null, null);
	}

	static String partitionedExclusion(int majorVersion) {
		return majorVersion >= 14 ? null
				: "PostgreSQL " + majorVersion + " does not record when a partitioned table was analyzed; "
						+ "its partitions are maintained, run ANALYZE for the table itself yourself";
	}

	@Override
	public String updatePermissionProblem(Connection connection, TableIdentity table) throws SQLException {
		boolean maintain = connection.getMetaData().getDatabaseMajorVersion() >= 17;
		String sql = LEAVES + "SELECT n.nspname, c.relname FROM pg_catalog.pg_class c "
				+ "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
				+ "WHERE (c.oid IN (SELECT id FROM leaves) OR c.oid IN (SELECT root_id FROM tree)) "
				+ "AND NOT pg_catalog.pg_has_role(c.relowner, 'USAGE') "
				+ "AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_database d "
				+ "WHERE d.datname = pg_catalog.current_database() AND pg_catalog.pg_has_role(d.datdba, 'USAGE'))"
				+ (maintain ? " AND NOT pg_catalog.has_table_privilege(c.oid, 'MAINTAIN')" : "")
				+ " ORDER BY 1, 2 LIMIT 1";
		try (PreparedStatement ps = connection.prepareStatement(sql)) {
			Array ids = connection.createArrayOf("bigint", new Object[] { table.id() });
			try {
				ps.setArray(1, ids);
				try (ResultSet rs = ps.executeQuery()) {
					return rs.next() ? "The user must own " + rs.getString(1) + "." + rs.getString(2)
							+ " or the database" + (maintain ? ", or have MAINTAIN on the table," : "")
							+ " to update its statistics" : null;
				}
			} finally {
				ids.free();
			}
		}
	}

	@Override
	public String sampleProblem(StatisticsPolicy.Sample sample) {
		return sample.mode() == StatisticsPolicy.SampleMode.DEFAULT ? null
				: "sample " + sample + ": ANALYZE of PostgreSQL has no sampling option; remove it and set the "
						+ "statistics target with default_statistics_target or ALTER TABLE ... SET STATISTICS";
	}

	/** {@code ANALYZE} of a partitioned table analyzes its partitions too. */
	@Override
	public boolean covers(StatisticsMeasurement updated, StatisticsMeasurement other) {
		return updated.tableId() == other.tableId() && updated.statisticsId() == (int) updated.tableId();
	}

	@Override
	public String update(StatisticsMeasurement measurement, StatisticsPolicy.Sample sample) {
		return "ANALYZE " + quote(measurement.schemaName()) + "." + quote(measurement.tableName());
	}
}
