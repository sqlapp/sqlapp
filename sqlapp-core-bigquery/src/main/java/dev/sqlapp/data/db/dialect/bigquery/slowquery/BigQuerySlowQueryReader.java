/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.slowquery;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
 * Reads completed BigQuery query jobs from
 * {@code INFORMATION_SCHEMA.JOBS_BY_PROJECT} in the connected region with
 * fail-closed GoogleSQL literal masking.
 */
public class BigQuerySlowQueryReader implements SlowQueryReader {

	private static final Pattern LOCATION_MISMATCH = Pattern.compile("was not found in location ([A-Za-z0-9_-]+)",
			Pattern.CASE_INSENSITIVE);

	/**
	 * Fail-closed masking options for GoogleSQL: backticks quote identifiers,
	 * double quotes are string literals, and backslash-escaped strings are
	 * withheld.
	 */
	private static final SqlLiteralMasker.Options GOOGLE_SQL_MASK_OPTIONS = new SqlLiteralMasker.Options(false, false,
			false, true, false, true, false);

	static String jobsQuerySql(final String region, final boolean includeText) {
		final String regionQualifier = "`region-" + region.replace("`", "") + "`";
		return "SELECT "
				+ "COALESCE(query_info.query_hashes.normalized_literals, job_id) AS query_hash, "
				+ "COUNT(1) AS executions, "
				+ "SUM(TIMESTAMP_DIFF(end_time, start_time, MICROSECOND) / 1000.0) AS total_ms, "
				+ "MAX(TIMESTAMP_DIFF(end_time, start_time, MICROSECOND) / 1000.0) AS max_ms, "
				+ "COUNTIF(error_result IS NOT NULL) AS failed_count, "
				+ (includeText ? "ANY_VALUE(query) AS sample_query " : "CAST(NULL AS STRING) AS sample_query ")
				+ "FROM " + regionQualifier + ".INFORMATION_SCHEMA.JOBS_BY_PROJECT "
				+ "WHERE job_type = 'QUERY' AND state = 'DONE' "
				// The time of a script includes the time of its child jobs, which are rows of their own.
				+ "AND statement_type IS DISTINCT FROM 'SCRIPT' "
				+ "AND start_time IS NOT NULL AND end_time IS NOT NULL "
				+ "AND creation_time >= TIMESTAMP_MILLIS(?) "
				+ "AND creation_time < TIMESTAMP_MILLIS(?) "
				+ "GROUP BY query_hash";
	}

	@Override
	public SlowQueryReport read(final Connection connection, final SlowQueryReadOptions options) throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(options, "options");
		try {
			final String project = resolveProject(connection);
			String region = resolveRegion(connection);
			final Instant end;
			try (var st = connection.createStatement()) {
				st.setQueryTimeout(options.statementTimeoutSeconds());
				try (var rs = st.executeQuery("SELECT UNIX_MILLIS(CURRENT_TIMESTAMP())")) {
					if (!rs.next()) {
						throw new SQLException("BigQuery CURRENT_TIMESTAMP() returned no row");
					}
					end = Instant.ofEpochMilli(rs.getLong(1));
				}
			}
			DatabaseIdentity identity = new DatabaseIdentity(project + ":" + region, project, project);
			Instant start = intervalStart(identity, end, options);
			List<JobRow> rows;
			try {
				rows = queryJobs(connection, region, start, end, options);
			} catch (SQLException e) {
				final String discovered = extractLocationFromError(e);
				if (discovered != null && !discovered.equalsIgnoreCase(region)) {
					region = discovered.toLowerCase(Locale.ROOT);
					identity = new DatabaseIdentity(project + ":" + region, project, project);
					start = intervalStart(identity, end, options);
					rows = queryJobs(connection, region, start, end, options);
				} else {
					throw e;
				}
			}
			if (rows.isEmpty()) {
				throw new SlowQueryException(
						"No completed BigQuery query jobs found in INFORMATION_SCHEMA.JOBS_BY_PROJECT for the requested interval. "
								+ "Verify the connected region/location and retention window.");
			}
			return buildReport(identity, start, end, rows, options);
		} catch (SQLException e) {
			final String msg = e.getMessage() == null ? "" : e.getMessage().toLowerCase(Locale.ROOT);
			if (msg.contains("access denied") || msg.contains("permission") || msg.contains("403")
					|| msg.contains("bigquery.jobs.listall")) {
				throw new SlowQueryException(
						"BigQuery slow-query reporting requires SELECT access to INFORMATION_SCHEMA.JOBS_BY_PROJECT "
								+ "(roles/bigquery.resourceViewer or bigquery.jobs.listAll).",
						e);
			}
			throw e;
		}
	}

	private static String resolveProject(final Connection connection) throws SQLException {
		try {
			final String catalog = connection.getCatalog();
			if (catalog != null && !catalog.isBlank()) {
				return catalog;
			}
		} catch (SQLException e) {
			// Fall back to metadata URL parsing.
		}
		final String url = connection.getMetaData().getURL();
		if (url != null) {
			for (String part : url.split(";")) {
				final int eq = part.indexOf('=');
				if (eq > 0 && "ProjectId".equalsIgnoreCase(part.substring(0, eq).trim())) {
					final String value = part.substring(eq + 1).trim();
					if (!value.isEmpty()) {
						return value;
					}
				}
			}
		}
		return "bigquery";
	}

	static String resolveRegion(final Connection connection) throws SQLException {
		final String url = connection.getMetaData().getURL();
		if (url != null) {
			for (String part : url.split(";")) {
				final int eq = part.indexOf('=');
				if (eq > 0 && "Location".equalsIgnoreCase(part.substring(0, eq).trim())) {
					final String value = part.substring(eq + 1).trim();
					if (!value.isEmpty()) {
						return value.toLowerCase(Locale.ROOT);
					}
				}
			}
		}
		return "us";
	}

	private static List<JobRow> queryJobs(final Connection connection, final String region, final Instant start,
			final Instant end, final SlowQueryReadOptions options) throws SQLException {
		final List<JobRow> rows = new ArrayList<>();
		try (PreparedStatement ps = connection
				.prepareStatement(jobsQuerySql(region, options.statementText() != StatementTextMode.NONE))) {
			ps.setQueryTimeout(options.statementTimeoutSeconds());
			ps.setLong(1, start.toEpochMilli());
			ps.setLong(2, end.toEpochMilli());
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					rows.add(new JobRow(rs.getString(1), rs.getLong(2), rs.getDouble(3), rs.getDouble(4),
							rs.getLong(5), rs.getString(6)));
				}
			}
		}
		return rows;
	}

	static String extractLocationFromError(final Throwable error) {
		for (Throwable current = error; current != null; current = current.getCause()) {
			final String msg = current.getMessage();
			if (msg != null) {
				final Matcher matcher = LOCATION_MISMATCH.matcher(msg);
				if (matcher.find()) {
					return matcher.group(1);
				}
			}
		}
		return null;
	}

	static Instant intervalStart(final DatabaseIdentity identity, final Instant end,
			final SlowQueryReadOptions options) {
		Instant start = end.minus(options.effectiveWindow());
		if (identity.isSameAs(options.baselineIdentity()) && options.minIntervalStart() != null
				&& options.minIntervalStart().isAfter(start)) {
			start = options.minIntervalStart();
		}
		final Instant millis = Instant.ofEpochMilli(start.toEpochMilli());
		start = millis.isBefore(start) ? millis.plusMillis(1) : millis;
		if (!start.isBefore(end)) {
			throw new SlowQueryException("BigQuery slow-query interval must begin before the server clock");
		}
		return start;
	}

	static SqlLiteralMasker.Result maskQuery(final String query) {
		if (query == null || query.isBlank()) {
			return SqlLiteralMasker.Result.notMaskable();
		}
		// Fail closed on GoogleSQL-specific triple-quoted strings, raw/byte literals,
		// and hash line comments that SqlLiteralMasker does not parse natively.
		if (query.contains("\"\"\"") || query.contains("'''") || query.contains("#")) {
			return SqlLiteralMasker.Result.notMaskable();
		}
		return SqlLiteralMasker.mask(query, GOOGLE_SQL_MASK_OPTIONS);
	}

	static SlowQueryReport buildReport(final DatabaseIdentity identity, final Instant start, final Instant end,
			final List<JobRow> rows, final SlowQueryReadOptions options) {
		final List<SlowQueryStatement> statements = new ArrayList<>();
		double total = 0;
		int withheld = 0;
		for (JobRow row : rows) {
			if (row.executions() <= 0) {
				continue;
			}
			total += row.totalMs();
			final SqlLiteralMasker.Result masked = options.statementText() == StatementTextMode.NONE
					? SqlLiteralMasker.Result.notMaskable()
					: maskQuery(row.text());
			final StatementTextStatus status = options.statementText() == StatementTextMode.NONE
					? StatementTextStatus.NOT_REQUESTED
					: masked.maskable() ? StatementTextStatus.SHOWN : StatementTextStatus.NOT_MASKABLE;
			if (status == StatementTextStatus.NOT_MASKABLE) {
				withheld++;
			}
			statements.add(new SlowQueryStatement(row.hash(), null, true, row.executions(), row.totalMs(),
					row.totalMs() / row.executions(), row.maxMs(), null, null, null, null, null, row.failed(), null,
					null, null, status, masked.maskedText(), masked.fingerprint()));
		}
		statements.sort(Comparator.comparingDouble(SlowQueryStatement::totalTimeMs).reversed()
				.thenComparing(SlowQueryStatement::identifier));
		final int count = statements.size();
		final boolean truncated = count > options.maxStatements();
		final List<String> reasons = new ArrayList<>();
		reasons.add("Only completed QUERY jobs in INFORMATION_SCHEMA.JOBS_BY_PROJECT for the connected region and "
				+ "retention window (up to 180 days) are counted; running jobs and other regions are omitted.");
		if (withheld > 0) {
			reasons.add(withheld
					+ " SQL text(s) withheld: triple-quoted strings, hash comments, backslash escapes or uncertain quoting remain NOT_MASKABLE.");
		}
		return new SlowQueryReport(SlowQueryReport.FORMAT_VERSION, "BigQuery", null, identity, end,
				SlowQuerySource.BIGQUERY_JOBS,
				Map.of("scope", "connected project and region (INFORMATION_SCHEMA.JOBS_BY_PROJECT)", "timeBasis",
						"job creation_time window; elapsed end_time - start_time", "durationUnit", "milliseconds"),
				SlowQueryAggregation.INTERVAL, start, end, null, false, reasons, truncated, count, total, null,
				truncated ? statements.subList(0, options.maxStatements()) : statements);
	}

	record JobRow(String hash, long executions, double totalMs, double maxMs, long failed, String text) {
	}
}
