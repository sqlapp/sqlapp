/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.slowquery;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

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
 * Reads slow query statistics of MySQL 5.7 and later from
 * {@code performance_schema.events_statements_summary_by_digest}. The counters
 * are cumulative and start again with the server or when the table is truncated.
 * Only the normalized text is read, never {@code QUERY_SAMPLE_TEXT}.
 */
public class MySqlSlowQueryReader implements SlowQueryReader {

	/** Access denied to a database, a table, a column or an operation. */
	private static final Set<Integer> PERMISSION_ERRORS = Set.of(1044, 1142, 1143, 1227);

	private static final String CONSUMERS = "SELECT NAME, ENABLED FROM performance_schema.setup_consumers "
			+ "WHERE NAME IN ('global_instrumentation', 'statements_digest', 'events_statements_cpu')";

	/** Every row is as old as its digest, so the oldest one shows when counting started. */
	private static final String COUNTED_SINCE = "SELECT UNIX_TIMESTAMP(MIN(FIRST_SEEN)), UNIX_TIMESTAMP(NOW(6)) "
			+ "FROM performance_schema.events_statements_summary_by_digest";

	/** @return product name for the report and the messages */
	protected String productName() {
		return "MySQL";
	}

	/** @return SQL expression that identifies the server whose statistics are read */
	protected String serverIdentifierSql() {
		return "CONCAT('mysql-server:', @@server_uuid)";
	}

	/**
	 * There is no digest for statements that a client prepared on the server and
	 * executes with the binary protocol. Only their sum for the whole server is known.
	 */
	private List<String> readLeftOut(Statement statement) throws SQLException {
		try (ResultSet rs = statement.executeQuery("SELECT COUNT_STAR, SUM_TIMER_WAIT / 1e9 "
				+ "FROM performance_schema.events_statements_summary_global_by_event_name "
				+ "WHERE EVENT_NAME = 'statement/com/Execute' AND COUNT_STAR > 0")) {
			if (!rs.next()) {
				return List.of();
			}
			return List.of(productName() + " does not list server-side prepared statements: " + rs.getLong(1)
					+ " execution(s) with " + Math.round(rs.getDouble(2)) + " ms in all databases of the server are "
					+ "missing. Let the driver prepare statements on the client to see them.");
		}
	}

	@Override
	public SlowQueryReport read(Connection connection, SlowQueryReadOptions options) throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(options, "options");
		if (options.window() != null) {
			throw new SlowQueryException("The window option is only supported for interval sources (such as SQL Server "
					+ "Query Store), not " + productName() + " statement digests, which are cumulative statistics.");
		}
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(options.statementTimeoutSeconds());
			Settings settings = readSettings(statement);
			boolean cpu = readConsumers(statement, settings.product());
			List<DigestRow> rows = readRows(connection, settings.schema(), cpu, options);
			List<String> leftOut = readLeftOut(statement);
			// Read last, so that no row is newer than the time of the report
			try (ResultSet rs = statement.executeQuery(COUNTED_SINCE)) {
				rs.next();
				return buildReport(settings, instant(rs.getBigDecimal(1)), instant(rs.getBigDecimal(2)), rows, leftOut,
						options);
			}
		} catch (SQLException e) {
			if (PERMISSION_ERRORS.contains(e.getErrorCode())) {
				throw new SlowQueryException("Missing privilege to read the performance schema. "
						+ "Run: GRANT SELECT ON performance_schema.* TO <user>;", e);
			}
			throw e;
		}
	}

	private Settings readSettings(Statement statement) throws SQLException {
		String product = productName();
		try (ResultSet rs = statement.executeQuery("SELECT @@global.performance_schema, "
				+ "@@global.performance_schema_digests_size, @@global.max_digest_length, " + serverIdentifierSql()
				+ ", DATABASE(), VERSION()")) {
			rs.next();
			if (!rs.getBoolean(1)) {
				throw new SlowQueryException("The performance schema is off, so " + product
						+ " collects no statement statistics. Start the server with performance_schema=ON.");
			}
			if (rs.getLong(2) == 0 || rs.getLong(3) == 0) {
				throw new SlowQueryException(product + " collects no statement digests, because "
						+ "performance_schema_digests_size or max_digest_length is 0. "
						+ "Remove the setting and restart the server.");
			}
			Settings settings = new Settings(product, rs.getString(4), rs.getString(5), rs.getString(6), rs.getLong(2));
			if (settings.schema() == null) {
				throw new SlowQueryException("No database is selected. Add the database name to the JDBC URL "
						+ "(jdbc:" + product.toLowerCase(Locale.ROOT) + "://host:3306/database).");
			}
			return settings;
		}
	}

	/**
	 * @return whether the CPU time is collected; the column exists from the same
	 *         version as its consumer (8.0.28)
	 */
	private static boolean readConsumers(Statement statement, String product) throws SQLException {
		Map<String, Boolean> enabled = new HashMap<>();
		try (ResultSet rs = statement.executeQuery(CONSUMERS)) {
			while (rs.next()) {
				enabled.put(rs.getString(1), "YES".equals(rs.getString(2)));
			}
		}
		for (String name : List.of("global_instrumentation", "statements_digest")) {
			if (!enabled.getOrDefault(name, false)) {
				throw new SlowQueryException(product + " collects no statement digests, because the consumer " + name
						+ " is off. Enable it before running reportSlowQueries: UPDATE performance_schema.setup_consumers "
						+ "SET ENABLED = 'YES' WHERE NAME = '" + name + "';");
			}
		}
		return enabled.getOrDefault("events_statements_cpu", false);
	}

	/** One query for the database and the row of the digests that did not fit. */
	static String statementsSql(boolean cpu, boolean text) {
		return "SELECT DIGEST, " + (text ? "DIGEST_TEXT" : "NULL") + ", COUNT_STAR, SUM_TIMER_WAIT / 1e9, "
				+ "MAX_TIMER_WAIT / 1e9, " + (cpu ? "SUM_CPU_TIME / 1e9" : "NULL")
				+ ", SUM_ERRORS, UNIX_TIMESTAMP(FIRST_SEEN) FROM performance_schema.events_statements_summary_by_digest "
				+ "WHERE SCHEMA_NAME = ? OR DIGEST IS NULL";
	}

	private static List<DigestRow> readRows(Connection connection, String schema, boolean cpu,
			SlowQueryReadOptions options) throws SQLException {
		List<DigestRow> rows = new ArrayList<>();
		try (PreparedStatement ps = connection
				.prepareStatement(statementsSql(cpu, options.statementText() != StatementTextMode.NONE))) {
			ps.setQueryTimeout(options.statementTimeoutSeconds());
			ps.setString(1, schema);
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					double cpuMs = rs.getDouble(6);
					Double cpuTimeMs = rs.wasNull() ? null : cpuMs;
					rows.add(new DigestRow(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getDouble(4),
							rs.getDouble(5), cpuTimeMs, rs.getLong(7), instant(rs.getBigDecimal(8))));
				}
			}
		}
		return rows;
	}

	/**
	 * Builds the report from the rows of one database. Package-private for unit
	 * testing without a database.
	 */
	static SlowQueryReport buildReport(Settings settings, Instant countedSince, Instant reportedAt,
			List<DigestRow> rows, List<String> leftOut, SlowQueryReadOptions options) {
		List<String> incompleteReasons = new ArrayList<>(leftOut);
		List<SlowQueryStatement> statements = new ArrayList<>(rows.size());
		double totalMeasuredTimeMs = 0.0;
		int notMaskable = 0;
		for (DigestRow row : rows) {
			if (row.executions() <= 0) {
				continue;
			}
			if (row.digest() == null) {
				incompleteReasons.add("The digest table is full (performance_schema_digests_size=" + settings.digestsSize()
						+ "): " + row.executions() + " execution(s) with " + Math.round(row.totalTimeMs())
						+ " ms of all databases are not listed by statement. Raise the setting and restart the server, "
						+ "or truncate performance_schema.events_statements_summary_by_digest.");
				continue;
			}
			totalMeasuredTimeMs += row.totalTimeMs();
			StatementTextStatus textStatus = StatementTextStatus.NOT_REQUESTED;
			SqlLiteralMasker.Result masked = SqlLiteralMasker.Result.notMaskable();
			if (options.statementText() != StatementTextMode.NONE) {
				masked = SqlLiteralMasker.mask(row.text(), SqlLiteralMasker.Options.MYSQL_DIGEST);
				textStatus = masked.maskable() ? StatementTextStatus.SHOWN : StatementTextStatus.NOT_MASKABLE;
				if (!masked.maskable()) {
					notMaskable++;
				}
			}
			statements.add(new SlowQueryStatement(row.digest(), null, null, row.executions(), row.totalTimeMs(),
					row.totalTimeMs() / row.executions(), row.maxTimeMs(), row.cpuTimeMs(),
					row.cpuTimeMs() == null ? null : row.cpuTimeMs() / row.executions(), null, null, null, row.errors(),
					null, null, row.firstSeen(), textStatus, masked.maskedText(), masked.fingerprint()));
		}
		if (notMaskable > 0) {
			incompleteReasons.add(notMaskable
					+ " statement(s) had SQL text withheld because literals could not be masked with certainty.");
		}
		statements.sort(Comparator.comparingDouble(SlowQueryStatement::totalTimeMs).reversed()
				.thenComparing(Comparator.comparingLong(SlowQueryStatement::executions).reversed())
				.thenComparing(SlowQueryStatement::identifier));
		int count = statements.size();
		boolean truncated = count > options.maxStatements();

		Map<String, Object> sourceDetails = new LinkedHashMap<>();
		sourceDetails.put("schema", settings.schema());
		sourceDetails.put("digestsSize", settings.digestsSize());
		// The statistics belong to one server and one database. The identity used by
		// maintenance has no database and can be the one of a replication group.
		DatabaseIdentity identity = new DatabaseIdentity(settings.server(), settings.schema(), settings.schema());
		return new SlowQueryReport(SlowQueryReport.FORMAT_VERSION, settings.product(), settings.version(), identity, reportedAt,
				SlowQuerySource.EVENTS_STATEMENTS_SUMMARY_BY_DIGEST, sourceDetails, SlowQueryAggregation.CUMULATIVE,
				countedSince, reportedAt, null, incompleteReasons.isEmpty(), incompleteReasons, truncated, count,
				totalMeasuredTimeMs, null, truncated ? statements.subList(0, options.maxStatements()) : statements);
	}

	private static Instant instant(BigDecimal epochSeconds) {
		// Zero stands for a missing time
		if (epochSeconds == null || epochSeconds.signum() == 0) {
			return null;
		}
		return Instant.ofEpochSecond(epochSeconds.longValue(),
				epochSeconds.remainder(BigDecimal.ONE).movePointRight(9).longValue());
	}

	record Settings(String product, String server, String schema, String version, long digestsSize) {
	}

	record DigestRow(String digest, String text, long executions, double totalTimeMs, double maxTimeMs,
			Double cpuTimeMs, long errors, Instant firstSeen) {
	}
}
