/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.slowquery;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.slowquery.*;

/** Node-local, completion-time query-log intervals with fail-closed SQL masking. */
public class ClickHouseSlowQueryReader implements SlowQueryReader {
	static String sql(boolean text) {
		return "SELECT toString(normalized_query_hash), count(), sum(query_duration_ms), "
			+ "max(query_duration_ms), countIf(type = 'ExceptionWhileProcessing'), "
			+ (text ? "argMax(query, event_time_microseconds)" : "NULL") + " FROM system.query_log "
			+ "WHERE is_initial_query = 1 AND type IN ('QueryFinish', 'ExceptionWhileProcessing') "
			+ "AND current_database = ? AND event_time_microseconds >= fromUnixTimestamp64Milli(?) "
			+ "AND event_time_microseconds < fromUnixTimestamp64Milli(?) GROUP BY normalized_query_hash";
	}

	@Override
	public SlowQueryReport read(Connection connection, SlowQueryReadOptions options) throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(options, "options");
		try {
			DatabaseIdentity identity;
			String version;
			Instant end;
			try (var statement = connection.createStatement()) {
				statement.setQueryTimeout(options.statementTimeoutSeconds());
				try (var rows = statement.executeQuery("SELECT toString(serverUUID()), currentDatabase(), version(), "
						+ "toUnixTimestamp64Milli(now64(3)), "
						+ "(SELECT toString(uuid) FROM system.databases WHERE name = currentDatabase())")) {
					if (!rows.next())
						throw new SQLException("ClickHouse server identity returned no row");
					String databaseId = rows.getString(5);
					if ("00000000-0000-0000-0000-000000000000".equals(databaseId))
						databaseId = null;
					identity = new DatabaseIdentity(rows.getString(1), databaseId, rows.getString(2));
					version = rows.getString(3);
					end = Instant.ofEpochMilli(rows.getLong(4));
				}
			}
			Instant start = intervalStart(identity, end, options);
			List<LogRow> entries = new ArrayList<>();
			try (var statement = connection.prepareStatement(sql(options.statementText() != StatementTextMode.NONE))) {
				statement.setQueryTimeout(options.statementTimeoutSeconds());
				statement.setString(1, identity.databaseName());
				statement.setLong(2, start.toEpochMilli());
				statement.setLong(3, end.toEpochMilli());
				try (var rows = statement.executeQuery()) {
					while (rows.next())
						entries.add(new LogRow(rows.getString(1), rows.getLong(2), rows.getDouble(3), rows.getDouble(4), rows.getLong(5), rows.getString(6)));
				}
			}
			if (entries.isEmpty())
				throw new SlowQueryException("No logged ClickHouse initial-query completions in the requested interval. "
						+ "Check query_log, log_queries, filters, sampling, retention and flush delay; an empty log does not prove zero activity.");
			return buildReport(identity, version, start, end, entries, options);
		} catch (SQLException e) {
			if (e.getErrorCode() == 497 || e.getErrorCode() == 60)
				throw new SlowQueryException("ClickHouse slow-query reporting requires system.query_log and SELECT on "
						+ "system.query_log and system.databases. Enable query_log/log_queries and grant access before retrying.", e);
			throw e;
		}
	}

	static Instant intervalStart(DatabaseIdentity identity, Instant end, SlowQueryReadOptions options) {
		Instant start = end.minus(options.effectiveWindow());
		if (identity.isSameAs(options.baselineIdentity()) && options.minIntervalStart() != null
				&& options.minIntervalStart().isAfter(start))
			start = options.minIntervalStart();
		// Bind and advertise identical millisecond boundaries.
		Instant millis = Instant.ofEpochMilli(start.toEpochMilli());
		start = millis.isBefore(start) ? millis.plusMillis(1) : millis;
		if (!start.isBefore(end))
			throw new SlowQueryException("ClickHouse slow-query interval must begin before the server clock");
		return start;
	}

	static SlowQueryReport buildReport(DatabaseIdentity identity, String version, Instant start, Instant end,
			List<LogRow> rows, SlowQueryReadOptions options) {
		List<SlowQueryStatement> statements = new ArrayList<>();
		double total = 0;
		int withheld = 0;
		for (LogRow row : rows) {
			if (row.executions() <= 0)
				continue;
			total += row.totalMs();
			var masked = options.statementText() == StatementTextMode.NONE ? SqlLiteralMasker.Result.notMaskable()
					: ClickHouseQueryMasker.mask(row.text());
			var status = options.statementText() == StatementTextMode.NONE ? StatementTextStatus.NOT_REQUESTED
					: masked.maskable() ? StatementTextStatus.SHOWN : StatementTextStatus.NOT_MASKABLE;
			if (status == StatementTextStatus.NOT_MASKABLE)
				withheld++;
			statements.add(new SlowQueryStatement(row.hash(), null, true, row.executions(), row.totalMs(),
					row.totalMs() / row.executions(), row.maxMs(), null, null, null, null, null, row.failed(), null,
					null, null, status, masked.maskedText(), masked.fingerprint()));
		}
		statements.sort(Comparator.comparingDouble(SlowQueryStatement::totalTimeMs).reversed()
				.thenComparing(SlowQueryStatement::identifier));
		int count = statements.size();
		boolean truncated = count > options.maxStatements();
		List<String> reasons = new ArrayList<>();
		reasons.add("Only retained, flushed, logged initial-query completion events on the connected node are counted. "
				+ "Logging filters, sampling, retention and flush delay can omit executions; no logs are flushed or settings changed.");
		if (withheld > 0)
			reasons.add(withheld + " SQL text(s) withheld: only lexically complete SELECT/WITH queries are masked. "
					+ "INSERT payloads, other statement kinds and uncertain quoting remain NOT_MASKABLE.");
		return new SlowQueryReport(SlowQueryReport.FORMAT_VERSION, "ClickHouse", version, identity, end,
				SlowQuerySource.CLICKHOUSE_QUERY_LOG, Map.of("scope", "connected node and current_database",
						"timeBasis", "completion event_time_microseconds", "durationUnit", "milliseconds"),
				SlowQueryAggregation.INTERVAL, start, end, null, false, reasons, truncated, count, total, null,
				truncated ? statements.subList(0, options.maxStatements()) : statements);
	}

	record LogRow(String hash, long executions, double totalMs, double maxMs, long failed, String text) {
		LogRow(String hash, long executions, double totalMs, double maxMs, long failed) {
			this(hash, executions, totalMs, maxMs, failed, null);
		}
	}
}
