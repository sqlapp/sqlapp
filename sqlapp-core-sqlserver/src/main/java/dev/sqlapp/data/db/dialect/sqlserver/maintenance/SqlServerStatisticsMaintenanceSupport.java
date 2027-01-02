/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.maintenance;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServerAnalyzeTableFactory;
import dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServerAnalyzeTableFactory.Sampling;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsMaintenanceSupport;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsMeasurement;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPolicy;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/**
 * Statistics maintenance on SQL Server 2008 R2 SP2, 2012 SP1 and later and
 * Azure SQL, the versions that have {@code sys.dm_db_stats_properties}.
 * <p>
 * One statement reads every statistics object of up to 1000 tables. The
 * function returns no row, rather than an error, when the user may not read the
 * statistics, and a row of {@code NULL} for statistics that were never updated;
 * the two are kept apart. {@code UPDATE STATISTICS} turns automatic updates on
 * again unless it says {@code NORECOMPUTE}, so statistics that have the option
 * are updated with it.
 * </p>
 */
public class SqlServerStatisticsMaintenanceSupport implements StatisticsMaintenanceSupport {

	/** Tables measured by one statement. */
	static final int TABLES_PER_STATEMENT = 1000;

	private final Dialect dialect;

	/** Major version; Azure SQL counts as the latest. */
	private int majorVersion;

	public SqlServerStatisticsMaintenanceSupport(Dialect dialect) {
		this.dialect = dialect;
	}

	@Override
	public String unsupportedReason(Connection connection) throws SQLException {
		try (Statement st = connection.createStatement();
				ResultSet rs = st.executeQuery("SELECT CAST(SERVERPROPERTY('EngineEdition') AS int), "
						+ "CAST(SERVERPROPERTY('ProductVersion') AS nvarchar(64))")) {
			rs.next();
			return version(rs.getInt(1), rs.getString(2));
		}
	}

	String version(int engineEdition, String productVersion) {
		if (engineEdition == 5 || engineEdition == 8) {
			majorVersion = Integer.MAX_VALUE;
			return null;
		}
		String[] parts = productVersion.split("\\.");
		majorVersion = part(parts, 0);
		int minor = part(parts, 1);
		int build = part(parts, 2);
		boolean available = majorVersion >= 12 || majorVersion == 11 && build >= 3000
				|| majorVersion == 10 && minor == 50 && build >= 4000;
		return available ? null
				: "SQL Server " + productVersion + " has no sys.dm_db_stats_properties; statistics maintenance needs "
						+ "2008 R2 SP2, 2012 SP1 or later";
	}

	private static int part(String[] parts, int index) {
		try {
			return Integer.parseInt(parts[index]);
		} catch (NumberFormatException | ArrayIndexOutOfBoundsException e) {
			return 0;
		}
	}

	@Override
	public List<TableIdentity> tables(Connection connection) throws SQLException {
		return SqlServerIndexMaintenanceSupport.userTables(connection);
	}

	@Override
	public List<StatisticsMeasurement> measure(Connection connection, Collection<Long> tableIds) throws SQLException {
		List<Long> ids = List.copyOf(tableIds);
		List<StatisticsMeasurement> result = new ArrayList<>();
		for (int from = 0; from < ids.size(); from += TABLES_PER_STATEMENT) {
			List<Long> chunk = ids.subList(from, Math.min(ids.size(), from + TABLES_PER_STATEMENT));
			try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery(measureSql(chunk))) {
				while (rs.next()) {
					result.add(measurement(rs));
				}
			}
		}
		return result;
	}

	/** The measuring statement; table IDs are numbers, written as literals. */
	String measureSql(List<Long> tableIds) {
		String no = "CAST(0 AS bit)";
		return "SELECT s.name AS schema_name, t.name AS table_name, t.object_id, st.name AS stats_name, st.stats_id, "
				+ "st.no_recompute, " + (majorVersion >= 11 ? "st.is_temporary" : no) + " AS is_temporary, "
				+ (majorVersion >= 12 ? "st.is_incremental" : no) + " AS is_incremental, "
				+ (majorVersion >= 12 ? "t.is_memory_optimized" : no) + " AS is_memory_optimized, "
				+ (majorVersion >= 13 ? "t.is_external" : no) + " AS is_external, "
				+ "i.type AS index_type, i.is_disabled, i.is_hypothetical, c.is_disabled AS clustered_disabled, "
				+ "r.table_rows, CASE WHEN sp.object_id IS NULL THEN 0 ELSE 1 END AS readable, sp.last_updated, "
				+ "DATEDIFF(SECOND, sp.last_updated, SYSDATETIME()) AS age_seconds, sp.rows, sp.modification_counter "
				+ "FROM sys.tables t JOIN sys.schemas s ON s.schema_id = t.schema_id "
				+ "JOIN sys.stats st ON st.object_id = t.object_id "
				+ "LEFT JOIN sys.indexes i ON i.object_id = st.object_id AND i.index_id = st.stats_id "
				+ "LEFT JOIN sys.indexes c ON c.object_id = st.object_id AND c.index_id = 1 "
				+ "OUTER APPLY (SELECT SUM(p.rows) AS table_rows FROM sys.partitions p "
				+ "WHERE p.object_id = t.object_id AND p.index_id IN (0, 1)) r "
				+ "OUTER APPLY sys.dm_db_stats_properties(st.object_id, st.stats_id) sp "
				+ "WHERE t.is_ms_shipped = 0 AND t.object_id IN ("
				+ tableIds.stream().map(String::valueOf).collect(Collectors.joining(", ")) + ") "
				+ "ORDER BY s.name, t.name, st.stats_id";
	}

	private static StatisticsMeasurement measurement(ResultSet rs) throws SQLException {
		Timestamp updated = rs.getTimestamp("last_updated");
		long ageSeconds = rs.getLong("age_seconds");
		long rows = rs.getLong("rows");
		long modifications = rs.getLong("modification_counter");
		boolean known = updated != null;
		String problem = rs.getInt("readable") == 1 ? null
				: "sys.dm_db_stats_properties returns nothing; the user needs SELECT on the columns of the statistics";
		return new StatisticsMeasurement(rs.getString("schema_name"), rs.getString("table_name"),
				rs.getLong("object_id"), rs.getString("stats_name"), rs.getInt("stats_id"), rs.getLong("table_rows"),
				known ? rows : null, known ? modifications : null, known ? updated.toLocalDateTime() : null,
				known ? Duration.ofSeconds(Math.max(0, ageSeconds)) : null, rs.getBoolean("no_recompute"),
				exclusion(rs), problem);
	}

	private static String exclusion(ResultSet rs) throws SQLException {
		if (rs.getBoolean("is_external")) {
			return "external table: its statistics cannot be updated";
		}
		if (rs.getBoolean("is_memory_optimized")) {
			return "memory-optimized table";
		}
		if (rs.getBoolean("clustered_disabled")) {
			return "the clustered index of the table is disabled";
		}
		if (rs.getBoolean("is_temporary")) {
			return "temporary statistics of a readable secondary";
		}
		if (rs.getBoolean("is_incremental")) {
			return "incremental statistics: updated by partition";
		}
		if (rs.getBoolean("is_disabled")) {
			return "statistics of a disabled index";
		}
		if (rs.getBoolean("is_hypothetical")) {
			return "statistics of a hypothetical index";
		}
		int type = rs.getInt("index_type");
		return type == 5 || type == 6 ? "statistics of a columnstore index cannot be updated" : null;
	}

	@Override
	public String updatePermissionProblem(Connection connection, TableIdentity table) throws SQLException {
		return SqlServerIndexMaintenanceSupport.alterProblem(connection, table);
	}

	@Override
	public String update(StatisticsMeasurement measurement, StatisticsPolicy.Sample sample) {
		Table table = new Table(measurement.tableName()).setSchemaName(measurement.schemaName());
		SqlServerAnalyzeTableFactory factory = (SqlServerAnalyzeTableFactory) dialect.createSqlFactoryRegistry()
				.getSqlFactory(table, SqlType.ANALYZE);
		factory.getOptions().setDecorateSchemaName(true);
		factory.getOptions().setForceQuoteNames(true);
		factory.setStatisticsNames(List.of(measurement.name()));
		factory.setSampling(switch (sample.mode()) {
		case DEFAULT -> Sampling.serverDefault();
		case FULLSCAN -> Sampling.fullScan();
		case RESAMPLE -> Sampling.resample();
		case PERCENT -> Sampling.percent(sample.percent());
		});
		factory.setNoRecompute(measurement.autoUpdateDisabled());
		return factory.createSql(table).getFirst().getSqlText();
	}
}
