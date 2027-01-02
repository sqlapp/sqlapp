/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.slowquery;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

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
 * Reads the request history of the Vertica Data Collector and adds up the requests
 * with the same digest. A request belongs to the interval in which it completed.
 */
public class VerticaSlowQueryReader implements SlowQueryReader {
	private static final String UNDEFINED_COLUMN = "42703";
	private static final DateTimeFormatter UTC = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSSSSS")
			.withZone(ZoneOffset.UTC);

	private static final String DATABASE = "SELECT CURRENT_DATABASE() AS NAME, "
			+ "FLOOR(EXTRACT(EPOCH FROM CLOCK_TIMESTAMP()) * 1000)::INT AS REPORTED, "
			+ "n.NODE, s.CREATED "
			+ "FROM (SELECT MIN(node_name || ':' || node_address) AS NODE FROM v_catalog.nodes) n CROSS JOIN "
			+ "(SELECT MIN(create_time)::VARCHAR AS CREATED FROM v_catalog.schemata WHERE schema_name = 'public') s";

	private static final String ADMIN = "SELECT HAS_ROLE('dbadmin'), HAS_ROLE('pseudosuperuser')";

	/** HAS_ROLE also accepts a role that is not enabled, so look for the rows of others. */
	private static final String OTHER_USERS = "SELECT 1 FROM v_internal.dc_requests_issued "
			+ "WHERE user_name <> CURRENT_USER() LIMIT 1";

	/** When the Data Collector has dropped records, the time of the oldest record that every node still has. */
	private static final String RETENTION = "SELECT FLOOR(EXTRACT(EPOCH FROM MAX(first_time)) * 1000)::INT "
			+ "FROM v_monitor.data_collector WHERE component IN ('RequestsIssued', 'RequestsCompleted') "
			+ "AND retired_records > 0";

	/** The requests without a digest come first, as one row. */
	static String requestsSql(final boolean text, final Instant start, final Instant end, final int maxStatements) {
		return "SELECT DIGEST, EXECUTIONS, TOTAL, LONGEST, FAILED, TEXT, COUNT(DIGEST) OVER () AS DIGESTS, "
				+ "SUM(CASE WHEN DIGEST IS NOT NULL THEN TOTAL END) OVER () AS ALL_TOTAL FROM ("
				+ "SELECT i.digest AS DIGEST, COUNT(*) AS EXECUTIONS, "
				+ "SUM(DATEDIFF('microsecond', i.started, c.time)) AS TOTAL, "
				+ "MAX(DATEDIFF('microsecond', i.started, c.time)) AS LONGEST, "
				+ "SUM(CASE WHEN c.success THEN 0 ELSE 1 END) AS FAILED, "
				+ (text ? "MAX(i.request)" : "NULL::VARCHAR") + " AS TEXT FROM v_internal.dc_requests_completed c "
				+ "INNER JOIN (SELECT node_name, session_id, request_id, MIN(time) AS started, MAX(digest) AS digest"
				+ (text ? ", MAX(request) AS request" : "")
				+ " FROM v_internal.dc_requests_issued GROUP BY node_name, session_id, request_id) i "
				+ "ON i.node_name = c.node_name AND i.session_id = c.session_id AND i.request_id = c.request_id "
				+ "WHERE c.time >= " + timestamp(start) + " AND c.time < " + timestamp(end) + " GROUP BY i.digest) s "
				+ "ORDER BY CASE WHEN DIGEST IS NULL THEN 0 ELSE 1 END, TOTAL DESC, DIGEST LIMIT "
				+ (maxStatements + 1L);
	}

	private static String timestamp(final Instant value) {
		return "TIMESTAMPTZ '" + UTC.format(value) + "+00'";
	}

	@Override
	public SlowQueryReport read(final Connection connection, final SlowQueryReadOptions options) throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(options, "options");
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(options.statementTimeoutSeconds());
			final DatabaseIdentity identity;
			final Instant end;
			try (ResultSet rs = statement.executeQuery(DATABASE)) {
				rs.next();
				final String node = rs.getString("NODE");
				identity = new DatabaseIdentity(node == null ? null : "vertica:" + node, rs.getString("CREATED"),
						rs.getString("NAME"));
				end = Instant.ofEpochMilli(rs.getLong("REPORTED"));
			}
			boolean allUsers;
			try (ResultSet rs = statement.executeQuery(ADMIN)) {
				allUsers = rs.next() && (rs.getBoolean(1) || rs.getBoolean(2));
			}
			if (!allUsers) {
				try (ResultSet rs = statement.executeQuery(OTHER_USERS)) {
					allUsers = rs.next();
				}
			}
			Instant retained = null;
			try (ResultSet rs = statement.executeQuery(RETENTION)) {
				if (rs.next()) {
					final long millis = rs.getLong(1);
					retained = rs.wasNull() ? null : Instant.ofEpochMilli(millis);
				}
			}
			final Instant start = intervalStart(identity, end, options);
			final List<RequestRow> rows = new ArrayList<>();
			try (ResultSet rs = statement.executeQuery(requestsSql(options.statementText() != StatementTextMode.NONE,
					start, end, options.maxStatements()))) {
				while (rs.next()) {
					rows.add(new RequestRow(rs.getString("DIGEST"), rs.getLong("EXECUTIONS"), rs.getLong("TOTAL"),
							rs.getLong("LONGEST"), rs.getLong("FAILED"), rs.getString("TEXT"), rs.getInt("DIGESTS"),
							rs.getLong("ALL_TOTAL")));
				}
			} catch (SQLException e) {
				if (UNDEFINED_COLUMN.equals(e.getSQLState())) {
					throw new SlowQueryException("This Vertica version records no digest in dc_requests_issued, "
							+ "which the slow query report needs to add up requests.", e);
				}
				throw e;
			}
			return buildReport(new Source(connection.getMetaData().getDatabaseProductVersion(), identity, allUsers,
					retained), start, end, rows, options);
		}
	}

	static Instant intervalStart(final DatabaseIdentity identity, final Instant end,
			final SlowQueryReadOptions options) {
		Instant start = end.minus(options.effectiveWindow());
		if (identity.isSameAs(options.baselineIdentity()) && options.minIntervalStart() != null
				&& options.minIntervalStart().isAfter(start)) {
			start = options.minIntervalStart();
		}
		if (!start.isBefore(end)) {
			throw new SlowQueryException("The interval of the slow query report must begin before the server clock");
		}
		return start;
	}

	static SlowQueryReport buildReport(final Source source, final Instant start, final Instant end,
			final List<RequestRow> rows, final SlowQueryReadOptions options) {
		final List<String> reasons = new ArrayList<>();
		if (!source.allUsers()) {
			reasons.add("Only requests of the current user are visible. Run: GRANT SYSMONITOR TO <user>, "
					+ "and enable the role, for example with ALTER USER <user> DEFAULT ROLE SYSMONITOR");
		}
		if (source.retainedFrom() != null && source.retainedFrom().isAfter(start)) {
			reasons.add("The Data Collector has dropped requests before " + source.retainedFrom()
					+ ". Use a shorter window or raise the retention of RequestsIssued and RequestsCompleted.");
		}
		final List<SlowQueryStatement> statements = new ArrayList<>();
		int notMaskable = 0;
		int digests = 0;
		long total = 0;
		for (RequestRow row : rows) {
			digests = row.digests();
			total = row.allMicros();
			if (row.digest() == null) {
				reasons.add(row.executions() + " request(s) without a digest, such as COPY and DDL, took "
						+ row.totalMicros() / 1000 + " ms and are not listed.");
				continue;
			}
			if (statements.size() == options.maxStatements()) {
				break;
			}
			StatementTextStatus status = StatementTextStatus.NOT_REQUESTED;
			SqlLiteralMasker.Result masked = SqlLiteralMasker.Result.notMaskable();
			if (options.statementText() != StatementTextMode.NONE) {
				if (row.text() == null) {
					status = StatementTextStatus.DISCARDED;
				} else {
					masked = SqlLiteralMasker.mask(row.text(), SqlLiteralMasker.Options.POSTGRES);
					status = masked.maskable() ? StatementTextStatus.SHOWN : StatementTextStatus.NOT_MASKABLE;
					notMaskable += masked.maskable() ? 0 : 1;
				}
			}
			final double totalMs = row.totalMicros() / 1000.0;
			statements.add(new SlowQueryStatement(row.digest(), null, null, row.executions(), totalMs,
					totalMs / row.executions(), row.maxMicros() / 1000.0, null, null, null, null, null, row.failed(),
					null, null, null, status, masked.maskedText(), masked.fingerprint()));
		}
		if (notMaskable > 0) {
			reasons.add(notMaskable
					+ " statement(s) had SQL text withheld because literals could not be masked with certainty.");
		}
		return new SlowQueryReport(SlowQueryReport.FORMAT_VERSION, "Vertica", source.version(), source.identity(), end,
				SlowQuerySource.VERTICA_REQUESTS,
				Map.of("scope", "connected database, all nodes", "timeBasis", "completion time of the request"),
				SlowQueryAggregation.INTERVAL, start, end, null, reasons.isEmpty(), reasons,
				digests > statements.size(), digests, total / 1000.0, null, statements);
	}

	/**
	 * @param allUsers     whether requests of other users are visible
	 * @param retainedFrom time before which requests were dropped, or {@code null}
	 */
	record Source(String version, DatabaseIdentity identity, boolean allUsers, Instant retainedFrom) {
	}

	/** @param digest {@code null} for the sum of all requests without a digest */
	record RequestRow(String digest, long executions, long totalMicros, long maxMicros, long failed, String text,
			int digests, long allMicros) {
	}
}
