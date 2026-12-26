/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.slowquery;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import dev.sqlapp.data.db.dialect.tidb.TiDb75;
import dev.sqlapp.data.db.slowquery.*;

/**
 * Cluster-wide statement-summary history for the current database, using only
 * completed buckets wholly inside the requested window. Never reads sample SQL,
 * enables collection, changes session settings or resets statistics.
 */
public final class TiDbSlowQueryReader implements SlowQueryReader {
	private final TiDb75 dialect;

	public TiDbSlowQueryReader(TiDb75 dialect) {
		this.dialect = Objects.requireNonNull(dialect, "dialect");
	}

	@Override
	public SlowQueryReport read(Connection connection, SlowQueryReadOptions options) throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(options, "options");
		Instant now;
		String database;
		String version;
		try (var statement = connection.createStatement()) {
			statement.setQueryTimeout(options.statementTimeoutSeconds());
			try (var rows = statement.executeQuery("SELECT @@tidb_enable_stmt_summary, "
					+ "UNIX_TIMESTAMP(CURRENT_TIMESTAMP(6)), DATABASE(), VERSION()")) {
				if (!rows.next()) throw new SlowQueryException("TiDB statement-summary settings are unavailable");
				if (!rows.getBoolean(1)) throw new SlowQueryException("TiDB statement summary is disabled. "
						+ "Enable tidb_enable_stmt_summary explicitly before collecting statistics.");
				now = instant(rows.getBigDecimal(2));
				database = rows.getString(3);
				version = rows.getString(4);
			}
		} catch (SQLException e) { throw unavailable(); }
		if (database == null || database.isBlank()) throw new SlowQueryException("Select a TiDB database before reading slow query statistics");
		int marker = version.indexOf("-TiDB-v");
		if (marker >= 0) version = version.substring(marker + 7);
		var identity = dialect.createMaintenanceSessionSupport().identify(connection);
		Instant from = now.minus(options.effectiveWindow());
		if (identity.isSameAs(options.baselineIdentity()) && options.minIntervalStart() != null
				&& options.minIntervalStart().isAfter(from)) from = options.minIntervalStart();
		if (from.isAfter(now)) throw new SlowQueryException("TiDB baseline interval starts after the database clock");
		boolean withText = options.statementText() == StatementTextMode.MASKED;
		// DIGEST_TEXT is normalized SQL. Never select QUERY_SAMPLE_TEXT or PLAN.
		String sql = "SELECT DIGEST, SUM(EXEC_COUNT) executions, SUM(SUM_LATENCY)/1000000.0 total_ms, "
				+ "MAX(MAX_LATENCY)/1000000.0 max_ms, MIN(UNIX_TIMESTAMP(SUMMARY_BEGIN_TIME)) begin_epoch, "
				+ "MIN(MIN(UNIX_TIMESTAMP(SUMMARY_BEGIN_TIME))) OVER() period_begin, "
				+ "MAX(MAX(UNIX_TIMESTAMP(SUMMARY_END_TIME))) OVER() period_end, "
				+ (withText ? "MAX(DIGEST_TEXT)" : "NULL") + " digest_text, "
				+ "COUNT(*) OVER() statement_count, SUM(SUM(SUM_LATENCY)) OVER()/1000000.0 measured_ms "
				+ "FROM information_schema.CLUSTER_STATEMENTS_SUMMARY_HISTORY "
				+ "WHERE SCHEMA_NAME=? AND DIGEST IS NOT NULL AND UNIX_TIMESTAMP(SUMMARY_BEGIN_TIME)>=? "
				+ "AND UNIX_TIMESTAMP(SUMMARY_END_TIME)<=? GROUP BY DIGEST ORDER BY total_ms DESC, DIGEST LIMIT ?";
		var statements = new ArrayList<SlowQueryStatement>();
		int totalCount = 0;
		double measured = 0;
		Instant periodStart = null;
		Instant periodEnd = null;
		try (var statement = connection.prepareStatement(sql)) {
			statement.setQueryTimeout(options.statementTimeoutSeconds());
			statement.setString(1, database);
			statement.setBigDecimal(2, epoch(from));
			statement.setBigDecimal(3, epoch(now));
			statement.setInt(4, options.maxStatements());
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					long executions = rows.getLong("executions");
					double total = rows.getDouble("total_ms");
					Instant begin = instant(rows.getBigDecimal("begin_epoch"));
					periodStart = instant(rows.getBigDecimal("period_begin"));
					periodEnd = instant(rows.getBigDecimal("period_end"));
					var masked = withText ? TiDbSqlLiteralMasker.mask(rows.getString("digest_text")) : SqlLiteralMasker.Result.notMaskable();
					StatementTextStatus status = !withText ? StatementTextStatus.NOT_REQUESTED
							: masked.maskable() ? StatementTextStatus.SHOWN : StatementTextStatus.NOT_MASKABLE;
					statements.add(new SlowQueryStatement(rows.getString("DIGEST"), null, null, executions,
							total, executions == 0 ? 0 : total / executions, rows.getDouble("max_ms"),
							null, null, null, null, null, null, null, null, begin, status, masked.maskedText(), masked.fingerprint()));
					totalCount = rows.getInt("statement_count");
					measured = rows.getDouble("measured_ms");
				}
			}
		} catch (SQLException e) { throw unavailable(); }
		if (statements.isEmpty()) throw new SlowQueryException("No completed TiDB statement-summary intervals "
				+ "are retained in this window for the current database. Wait for a collection interval to finish "
				+ "or request a longer window; the report will not treat missing statistics as zero.");
		return new SlowQueryReport(SlowQueryReport.FORMAT_VERSION, "TiDB", version, identity, now,
				SlowQuerySource.TIDB_STATEMENTS_SUMMARY,
				Map.of("scope", "cluster", "database", database, "completedIntervalsOnly", true),
				SlowQueryAggregation.INTERVAL, periodStart, periodEnd, null, false,
				List.of("TiDB statement-summary retention and eviction can omit statements; only completed retained intervals are included."),
				totalCount > statements.size(), totalCount, measured, null, statements);
	}

	private static SlowQueryException unavailable() {
		// Driver exceptions can contain server-provided SQL text: do not retain them.
		return new SlowQueryException("Cannot read TiDB cluster statement-summary history. "
				+ "Check availability and SELECT/PROCESS privileges on the connected cluster.");
	}

	private static BigDecimal epoch(Instant instant) {
		return BigDecimal.valueOf(instant.getEpochSecond()).add(BigDecimal.valueOf(instant.getNano(), 9));
	}

	private static Instant instant(BigDecimal epoch) {
		long seconds = epoch.setScale(0, RoundingMode.FLOOR).longValueExact();
		return Instant.ofEpochSecond(seconds, epoch.subtract(BigDecimal.valueOf(seconds)).movePointRight(9).longValueExact());
	}
}
