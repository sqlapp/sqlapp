/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.slowquery;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.dialect.opengauss.purge.OpenGaussMaintenanceSessionSupport;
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
 * Reads slow query statistics of openGauss from {@code dbe_perf.statement}, the
 * unique SQL of the connected server.
 * <p>
 * The view does not name the database of a statement, so a report covers all
 * databases of the server. It keeps {@code instr_unique_sql_count} entries, 100 by
 * default, and leaves out new statements when it is full. The server normalizes
 * the literals of queries, but not those of utility statements such as
 * {@code PREPARE} or {@code DO}, so every text is masked here as well.
 * </p>
 */
public class OpenGaussSlowQueryReader implements SlowQueryReader {

	private static final Pattern VERSION = Pattern.compile("openGauss\\s+([0-9][^\\s)]*)");

	private static final String SERVER = "SELECT version() AS version, "
			+ "current_setting('enable_resource_track') AS tracking, "
			+ "current_setting('instr_unique_sql_count') AS capacity, "
			+ "current_setting('instr_unique_sql_track_type') AS track_type, "
			+ "current_setting('block_size') AS block_size, pg_postmaster_start_time() AS started, "
			+ "(SELECT count(*) FROM pg_catalog.pg_database WHERE datcompatibility = 'B') AS b_databases";

	/** One scan of the view; the text is the one of the user with the highest time. */
	static String statementsSql(boolean text, int maxStatements) {
		return "SELECT id, executions, elapsed, max_elapsed, cpu, blocks, entries, count(*) OVER () AS cnt, "
				+ "sum(elapsed) OVER () AS total, " + (text ? "query" : "NULL") + " AS query FROM ("
				+ "SELECT unique_sql_id AS id, " + (text ? "query, " : "")
				+ "sum(n_calls) OVER (PARTITION BY unique_sql_id) AS executions, "
				+ "sum(total_elapse_time) OVER (PARTITION BY unique_sql_id) AS elapsed, "
				+ "max(max_elapse_time) OVER (PARTITION BY unique_sql_id) AS max_elapsed, "
				+ "sum(cpu_time) OVER (PARTITION BY unique_sql_id) AS cpu, "
				+ "sum(n_blocks_fetched) OVER (PARTITION BY unique_sql_id) AS blocks, count(*) OVER () AS entries, "
				+ "row_number() OVER (PARTITION BY unique_sql_id ORDER BY total_elapse_time DESC, user_id) AS rn "
				+ "FROM dbe_perf.statement) s WHERE rn = 1 AND executions > 0 "
				+ "ORDER BY elapsed DESC, executions DESC, id LIMIT " + maxStatements;
	}

	@Override
	public SlowQueryReport read(Connection connection, SlowQueryReadOptions options) throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(options, "options");
		if (options.window() != null) {
			throw new SlowQueryException("The window option is only supported for interval sources (such as SQL Server "
					+ "Query Store), not openGauss dbe_perf.statement, which holds cumulative statistics.");
		}
		OpenGaussMaintenanceSessionSupport session = new OpenGaussMaintenanceSessionSupport();
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(options.statementTimeoutSeconds());
			Server server;
			try (ResultSet rs = statement.executeQuery(SERVER)) {
				rs.next();
				requireTracking(rs.getString("tracking"), rs.getInt("capacity"));
				server = new Server(session.identify(connection), version(rs.getString("version")),
						rs.getObject("started", OffsetDateTime.class).toInstant(), rs.getInt("capacity"),
						rs.getString("track_type"), rs.getInt("block_size"), rs.getInt("b_databases") > 0);
			}
			List<UniqueSql> rows = new ArrayList<>();
			try (ResultSet rs = statement.executeQuery(
					statementsSql(options.statementText() != StatementTextMode.NONE, options.maxStatements()))) {
				while (rs.next()) {
					rows.add(new UniqueSql(rs.getString("id"), rs.getString("query"), rs.getLong("executions"),
							rs.getLong("elapsed"), rs.getLong("max_elapsed"), rs.getLong("cpu"), rs.getLong("blocks"),
							rs.getInt("entries"), rs.getInt("cnt"), rs.getLong("total")));
				}
			}
			return buildReport(server, session.currentTime(connection), rows, options);
		} catch (SQLException e) {
			if ("42501".equals(e.getSQLState())) {
				throw new SlowQueryException("Missing privilege to read dbe_perf.statement. "
						+ "Run as a system administrator: ALTER USER <user> MONADMIN", e);
			}
			throw e;
		}
	}

	/** Without tracking the view is empty, which would look like an idle server. */
	static void requireTracking(String tracking, int capacity) {
		if (!"on".equalsIgnoreCase(tracking)) {
			throw new SlowQueryException("openGauss does not collect statement statistics. "
					+ "Run on the server: gs_guc reload -D <data directory> -c \"enable_resource_track=on\"");
		}
		if (capacity <= 0) {
			throw new SlowQueryException("openGauss does not collect statement statistics. "
					+ "Run on the server: gs_guc reload -D <data directory> -c \"instr_unique_sql_count=1000\"");
		}
	}

	static String version(String version) {
		Matcher matcher = VERSION.matcher(version == null ? "" : version);
		return matcher.find() ? matcher.group(1) : null;
	}

	/**
	 * Masks a text. The database of a statement is unknown, so with a MySQL-compatible
	 * database on the server the text can follow its rules: double quotes can enclose a
	 * string, a backslash can escape a quote and {@code #} can start a comment.
	 */
	static SqlLiteralMasker.Result mask(String text, boolean mysqlCompatible) {
		if (!mysqlCompatible) {
			return SqlLiteralMasker.mask(text, SqlLiteralMasker.Options.OPENGAUSS);
		}
		return text.indexOf('\\') >= 0 || text.indexOf('#') >= 0 ? SqlLiteralMasker.Result.notMaskable()
				: SqlLiteralMasker.mask(text, SqlLiteralMasker.Options.OPENGAUSS_B);
	}

	/** Builds the report. Package-private for unit testing without a database. */
	static SlowQueryReport buildReport(Server server, Instant reportedAt, List<UniqueSql> rows,
			SlowQueryReadOptions options) {
		List<String> incompleteReasons = new ArrayList<>();
		// openGauss 5.0 and 6.0 stop at a count one apart from each other
		if (!rows.isEmpty() && rows.getFirst().entries() >= server.capacity() - 1) {
			incompleteReasons.add("The statement statistics are full (instr_unique_sql_count = " + server.capacity()
					+ "), so statements that ran first after that are missing. Raise the setting.");
		}
		List<SlowQueryStatement> statements = new ArrayList<>(rows.size());
		int discarded = 0;
		int notMaskable = 0;
		for (UniqueSql row : rows) {
			StatementTextStatus textStatus = StatementTextStatus.NOT_REQUESTED;
			SqlLiteralMasker.Result masked = SqlLiteralMasker.Result.notMaskable();
			if (options.statementText() != StatementTextMode.NONE) {
				if (row.text() == null || row.text().isEmpty()) {
					textStatus = StatementTextStatus.DISCARDED;
					discarded++;
				} else {
					masked = mask(row.text(), server.mysqlCompatible());
					textStatus = masked.maskable() ? StatementTextStatus.SHOWN : StatementTextStatus.NOT_MASKABLE;
					notMaskable += masked.maskable() ? 0 : 1;
				}
			}
			double totalMs = row.elapsedMicros() / 1000.0;
			double cpuMs = row.cpuMicros() / 1000.0;
			statements.add(new SlowQueryStatement(row.id(), null, null, row.executions(), totalMs,
					totalMs / row.executions(), row.maxMicros() / 1000.0, cpuMs, cpuMs / row.executions(), row.blocks(),
					(double) row.blocks() / row.executions(), null, null, null, null, null, textStatus,
					masked.maskedText(), masked.fingerprint()));
		}
		if (discarded > 0) {
			incompleteReasons.add(discarded + " statement(s) had SQL text discarded by the server.");
		}
		if (notMaskable > 0) {
			incompleteReasons.add(notMaskable
					+ " statement(s) had SQL text withheld because literals could not be masked with certainty.");
		}
		int count = rows.isEmpty() ? 0 : rows.getFirst().statementCount();
		// With "all" the time of a statement in a function is also part of its caller
		Double total = rows.isEmpty() || !"top".equalsIgnoreCase(server.trackType()) ? null
				: Double.valueOf(rows.getFirst().totalMicros() / 1000.0);
		Map<String, Object> sourceDetails = new LinkedHashMap<>();
		sourceDetails.put("scope", "all databases of the server");
		sourceDetails.put("instr_unique_sql_count", server.capacity());
		sourceDetails.put("instr_unique_sql_track_type", server.trackType());
		return new SlowQueryReport(SlowQueryReport.FORMAT_VERSION, "openGauss", server.version(), server.identity(),
				reportedAt, SlowQuerySource.OPENGAUSS_UNIQUE_SQL, sourceDetails, SlowQueryAggregation.CUMULATIVE,
				server.started(), reportedAt, server.blockSize(), incompleteReasons.isEmpty(), incompleteReasons,
				count > statements.size(), count, total, null, statements);
	}

	/** @param mysqlCompatible whether the server has a database with {@code DBCOMPATIBILITY 'B'} */
	record Server(DatabaseIdentity identity, String version, Instant started, int capacity, String trackType,
			int blockSize, boolean mysqlCompatible) {
	}

	/**
	 * @param entries        entries of the view, one for each statement and user
	 * @param statementCount executed statements
	 * @param totalMicros    time of all executed statements
	 */
	record UniqueSql(String id, String text, long executions, long elapsedMicros, long maxMicros, long cpuMicros,
			long blocks, int entries, int statementCount, long totalMicros) {
	}
}
