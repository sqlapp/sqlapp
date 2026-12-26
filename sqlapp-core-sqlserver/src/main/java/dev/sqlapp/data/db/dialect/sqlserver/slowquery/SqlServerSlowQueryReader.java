/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.slowquery;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport;
import dev.sqlapp.data.db.slowquery.SlowQueryAggregation;
import dev.sqlapp.data.db.slowquery.SlowQueryException;
import dev.sqlapp.data.db.slowquery.SlowQueryModule;
import dev.sqlapp.data.db.slowquery.SlowQueryReadOptions;
import dev.sqlapp.data.db.slowquery.SlowQueryReader;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQuerySource;
import dev.sqlapp.data.db.slowquery.SlowQueryStatement;
import dev.sqlapp.data.db.slowquery.SqlLiteralMasker;
import dev.sqlapp.data.db.slowquery.StatementTextMode;
import dev.sqlapp.data.db.slowquery.StatementTextStatus;

/**
 * Reads slow query statistics from SQL Server Query Store (SQL Server 2016+ and
 * Azure SQL). Never enables Query Store or falls back to
 * {@code sys.dm_exec_query_stats}.
 */
public class SqlServerSlowQueryReader implements SlowQueryReader {

	/** SQL Server page size is 8 KB. */
	public static final int PAGE_SIZE_BYTES = 8192;

	/**
	 * Bit 64 in {@code sys.query_context_settings.set_options} indicates
	 * {@code QUOTED_IDENTIFIER ON}.
	 */
	static final int SET_OPTION_QUOTED_IDENTIFIER = 64;

	/** {@code sys.query_store_runtime_stats.execution_type} for aborted executions. */
	static final int EXECUTION_TYPE_ABORTED = 3;

	/** {@code sys.query_store_runtime_stats.execution_type} for failed executions. */
	static final int EXECUTION_TYPE_EXCEPTION = 4;

	private final Dialect dialect;

	public SqlServerSlowQueryReader(Dialect dialect) {
		this.dialect = Objects.requireNonNull(dialect, "dialect");
	}

	@Override
	public SlowQueryReport read(Connection connection, SlowQueryReadOptions options) throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(options, "options");

		QueryStoreOptions qsOptions = readQueryStoreOptions(connection, options.statementTimeoutSeconds());
		if ("OFF".equalsIgnoreCase(qsOptions.actualState())) {
			throw new SlowQueryException("Query Store is OFF in the current database. "
					+ "Enable it before running reportSlowQueries:\n"
					+ "ALTER DATABASE CURRENT SET QUERY_STORE = ON;");
		}
		if ("ERROR".equalsIgnoreCase(qsOptions.actualState())) {
			throw new SlowQueryException("Query Store is in ERROR state in the current database. "
					+ "Recover it before running reportSlowQueries (SQL Server 2017 and later):\n"
					+ "ALTER DATABASE CURRENT SET QUERY_STORE = OFF;\n"
					+ "EXEC sp_query_store_consistency_check;\n"
					+ "ALTER DATABASE CURRENT SET QUERY_STORE = ON;\n"
					+ "ALTER DATABASE CURRENT SET QUERY_STORE (OPERATION_MODE = READ_WRITE);\n"
					+ "(On SQL Server 2016: ALTER DATABASE CURRENT SET QUERY_STORE CLEAR ALL;)");
		}

		Instant windowEnd = qsOptions.reportedAt();
		DatabaseIdentity identity = identify(connection);
		boolean baselineFloorApplied = isBaselineOfSameDatabase(options, identity);
		Instant windowStart = windowStart(options, identity, windowEnd);

		IntervalBounds bounds = readIntervalBounds(connection, windowStart, windowEnd,
				options.statementTimeoutSeconds());
		if (baselineFloorApplied && !bounds.hasSelectedIntervals()) {
			throw new SlowQueryException(
					"No Query Store interval starts at or after the baseline period end (" + windowStart + ").");
		}
		List<AggregatedTextRow> rows = bounds.hasSelectedIntervals()
				? readAggregatedRows(connection, windowStart, windowEnd, options.statementText(),
						options.statementTimeoutSeconds())
				: List.of();

		return buildReport(qsOptions, bounds, windowStart, windowEnd, identity, rows, options);
	}

	/**
	 * Start of the window: {@code window} before now, or the end of the baseline
	 * period when that is later and the baseline is of the same database, so that no
	 * execution is counted in both reports. Package-private for unit testing without
	 * a database.
	 */
	static Instant windowStart(SlowQueryReadOptions options, DatabaseIdentity identity, Instant windowEnd) {
		Instant windowStart = windowEnd.minus(options.effectiveWindow());
		if (isBaselineOfSameDatabase(options, identity) && options.minIntervalStart().isAfter(windowStart)) {
			windowStart = options.minIntervalStart();
		}
		if (!windowStart.isBefore(windowEnd)) {
			throw new SlowQueryException(
					"No Query Store interval is left after the baseline period end (" + windowStart + ").");
		}
		return windowStart;
	}

	private static boolean isBaselineOfSameDatabase(SlowQueryReadOptions options, DatabaseIdentity identity) {
		return options.minIntervalStart() != null && options.baselineIdentity() != null
				&& options.baselineIdentity().isSameAs(identity);
	}

	/**
	 * Builds a {@link SlowQueryReport} from per-{@code (query_hash, object_id,
	 * query_text_id)} rows aggregated in SQL Server. Package-private for unit
	 * testing without a database.
	 */
	static SlowQueryReport buildReport(QueryStoreOptions qsOptions, IntervalBounds bounds, Instant windowStart,
			Instant windowEnd, DatabaseIdentity identity, List<AggregatedTextRow> rows, SlowQueryReadOptions options) {
		List<String> incompleteReasons = new ArrayList<>();
		if ("READ_ONLY".equalsIgnoreCase(qsOptions.actualState())) {
			incompleteReasons.add("Query Store is in READ_ONLY state (readonly_reason=" + qsOptions.readonlyReason()
					+ ").");
		}
		if (bounds.oldestIntervalStart() != null && windowStart.isBefore(bounds.oldestIntervalStart())) {
			incompleteReasons.add("Requested window starts at " + windowStart
					+ ", before the oldest available Query Store interval at " + bounds.oldestIntervalStart() + ".");
		}

		Map<GroupKey, GroupAccumulator> grouped = new LinkedHashMap<>();
		for (AggregatedTextRow row : rows) {
			if (row.executions() <= 0) {
				continue;
			}
			SlowQueryModule module = toModule(row.objectId(), row.schemaName(), row.objectName());
			GroupKey key = new GroupKey(row.queryHashHex(), module);
			grouped.computeIfAbsent(key, k -> new GroupAccumulator(k.queryHashHex(), k.module())).add(row);
		}

		int encryptedCount = 0;
		int restrictedCount = 0;
		int discardedCount = 0;
		int notMaskableCount = 0;
		int unresolvedModuleCount = 0;

		List<SlowQueryStatement> allStatements = new ArrayList<>(grouped.size());
		double totalMeasuredTimeMs = 0.0;

		for (GroupAccumulator acc : grouped.values()) {
			totalMeasuredTimeMs += acc.totalDurationMs;
			if (acc.module != null && !acc.module.resolved()) {
				unresolvedModuleCount++;
			}

			StatementTextStatus textStatus;
			String maskedText = null;
			String fingerprint = null;
			if (options.statementText() == StatementTextMode.NONE) {
				textStatus = StatementTextStatus.NOT_REQUESTED;
			} else if (acc.bestEncrypted) {
				textStatus = StatementTextStatus.ENCRYPTED;
				encryptedCount++;
			} else if (acc.bestRestricted) {
				textStatus = StatementTextStatus.RESTRICTED;
				restrictedCount++;
			} else if (acc.bestSqlText == null) {
				textStatus = StatementTextStatus.DISCARDED;
				discardedCount++;
			} else {
				SqlLiteralMasker.Options maskOptions = acc.bestQuotedIdentifierOn
						? SqlLiteralMasker.Options.SQL_SERVER_QUOTED_IDENTIFIER_ON
						: SqlLiteralMasker.Options.SQL_SERVER_QUOTED_IDENTIFIER_OFF_OR_UNKNOWN;
				SqlLiteralMasker.Result masked = SqlLiteralMasker.mask(acc.bestSqlText, maskOptions);
				if (masked.maskable()) {
					textStatus = StatementTextStatus.SHOWN;
					maskedText = masked.maskedText();
					fingerprint = masked.fingerprint();
				} else {
					textStatus = StatementTextStatus.NOT_MASKABLE;
					notMaskableCount++;
				}
			}

			double meanTimeMs = acc.executions > 0 ? acc.totalDurationMs / acc.executions : 0.0;
			double meanCpuMs = acc.executions > 0 ? acc.totalCpuMs / acc.executions : 0.0;
			long totalLogicalReads = Math.round(acc.totalLogicalReads);
			double meanLogicalReads = acc.executions > 0 ? acc.totalLogicalReads / acc.executions : 0.0;

			allStatements.add(new SlowQueryStatement(acc.queryHashHex, acc.module, null, acc.executions,
					acc.totalDurationMs, meanTimeMs, acc.maxDurationMs, acc.totalCpuMs, meanCpuMs, totalLogicalReads,
					meanLogicalReads, acc.abortedExecutions, acc.failedExecutions, acc.textIds.size(), acc.planCount,
					null, textStatus, maskedText, fingerprint));
		}

		if (unresolvedModuleCount > 0) {
			incompleteReasons.add(unresolvedModuleCount
					+ " statement(s) belong to unresolved modules (either dropped or the login lacks VIEW DEFINITION).");
		}
		if (encryptedCount > 0) {
			incompleteReasons.add(encryptedCount + " statement(s) belong to encrypted modules and have text withheld.");
		}
		if (restrictedCount > 0) {
			incompleteReasons.add(restrictedCount + " statement(s) have restricted text withheld by SQL Server.");
		}
		if (discardedCount > 0) {
			incompleteReasons.add(discardedCount + " statement(s) had no SQL text available in Query Store.");
		}
		if (notMaskableCount > 0) {
			incompleteReasons.add(notMaskableCount
					+ " statement(s) had SQL text withheld because literals could not be masked with certainty.");
		}

		allStatements.sort(Comparator.comparingDouble(SlowQueryStatement::totalTimeMs).reversed()
				.thenComparing(Comparator.comparingLong(SlowQueryStatement::executions).reversed())
				.thenComparing(SlowQueryStatement::identifier));

		int totalStatementCount = allStatements.size();
		boolean truncated = totalStatementCount > options.maxStatements();
		List<SlowQueryStatement> kept = truncated ? allStatements.subList(0, options.maxStatements()) : allStatements;

		Instant periodStart = bounds.selectedStart() != null ? bounds.selectedStart() : windowStart;
		Instant periodEnd;
		if (bounds.selectedEnd() != null && bounds.selectedEnd().isBefore(windowEnd)) {
			periodEnd = bounds.selectedEnd();
		} else {
			periodEnd = windowEnd;
		}

		Map<String, Object> sourceDetails = new LinkedHashMap<>();
		sourceDetails.put("actualState", qsOptions.actualState());
		sourceDetails.put("readonlyReason", qsOptions.readonlyReason());
		sourceDetails.put("queryCaptureMode", qsOptions.queryCaptureMode());
		if (qsOptions.intervalLengthMinutes() != null) {
			sourceDetails.put("intervalLengthMinutes", qsOptions.intervalLengthMinutes());
		}

		boolean complete = incompleteReasons.isEmpty();
		return new SlowQueryReport(SlowQueryReport.FORMAT_VERSION, "Microsoft SQL Server", qsOptions.productVersion(),
				identity != null ? identity : DatabaseIdentity.UNKNOWN, qsOptions.reportedAt(),
				SlowQuerySource.QUERY_STORE, sourceDetails, SlowQueryAggregation.INTERVAL, periodStart, periodEnd,
				PAGE_SIZE_BYTES, complete, incompleteReasons, truncated, totalStatementCount, totalMeasuredTimeMs, null,
				kept);
	}

	private QueryStoreOptions readQueryStoreOptions(Connection connection, int timeoutSeconds) throws SQLException {
		String sql = "SELECT actual_state_desc, readonly_reason, query_capture_mode_desc, "
				+ "interval_length_minutes, CAST(SERVERPROPERTY('ProductVersion') AS nvarchar(64)), "
				+ "CAST(SYSUTCDATETIME() AS datetimeoffset(7)) "
				+ "FROM sys.database_query_store_options";
		try (Statement st = connection.createStatement()) {
			st.setQueryTimeout(timeoutSeconds);
			try (ResultSet rs = st.executeQuery(sql)) {
				if (!rs.next()) {
					throw new SlowQueryException(
							"Query Store options could not be read from sys.database_query_store_options.");
				}
				String actualState = rs.getString(1);
				int readonlyReason = rs.getInt(2);
				String captureMode = rs.getString(3);
				int intervalVal = rs.getInt(4);
				Integer intervalMinutes = rs.wasNull() ? null : intervalVal;
				String productVersion = rs.getString(5);
				Instant reportedAt = readInstant(rs, 6);
				if (reportedAt == null) {
					reportedAt = Instant.now();
				}
				return new QueryStoreOptions(actualState, readonlyReason, captureMode, intervalMinutes, productVersion,
						reportedAt);
			}
		} catch (SQLException e) {
			if (isPermissionError(e)) {
				throw missingPrivilegeException(e);
			}
			throw e;
		}
	}

	private IntervalBounds readIntervalBounds(Connection connection, Instant windowStart, Instant windowEnd,
			int timeoutSeconds) throws SQLException {
		String sql = "SELECT MIN(start_time), "
				+ "MIN(CASE WHEN start_time >= ? AND start_time < ? THEN start_time END), "
				+ "MAX(CASE WHEN start_time >= ? AND start_time < ? THEN end_time END) "
				+ "FROM sys.query_store_runtime_stats_interval";
		try (PreparedStatement ps = connection.prepareStatement(sql)) {
			ps.setQueryTimeout(timeoutSeconds);
			OffsetDateTime startOdt = windowStart.atOffset(ZoneOffset.UTC);
			OffsetDateTime endOdt = windowEnd.atOffset(ZoneOffset.UTC);
			ps.setObject(1, startOdt);
			ps.setObject(2, endOdt);
			ps.setObject(3, startOdt);
			ps.setObject(4, endOdt);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) {
					return new IntervalBounds(readInstant(rs, 1), readInstant(rs, 2), readInstant(rs, 3));
				}
			}
		} catch (SQLException e) {
			if (isPermissionError(e)) {
				throw missingPrivilegeException(e);
			}
			throw e;
		}
		return new IntervalBounds(null, null, null);
	}

	/**
	 * Aggregates runtime statistics in SQL Server per {@code (query_hash,
	 * object_id, query_text_id)} and joins {@code sys.query_store_query_text} only
	 * once for the highest-cost text of each {@code (query_hash, object_id)} so
	 * large Query Stores do not transfer or buffer duplicate SQL texts per interval
	 * and plan.
	 */
	private List<AggregatedTextRow> readAggregatedRows(Connection connection, Instant windowStart, Instant windowEnd,
			StatementTextMode textMode, int timeoutSeconds) throws SQLException {
		boolean fetchText = textMode != StatementTextMode.NONE;
		String sql = "WITH per_text AS ("
				+ "  SELECT q.query_hash, q.object_id, q.query_text_id, "
				+ "    COUNT(DISTINCT p.plan_id) AS plan_count, "
				+ "    SUM(CAST(rs.count_executions AS bigint)) AS executions, "
				+ "    SUM(CAST(rs.avg_duration AS float) * rs.count_executions) AS total_duration_us, "
				+ "    MAX(CAST(rs.max_duration AS float)) AS max_duration_us, "
				+ "    SUM(CAST(rs.avg_cpu_time AS float) * rs.count_executions) AS total_cpu_us, "
				+ "    SUM(CAST(rs.avg_logical_io_reads AS float) * rs.count_executions) AS total_logical_reads, "
				+ "    SUM(CASE WHEN rs.execution_type = " + EXECUTION_TYPE_ABORTED
				+ "      THEN CAST(rs.count_executions AS bigint) ELSE 0 END) AS aborted_executions, "
				+ "    SUM(CASE WHEN rs.execution_type = " + EXECUTION_TYPE_EXCEPTION
				+ "      THEN CAST(rs.count_executions AS bigint) ELSE 0 END) AS failed_executions, "
				+ "    MIN(CASE WHEN cs.set_options IS NOT NULL AND (CAST(cs.set_options AS int) & "
				+ SET_OPTION_QUOTED_IDENTIFIER + ") <> 0 THEN 1 ELSE 0 END) AS quoted_identifier_on "
				+ "  FROM sys.query_store_runtime_stats rs "
				+ "  JOIN sys.query_store_runtime_stats_interval rsi "
				+ "    ON rsi.runtime_stats_interval_id = rs.runtime_stats_interval_id "
				+ "  JOIN sys.query_store_plan p ON p.plan_id = rs.plan_id "
				+ "  JOIN sys.query_store_query q ON q.query_id = p.query_id "
				+ "  LEFT JOIN sys.query_context_settings cs ON cs.context_settings_id = q.context_settings_id "
				+ "  WHERE q.is_internal_query = 0 AND rsi.start_time >= ? AND rsi.start_time < ? "
				+ "  GROUP BY q.query_hash, q.object_id, q.query_text_id"
				+ "), ranked AS ("
				+ "  SELECT pt.*, ROW_NUMBER() OVER ("
				+ "    PARTITION BY pt.query_hash, pt.object_id "
				+ "    ORDER BY pt.total_duration_us DESC, pt.query_text_id ASC"
				+ "  ) AS rn FROM per_text pt"
				+ ") "
				+ "SELECT r.query_hash, r.object_id, s.name AS schema_name, o.name AS object_name, "
				+ "  r.query_text_id, "
				+ (fetchText ? "CASE WHEN r.rn = 1 THEN qt.query_sql_text ELSE NULL END" : "CAST(NULL AS nvarchar(max))")
				+ " AS query_sql_text, "
				+ "  CASE WHEN r.rn = 1 THEN qt.has_restricted_text ELSE CAST(0 AS bit) END AS has_restricted_text, "
				+ "  CASE WHEN r.rn = 1 THEN qt.is_part_of_encrypted_module ELSE CAST(0 AS bit) END AS is_part_of_encrypted_module, "
				+ "  r.quoted_identifier_on, r.plan_count, r.executions, r.total_duration_us, "
				+ "  r.max_duration_us, r.total_cpu_us, r.total_logical_reads, "
				+ "  r.aborted_executions, r.failed_executions "
				+ "FROM ranked r "
				+ "LEFT JOIN sys.query_store_query_text qt ON r.rn = 1 AND qt.query_text_id = r.query_text_id "
				+ "LEFT JOIN sys.objects o ON o.object_id = r.object_id AND r.object_id <> 0 "
				+ "LEFT JOIN sys.schemas s ON s.schema_id = o.schema_id";
		List<AggregatedTextRow> rows = new ArrayList<>();
		try (PreparedStatement ps = connection.prepareStatement(sql)) {
			ps.setQueryTimeout(timeoutSeconds);
			ps.setObject(1, windowStart.atOffset(ZoneOffset.UTC));
			ps.setObject(2, windowEnd.atOffset(ZoneOffset.UTC));
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					byte[] hashBytes = rs.getBytes(1);
					String queryHashHex = hashBytes != null ? "0x" + HexFormat.of().formatHex(hashBytes) : "0x";
					long objectId = rs.getLong(2);
					String schemaName = rs.getString(3);
					String objectName = rs.getString(4);
					long queryTextId = rs.getLong(5);
					String sqlText = rs.getString(6);
					boolean restricted = rs.getBoolean(7);
					boolean encrypted = rs.getBoolean(8);
					boolean quotedIdOn = rs.getInt(9) != 0;
					int planCount = rs.getInt(10);
					long executions = rs.getLong(11);
					double totalDurationUs = rs.getDouble(12);
					double maxDurationUs = rs.getDouble(13);
					double totalCpuUs = rs.getDouble(14);
					double totalLogicalReads = rs.getDouble(15);
					long abortedExecutions = rs.getLong(16);
					long failedExecutions = rs.getLong(17);
					rows.add(new AggregatedTextRow(queryHashHex, objectId, schemaName, objectName, queryTextId, sqlText,
							restricted, encrypted, quotedIdOn, planCount, executions, totalDurationUs, maxDurationUs,
							totalCpuUs, totalLogicalReads, abortedExecutions, failedExecutions));
				}
			}
		} catch (SQLException e) {
			if (isPermissionError(e)) {
				throw missingPrivilegeException(e);
			}
			throw e;
		}
		return rows;
	}

	private DatabaseIdentity identify(Connection connection) {
		MaintenanceSessionSupport session = dialect.createMaintenanceSessionSupport();
		return session != null ? session.identify(connection) : DatabaseIdentity.UNKNOWN;
	}

	private static SlowQueryModule toModule(long objectId, String schemaName, String objectName) {
		if (objectId == 0) {
			return null;
		}
		if (objectName != null) {
			return new SlowQueryModule(schemaName, objectName, null);
		}
		return new SlowQueryModule(null, null, Long.toString(objectId));
	}

	private static boolean isPermissionError(SQLException e) {
		int code = e.getErrorCode();
		return code == 297 || code == 300 || code == 229;
	}

	private static SlowQueryException missingPrivilegeException(SQLException cause) {
		return new SlowQueryException(
				"Missing privilege to read Query Store views. Grant VIEW DATABASE STATE "
						+ "(or VIEW DATABASE PERFORMANCE STATE on SQL Server 2022 and later) and VIEW DEFINITION "
						+ "in the target database.",
				cause);
	}

	private static Instant readInstant(ResultSet rs, int index) throws SQLException {
		try {
			OffsetDateTime odt = rs.getObject(index, OffsetDateTime.class);
			if (odt != null) {
				return odt.toInstant();
			}
		} catch (SQLException | AbstractMethodError ignored) {
		}
		Timestamp ts = rs.getTimestamp(index);
		return ts != null ? ts.toInstant() : null;
	}

	record QueryStoreOptions(String actualState, int readonlyReason, String queryCaptureMode,
			Integer intervalLengthMinutes, String productVersion, Instant reportedAt) {
	}

	record IntervalBounds(Instant oldestIntervalStart, Instant selectedStart, Instant selectedEnd) {
		boolean hasSelectedIntervals() {
			return selectedStart != null;
		}
	}

	record AggregatedTextRow(String queryHashHex, long objectId, String schemaName, String objectName, long queryTextId,
			String sqlText, boolean restricted, boolean encrypted, boolean quotedIdentifierOn, int planCount,
			long executions, double totalDurationUs, double maxDurationUs, double totalCpuUs, double totalLogicalReads,
			long abortedExecutions, long failedExecutions) {
	}

	private record GroupKey(String queryHashHex, SlowQueryModule module) {
	}

	private static final class GroupAccumulator {
		final String queryHashHex;
		final SlowQueryModule module;
		long executions;
		double totalDurationMs;
		double maxDurationMs;
		double totalCpuMs;
		double totalLogicalReads;
		long abortedExecutions;
		long failedExecutions;
		int planCount;
		final Set<Long> textIds = new HashSet<>();

		long bestTextId = Long.MAX_VALUE;
		double bestTextDurationMs = -1.0;
		String bestSqlText;
		boolean bestRestricted;
		boolean bestEncrypted;
		boolean bestQuotedIdentifierOn;

		GroupAccumulator(String queryHashHex, SlowQueryModule module) {
			this.queryHashHex = queryHashHex;
			this.module = module;
		}

		void add(AggregatedTextRow row) {
			double rowTotalDurationMs = row.totalDurationUs() / 1000.0;
			double rowMaxDurationMs = row.maxDurationUs() / 1000.0;
			double rowTotalCpuMs = row.totalCpuUs() / 1000.0;

			this.executions += row.executions();
			this.totalDurationMs += rowTotalDurationMs;
			if (rowMaxDurationMs > this.maxDurationMs) {
				this.maxDurationMs = rowMaxDurationMs;
			}
			this.totalCpuMs += rowTotalCpuMs;
			this.totalLogicalReads += row.totalLogicalReads();
			this.abortedExecutions += row.abortedExecutions();
			this.failedExecutions += row.failedExecutions();
			this.planCount += row.planCount();
			this.textIds.add(row.queryTextId());

			boolean better = rowTotalDurationMs > this.bestTextDurationMs
					|| (rowTotalDurationMs == this.bestTextDurationMs && row.queryTextId() < this.bestTextId);
			if (better) {
				this.bestTextDurationMs = rowTotalDurationMs;
				this.bestTextId = row.queryTextId();
				this.bestSqlText = row.sqlText();
				this.bestRestricted = row.restricted();
				this.bestEncrypted = row.encrypted();
				this.bestQuotedIdentifierOn = row.quotedIdentifierOn();
			}
		}
	}
}
