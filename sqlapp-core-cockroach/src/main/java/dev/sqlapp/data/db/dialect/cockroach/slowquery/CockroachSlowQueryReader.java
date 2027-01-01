/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.slowquery;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import dev.sqlapp.data.db.dialect.cockroach.CockroachDB;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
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
 * Reads statement execution statistics for CockroachDB 24.3 and later from
 * {@code crdb_internal.statement_statistics} for the current database.
 * <p>
 * CockroachDB aggregates statistics into time buckets ({@code aggregated_ts}
 * with {@code aggregation_interval}) and masks literals in
 * {@code metadata->>'query'}. Never reads sample plans or resets statistics.
 */
public final class CockroachSlowQueryReader implements SlowQueryReader {

	private final CockroachDB dialect;

	public CockroachSlowQueryReader(final CockroachDB dialect) {
		this.dialect = Objects.requireNonNull(dialect, "dialect");
	}

	@Override
	public SlowQueryReport read(final Connection connection, final SlowQueryReadOptions options) throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(options, "options");
		final Instant now;
		final String database;
		final String version;
		try (var statement = connection.createStatement()) {
			statement.setQueryTimeout(options.statementTimeoutSeconds());
			try (var rows = statement
					.executeQuery("SELECT clock_timestamp(), current_database(), version()")) {
				if (!rows.next()) {
					throw new SlowQueryException("CockroachDB session metadata is unavailable.");
				}
				now = toInstant(rows.getObject(1));
				database = rows.getString(2);
				version = extractVersion(rows.getString(3));
			}
		} catch (SQLException e) {
			throw unavailable();
		}
		if (database == null || database.isBlank()) {
			throw new SlowQueryException("Select a CockroachDB database before reading slow query statistics.");
		}
		final DatabaseIdentity identity = dialect.createMaintenanceSessionSupport().identify(connection);
		Instant from = now.minus(options.effectiveWindow());
		if (identity.isSameAs(options.baselineIdentity()) && options.minIntervalStart() != null
				&& options.minIntervalStart().isAfter(from)) {
			from = options.minIntervalStart();
		}
		if (from.isAfter(now)) {
			throw new SlowQueryException("CockroachDB baseline interval starts after the database clock.");
		}
		final boolean withText = options.statementText() == StatementTextMode.MASKED;
		final String sql = "WITH buckets AS ("
				+ "SELECT encode(fingerprint_id, 'hex') AS identifier, "
				+ "aggregated_ts, "
				+ "aggregated_ts + aggregation_interval AS bucket_end, "
				+ (withText ? "metadata->>'query'" : "CAST(NULL AS TEXT)") + " AS query_text, "
				+ "COALESCE((statistics->'statistics'->>'cnt')::bigint, 0) AS executions, "
				+ "COALESCE((statistics->'statistics'->>'cnt')::double precision, 0.0) "
				+ "* COALESCE((statistics->'statistics'->'svcLat'->>'mean')::double precision, 0.0) * 1000.0 AS total_ms, "
				+ "COALESCE((statistics->'statistics'->'latencyInfo'->>'max')::double precision, 0.0) * 1000.0 AS max_ms, "
				+ "COALESCE((statistics->'execution_statistics'->>'cnt')::double precision, 0.0) "
				+ "* COALESCE((statistics->'execution_statistics'->'cpuSQLNanos'->>'mean')::double precision, 0.0) / 1000000.0 AS cpu_ms, "
				+ "COALESCE((statistics->'statistics'->>'failureCount')::bigint, 0) AS failed_executions "
				+ "FROM crdb_internal.statement_statistics "
				+ "WHERE metadata->>'db' = ? AND fingerprint_id IS NOT NULL "
				+ "AND aggregated_ts + aggregation_interval >= ? AND aggregated_ts <= ?"
				+ "), grouped AS ("
				+ "SELECT identifier, "
				+ "SUM(executions)::bigint AS executions, "
				+ "SUM(total_ms) AS total_ms, "
				+ "MAX(max_ms) AS max_ms, "
				+ "SUM(cpu_ms) AS cpu_ms, "
				+ "SUM(failed_executions)::bigint AS failed_executions, "
				+ "MIN(aggregated_ts) AS first_ts, "
				+ "MAX(bucket_end) AS last_ts, "
				+ "MAX(query_text) AS query_text "
				+ "FROM buckets GROUP BY identifier HAVING SUM(executions) > 0"
				+ ") "
				+ "SELECT identifier, executions, total_ms, max_ms, cpu_ms, failed_executions, first_ts, "
				+ "MIN(first_ts) OVER() AS period_start, "
				+ "MAX(last_ts) OVER() AS period_end, "
				+ "query_text, "
				+ "COUNT(*) OVER() AS statement_count, "
				+ "SUM(total_ms) OVER() AS measured_ms "
				+ "FROM grouped ORDER BY total_ms DESC, identifier LIMIT ?";

		final List<SlowQueryStatement> statements = new ArrayList<>();
		int totalCount = 0;
		double measured = 0.0;
		Instant periodStart = null;
		Instant periodEnd = null;
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			statement.setQueryTimeout(options.statementTimeoutSeconds());
			statement.setString(1, database);
			statement.setTimestamp(2, Timestamp.from(from));
			statement.setTimestamp(3, Timestamp.from(now));
			statement.setInt(4, options.maxStatements());
			try (ResultSet rows = statement.executeQuery()) {
				while (rows.next()) {
					final long executions = rows.getLong("executions");
					final double totalMs = rows.getDouble("total_ms");
					final double meanMs = executions == 0 ? 0.0 : totalMs / executions;
					final double maxMs = rows.getDouble("max_ms");
					final double cpuMs = rows.getDouble("cpu_ms");
					final double meanCpuMs = executions == 0 ? 0.0 : cpuMs / executions;
					final long failed = rows.getLong("failed_executions");
					final Instant firstTs = toInstant(rows.getObject("first_ts"));
					periodStart = toInstant(rows.getObject("period_start"));
					periodEnd = toInstant(rows.getObject("period_end"));
					final SqlLiteralMasker.Result masked = withText
							? SqlLiteralMasker.mask(rows.getString("query_text"), SqlLiteralMasker.Options.POSTGRES)
							: SqlLiteralMasker.Result.notMaskable();
					final StatementTextStatus status = !withText ? StatementTextStatus.NOT_REQUESTED
							: masked.maskable() ? StatementTextStatus.SHOWN : StatementTextStatus.NOT_MASKABLE;
					statements.add(new SlowQueryStatement(rows.getString("identifier"), null, null, executions, totalMs,
							meanMs, maxMs, cpuMs, meanCpuMs, null, null, null, failed, null, null, firstTs, status,
							masked.maskedText(), masked.fingerprint()));
					totalCount = rows.getInt("statement_count");
					measured = rows.getDouble("measured_ms");
				}
			}
		} catch (SQLException e) {
			throw unavailable();
		}
		if (statements.isEmpty()) {
			throw new SlowQueryException("No CockroachDB statement statistics are retained in this window for database "
					+ database + ". Run statements or request a longer window; missing statistics are not treated as zero.");
		}
		return new SlowQueryReport(SlowQueryReport.FORMAT_VERSION, "CockroachDB", version, identity, now,
				SlowQuerySource.CRDB_STATEMENT_STATISTICS,
				Map.of("scope", "cluster", "database", database, "view", "crdb_internal.statement_statistics"),
				SlowQueryAggregation.INTERVAL, periodStart, periodEnd != null ? periodEnd : now, null, false,
				List.of("CockroachDB crdb_internal.statement_statistics retains recent aggregation buckets and may evict or omit statements."),
				totalCount > statements.size(), totalCount, measured, null, statements);
	}

	static String extractVersion(final String banner) {
		if (banner == null || banner.isBlank()) {
			return "unknown";
		}
		final int v = banner.indexOf(" v");
		if (v >= 0) {
			final int end = banner.indexOf(' ', v + 2);
			return end > v + 2 ? banner.substring(v + 2, end) : banner.substring(v + 2);
		}
		return banner.trim();
	}

	private static SlowQueryException unavailable() {
		return new SlowQueryException("Cannot read CockroachDB crdb_internal.statement_statistics. "
				+ "Check server availability and VIEWACTIVITY/admin privileges.");
	}

	private static Instant toInstant(final Object value) {
		if (value == null) {
			return null;
		}
		if (value instanceof OffsetDateTime odt) {
			return odt.toInstant();
		}
		if (value instanceof Timestamp ts) {
			return ts.toInstant();
		}
		if (value instanceof Instant i) {
			return i;
		}
		return Instant.parse(value.toString());
	}
}
