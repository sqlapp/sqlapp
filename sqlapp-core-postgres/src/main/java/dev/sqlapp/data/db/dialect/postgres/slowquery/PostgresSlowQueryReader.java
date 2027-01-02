/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.slowquery;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport;
import dev.sqlapp.data.db.slowquery.HiddenStatementsSummary;
import dev.sqlapp.data.db.slowquery.SlowQueryAggregation;
import dev.sqlapp.data.db.slowquery.SlowQueryException;
import dev.sqlapp.data.db.slowquery.SlowQueryReadOptions;
import dev.sqlapp.data.db.slowquery.SlowQueryReader;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQuerySource;
import dev.sqlapp.data.db.slowquery.SlowQueryStatement;
import dev.sqlapp.data.db.slowquery.SqlLiteralMasker;
import dev.sqlapp.data.db.slowquery.StatementTextMode;
import dev.sqlapp.data.db.slowquery.StatementTextStatus;

/**
 * Reads slow query statistics from PostgreSQL {@code pg_stat_statements}.
 * Columns are chosen by the installed extension version, not the server
 * version, because {@code ALTER EXTENSION pg_stat_statements UPDATE} may lag
 * behind server upgrades.
 */
public class PostgresSlowQueryReader implements SlowQueryReader {

	private static final String INSUFFICIENT_PRIVILEGE_TEXT = "<insufficient privilege>";

	private final Dialect dialect;

	public PostgresSlowQueryReader(Dialect dialect) {
		this.dialect = Objects.requireNonNull(dialect, "dialect");
	}

	@Override
	public SlowQueryReport read(Connection connection, SlowQueryReadOptions options) throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(options, "options");
		if (options.window() != null) {
			throw new SlowQueryException(
					"The window option is only supported for interval sources (such as SQL Server Query Store), "
							+ "not PostgreSQL pg_stat_statements which reports cumulative statistics.");
		}

		ExtensionMetadata meta = readExtensionMetadata(connection, options.statementTimeoutSeconds());
		ExtensionCapabilities caps = ExtensionCapabilities.fromVersion(meta.extensionVersion());
		StatsInfo statsInfo = caps.hasInfoView()
				? readStatsInfo(connection, meta.extensionSchema(), options.statementTimeoutSeconds())
				: new StatsInfo(null, null, false);

		List<RawRow> rows = readStatementRows(connection, meta.extensionSchema(), caps,
				options.statementTimeoutSeconds());

		DatabaseIdentity identity = identify(connection);
		return buildReport(dialect.getProductName(), meta, caps, statsInfo, identity, rows, options);
	}

	/**
	 * Aggregates already-read PostgreSQL rows into a {@link SlowQueryReport}.
	 * Package-private for unit testing without a database.
	 */
	static SlowQueryReport buildReport(String product, ExtensionMetadata meta, ExtensionCapabilities caps,
			StatsInfo statsInfo, DatabaseIdentity identity, List<RawRow> rows, SlowQueryReadOptions options) {
		Map<StatementKey, StatementAccumulator> grouped = new LinkedHashMap<>();
		long hiddenCount = 0;
		double hiddenTotalTimeMs = 0.0;
		double hiddenTopLevelTimeMs = 0.0;

		for (RawRow row : rows) {
			if (row.queryId() == null) {
				// Hidden row from another user when login lacks pg_read_all_stats.
				// Never group into a normal statement.
				hiddenCount++;
				hiddenTotalTimeMs += row.totalTimeMs();
				if (row.topLevel() == null || Boolean.TRUE.equals(row.topLevel())) {
					hiddenTopLevelTimeMs += row.totalTimeMs();
				}
				continue;
			}
			StatementKey key = new StatementKey(row.queryId(), caps.hasTopLevel() ? row.topLevel() : null);
			grouped.computeIfAbsent(key, k -> new StatementAccumulator(row.queryId(), k.topLevel())).add(row);
		}

		List<String> incompleteReasons = new ArrayList<>();
		if (hiddenCount > 0) {
			incompleteReasons.add("Login lacks pg_read_all_stats; " + hiddenCount
					+ " statement(s) belonging to other users have hidden identifiers and text.");
		}
		if (statsInfo.unavailable()) {
			incompleteReasons.add(
					"Could not read pg_stat_statements_info; entry evictions (dealloc) and stats_reset could not be verified.");
		} else if (statsInfo.dealloc() != null && statsInfo.dealloc() > 0) {
			incompleteReasons.add(
					"pg_stat_statements evicted entries (dealloc=" + statsInfo.dealloc() + ").");
		}

		int discardedCount = 0;
		int notMaskableCount = 0;
		int noPrivilegeTextCount = 0;

		List<SlowQueryStatement> allStatements = new ArrayList<>(grouped.size());
		double visibleTotalTimeMs = 0.0;
		double visibleTopLevelTimeMs = 0.0;

		for (StatementAccumulator acc : grouped.values()) {
			visibleTotalTimeMs += acc.totalTimeMs;
			if (acc.topLevel == null || Boolean.TRUE.equals(acc.topLevel)) {
				visibleTopLevelTimeMs += acc.totalTimeMs;
			}

			StatementTextStatus textStatus;
			String maskedText = null;
			String fingerprint = null;
			if (options.statementText() == StatementTextMode.NONE) {
				textStatus = StatementTextStatus.NOT_REQUESTED;
			} else if (acc.bestQueryText == null) {
				textStatus = StatementTextStatus.DISCARDED;
				discardedCount++;
			} else if (INSUFFICIENT_PRIVILEGE_TEXT.equals(acc.bestQueryText)) {
				textStatus = StatementTextStatus.NO_PRIVILEGE;
				noPrivilegeTextCount++;
			} else {
				SqlLiteralMasker.Result masked = SqlLiteralMasker.mask(acc.bestQueryText,
						SqlLiteralMasker.Options.POSTGRES);
				if (masked.maskable()) {
					textStatus = StatementTextStatus.SHOWN;
					maskedText = masked.maskedText();
					fingerprint = masked.fingerprint();
				} else {
					textStatus = StatementTextStatus.NOT_MASKABLE;
					notMaskableCount++;
				}
			}

			double meanTimeMs = acc.executions > 0 ? acc.totalTimeMs / acc.executions : 0.0;
			double meanLogicalReads = acc.executions > 0 ? (double) acc.totalLogicalReads / acc.executions : 0.0;
			allStatements.add(new SlowQueryStatement(Long.toString(acc.queryId), null, acc.topLevel, acc.executions,
					acc.totalTimeMs, meanTimeMs, acc.maxTimeMs, null, null, acc.totalLogicalReads, meanLogicalReads,
					null, null, null, null, acc.statsSince, textStatus, maskedText, fingerprint));
		}

		if (discardedCount > 0) {
			incompleteReasons.add(discardedCount + " statement(s) had SQL text discarded by the server.");
		}
		if (noPrivilegeTextCount > 0) {
			incompleteReasons.add(noPrivilegeTextCount + " statement(s) had SQL text withheld due to privileges.");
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

		// Before PostgreSQL 14 (extension < 1.9), nested and top-level statements
		// cannot be separated when pg_stat_statements.track = 'all'.
		Double totalMeasuredTimeMs;
		if (caps.hasTopLevel()) {
			totalMeasuredTimeMs = visibleTopLevelTimeMs + hiddenTopLevelTimeMs;
		} else if ("all".equalsIgnoreCase(meta.trackSetting())) {
			totalMeasuredTimeMs = null;
		} else {
			totalMeasuredTimeMs = visibleTotalTimeMs + hiddenTotalTimeMs;
		}

		HiddenStatementsSummary hiddenSummary = null;
		if (hiddenCount > 0) {
			Double share = null;
			if (totalMeasuredTimeMs != null && totalMeasuredTimeMs > 0.0) {
				double numerator = caps.hasTopLevel() ? hiddenTopLevelTimeMs : hiddenTotalTimeMs;
				share = numerator / totalMeasuredTimeMs;
			}
			hiddenSummary = new HiddenStatementsSummary(hiddenCount, hiddenTotalTimeMs, share);
		}

		Map<String, Object> sourceDetails = new LinkedHashMap<>();
		sourceDetails.put("extensionVersion", meta.extensionVersion());
		sourceDetails.put("extensionSchema", meta.extensionSchema());
		if (meta.trackSetting() != null) {
			sourceDetails.put("track", meta.trackSetting());
		}
		if (statsInfo.dealloc() != null) {
			sourceDetails.put("dealloc", statsInfo.dealloc());
		}

		boolean complete = incompleteReasons.isEmpty();
		return new SlowQueryReport(SlowQueryReport.FORMAT_VERSION, product, meta.serverVersion(),
				identity != null ? identity : DatabaseIdentity.UNKNOWN, meta.reportedAt(),
				SlowQuerySource.PG_STAT_STATEMENTS, sourceDetails, SlowQueryAggregation.CUMULATIVE,
				statsInfo.statsReset(), meta.reportedAt(), meta.blockSizeBytes(), complete, incompleteReasons,
				truncated, totalStatementCount, totalMeasuredTimeMs, hiddenSummary, kept);
	}

	private ExtensionMetadata readExtensionMetadata(Connection connection, int timeoutSeconds) throws SQLException {
		String sql = "SELECT e.extversion, n.nspname, current_setting('pg_stat_statements.track', true), "
				+ "current_setting('block_size', true), current_setting('server_version', true), now() "
				+ "FROM pg_catalog.pg_extension e "
				+ "JOIN pg_catalog.pg_namespace n ON n.oid = e.extnamespace "
				+ "WHERE e.extname = 'pg_stat_statements'";
		try (PreparedStatement ps = connection.prepareStatement(sql)) {
			ps.setQueryTimeout(timeoutSeconds);
			try (ResultSet rs = ps.executeQuery()) {
				if (!rs.next()) {
					throw new SlowQueryException(
							"Extension pg_stat_statements is not installed in the current database. "
									+ "Add 'pg_stat_statements' to shared_preload_libraries, restart PostgreSQL, "
									+ "and run: CREATE EXTENSION pg_stat_statements;");
				}
				String extVersion = rs.getString(1);
				String extSchema = rs.getString(2);
				String track = rs.getString(3);
				Integer blockSize = parsePositiveInt(rs.getString(4));
				String serverVersion = rs.getString(5);
				Instant reportedAt = readInstant(rs, 6);
				if (reportedAt == null) {
					reportedAt = Instant.now();
				}
				return new ExtensionMetadata(extVersion, extSchema, track, blockSize, serverVersion, reportedAt);
			}
		}
	}

	private StatsInfo readStatsInfo(Connection connection, String extensionSchema, int timeoutSeconds) {
		String sql = "SELECT dealloc, stats_reset FROM " + dialect.quote(extensionSchema) + ".pg_stat_statements_info";
		try (Statement st = connection.createStatement()) {
			st.setQueryTimeout(timeoutSeconds);
			try (ResultSet rs = st.executeQuery(sql)) {
				if (rs.next()) {
					long deallocVal = rs.getLong(1);
					Long dealloc = rs.wasNull() ? null : deallocVal;
					Instant reset = readInstant(rs, 2);
					return new StatsInfo(dealloc, reset, false);
				}
			}
		} catch (SQLException e) {
			if (isNotPreloaded(e)) {
				throw notPreloadedException(e);
			}
			return new StatsInfo(null, null, true);
		}
		return new StatsInfo(null, null, true);
	}

	private List<RawRow> readStatementRows(Connection connection, String extensionSchema, ExtensionCapabilities caps,
			int timeoutSeconds) throws SQLException {
		String sql = buildStatementsQuery(extensionSchema, caps);
		List<RawRow> rows = new ArrayList<>();
		try (Statement st = connection.createStatement()) {
			st.setQueryTimeout(timeoutSeconds);
			try (ResultSet rs = st.executeQuery(sql)) {
				while (rs.next()) {
					long qidVal = rs.getLong(1);
					Long queryId = rs.wasNull() ? null : qidVal;
					String query = rs.getString(2);
					long calls = rs.getLong(3);
					double totalTimeMs = rs.getDouble(4);
					double maxTimeMs = rs.getDouble(5);
					long logicalReads = rs.getLong(6);
					int col = 7;
					Boolean topLevel = null;
					if (caps.hasTopLevel()) {
						boolean tl = rs.getBoolean(col++);
						topLevel = rs.wasNull() ? null : tl;
					}
					Instant statsSince = null;
					if (caps.hasStatsSince()) {
						statsSince = readInstant(rs, col);
					}
					rows.add(new RawRow(queryId, query, calls, totalTimeMs, maxTimeMs, logicalReads, topLevel,
							statsSince));
				}
			}
		} catch (SQLException e) {
			if (isNotPreloaded(e)) {
				throw notPreloadedException(e);
			}
			if ("42501".equals(e.getSQLState())) {
				throw new SlowQueryException(
						"Missing privilege to read pg_stat_statements. Grant SELECT on pg_stat_statements "
								+ "and membership in pg_read_all_stats to the reporting role.",
						e);
			}
			throw e;
		}
		return rows;
	}

	String buildStatementsQuery(String extensionSchema, ExtensionCapabilities caps) {
		StringBuilder sb = new StringBuilder();
		sb.append("SELECT s.queryid, s.query, s.calls, ");
		if (caps.hasExecTimeColumns()) {
			sb.append("s.total_exec_time, s.max_exec_time, ");
		} else {
			sb.append("s.total_time, s.max_time, ");
		}
		sb.append("(s.shared_blks_hit + s.shared_blks_read) AS logical_reads");
		if (caps.hasTopLevel()) {
			sb.append(", s.toplevel");
		}
		if (caps.hasStatsSince()) {
			sb.append(", s.stats_since");
		}
		sb.append(" FROM ").append(dialect.quote(extensionSchema)).append(".pg_stat_statements s ")
				.append("WHERE s.dbid = (SELECT oid FROM pg_catalog.pg_database WHERE datname = current_database())");
		return sb.toString();
	}

	private DatabaseIdentity identify(Connection connection) {
		MaintenanceSessionSupport session = dialect.createMaintenanceSessionSupport();
		return session != null ? session.identify(connection) : DatabaseIdentity.UNKNOWN;
	}

	private static boolean isNotPreloaded(SQLException e) {
		String state = e.getSQLState();
		String msg = e.getMessage();
		return "55000".equals(state) && msg != null && msg.contains("shared_preload_libraries");
	}

	private static SlowQueryException notPreloadedException(SQLException cause) {
		return new SlowQueryException(
				"pg_stat_statements is installed but not loaded via shared_preload_libraries. "
						+ "Add 'pg_stat_statements' to shared_preload_libraries in postgresql.conf and restart PostgreSQL.",
				cause);
	}

	private static Integer parsePositiveInt(String s) {
		if (s == null || s.isBlank()) {
			return null;
		}
		try {
			int value = Integer.parseInt(s.trim());
			return value > 0 ? value : null;
		} catch (NumberFormatException e) {
			return null;
		}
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

	record ExtensionMetadata(String extensionVersion, String extensionSchema, String trackSetting,
			Integer blockSizeBytes, String serverVersion, Instant reportedAt) {
	}

	record StatsInfo(Long dealloc, Instant statsReset, boolean unavailable) {
		StatsInfo(Long dealloc, Instant statsReset) {
			this(dealloc, statsReset, false);
		}
	}

	record ExtensionCapabilities(boolean hasExecTimeColumns, boolean hasTopLevel, boolean hasInfoView,
			boolean hasStatsSince) {
		static ExtensionCapabilities fromVersion(String extVersion) {
			int major = 0;
			int minor = 0;
			if (extVersion != null) {
				String[] parts = extVersion.trim().split("\\.");
				if (parts.length >= 1) {
					major = parseLeadingInt(parts[0]);
				}
				if (parts.length >= 2) {
					minor = parseLeadingInt(parts[1]);
				}
			}
			boolean execTime = major > 1 || (major == 1 && minor >= 8);
			boolean topLevel = major > 1 || (major == 1 && minor >= 9);
			boolean infoView = topLevel;
			boolean statsSince = major > 1 || (major == 1 && minor >= 11);
			return new ExtensionCapabilities(execTime, topLevel, infoView, statsSince);
		}

		private static int parseLeadingInt(String s) {
			int end = 0;
			while (end < s.length() && Character.isDigit(s.charAt(end))) {
				end++;
			}
			return end == 0 ? 0 : Integer.parseInt(s.substring(0, end));
		}
	}

	record RawRow(Long queryId, String query, long calls, double totalTimeMs, double maxTimeMs, long logicalReads,
			Boolean topLevel, Instant statsSince) {
	}

	private record StatementKey(long queryId, Boolean topLevel) {
	}

	private static final class StatementAccumulator {
		final long queryId;
		final Boolean topLevel;
		long executions;
		double totalTimeMs;
		double maxTimeMs;
		long totalLogicalReads;
		Instant statsSince;
		String bestQueryText;
		double bestQueryTextTimeMs = -1.0;

		StatementAccumulator(long queryId, Boolean topLevel) {
			this.queryId = queryId;
			this.topLevel = topLevel;
		}

		void add(RawRow row) {
			this.executions += row.calls();
			this.totalTimeMs += row.totalTimeMs();
			if (row.maxTimeMs() > this.maxTimeMs) {
				this.maxTimeMs = row.maxTimeMs();
			}
			this.totalLogicalReads += row.logicalReads();
			if (row.statsSince() != null && (this.statsSince == null || row.statsSince().isBefore(this.statsSince))) {
				this.statsSince = row.statsSince();
			}
			if (row.query() != null && !INSUFFICIENT_PRIVILEGE_TEXT.equals(row.query())) {
				if (this.bestQueryText == null || INSUFFICIENT_PRIVILEGE_TEXT.equals(this.bestQueryText)
						|| row.totalTimeMs() > this.bestQueryTextTimeMs) {
					this.bestQueryText = row.query();
					this.bestQueryTextTimeMs = row.totalTimeMs();
				}
			} else if (this.bestQueryText == null && INSUFFICIENT_PRIVILEGE_TEXT.equals(row.query())) {
				this.bestQueryText = row.query();
			}
		}
	}
}
