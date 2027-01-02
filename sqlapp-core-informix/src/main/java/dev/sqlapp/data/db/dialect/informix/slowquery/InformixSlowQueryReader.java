/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.slowquery;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import dev.sqlapp.data.db.dialect.informix.partition.InformixPartitionApplySupport;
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
 * Reads the SQL trace of Informix, which keeps one row for each of the latest
 * executions, and adds up the statements that differ only in literals.
 */
public class InformixSlowQueryReader implements SlowQueryReader {
	/** Identifier of the entry for all texts whose literals cannot be masked. */
	static final String NOT_MASKABLE = "not-maskable";

	private static final String TRACE = "syssqltrace";

	/** Double quotes can enclose strings, unless DELIMIDENT is set by the client. */
	private static final SqlLiteralMasker.Options LITERALS = new SqlLiteralMasker.Options(false, false, false, false,
			false);

	/** The driver looks up names in the case of the catalog, so columns are read by position. */
	private static final String INFO = "SELECT MOD(i.flags, 2), MOD(TRUNC(i.flags / 32), 2), "
			+ "i.ntraces, i.starttime, DBINFO('utc_current'), "
			+ "(SELECT COUNT(*) FROM sysmaster:syssqltrace), "
			+ "(SELECT MIN(sql_finishtime) FROM sysmaster:syssqltrace), "
			+ "(SELECT d.partnum FROM sysmaster:sysdatabases d WHERE d.name = DBINFO('dbname')) "
			+ "FROM sysmaster:syssqltrace_info i";

	static String traceSql(final long databaseId, final Instant start, final Instant end) {
		return "SELECT TRIM(sql_statement), sql_stmtlen, sql_runtime, sql_sqlerror, sql_bfreads FROM sysmaster:" + TRACE
				+ " WHERE sql_dbspartnum = " + databaseId + " AND sql_finishtime >= " + seconds(start)
				+ " AND sql_finishtime < " + seconds(end);
	}

	/** The trace has whole seconds. */
	private static long seconds(final Instant value) {
		return value.getNano() == 0 ? value.getEpochSecond() : value.getEpochSecond() + 1;
	}

	@Override
	public SlowQueryReport read(final Connection connection, final SlowQueryReadOptions options) throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(options, "options");
		final DatabaseIdentity identity = new InformixPartitionApplySupport().identify(connection);
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(options.statementTimeoutSeconds());
			final Source source;
			final Instant end;
			final long databaseId;
			try (ResultSet rs = statement.executeQuery(INFO)) {
				if (!rs.next() || rs.getInt(1) != 1 || rs.getLong(3) == 0) {
					throw new SlowQueryException("Informix SQL tracing is off. As user informix run in the database "
							+ "sysadmin: EXECUTE FUNCTION task('set sql tracing on', 20000, 4, 'low', 'global')");
				}
				end = Instant.ofEpochSecond(rs.getLong(5));
				databaseId = rs.getLong(8);
				final long oldest = rs.getLong(7);
				final Instant oldestTrace = rs.wasNull() ? null : Instant.ofEpochSecond(oldest);
				source = new Source(connection.getMetaData().getDatabaseProductVersion(), identity,
						rs.getInt(2) == 1, Instant.ofEpochSecond(rs.getLong(4)), rs.getLong(3),
						rs.getLong(6) >= rs.getLong(3) ? oldestTrace : null);
			}
			final Instant start = intervalStart(identity, end, options);
			final Map<String, Entry> entries = new LinkedHashMap<>();
			try (ResultSet rs = statement.executeQuery(traceSql(databaseId, start, end))) {
				while (rs.next()) {
					add(entries, new TraceRow(rs.getString(1), rs.getInt(2), rs.getDouble(3), rs.getInt(4) != 0,
							rs.getLong(5)));
				}
			}
			return buildReport(source, start, end, entries, options);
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

	static SqlLiteralMasker.Result mask(final String sql) {
		final SqlLiteralMasker.Result result = SqlLiteralMasker.mask(sql, LITERALS);
		// A {comment} is not removed, and a quote in it would hide where literals begin
		return result.maskable() && result.maskedText().contains("{") ? SqlLiteralMasker.Result.notMaskable() : result;
	}

	/** Adds one execution, unless it is a query of this reader. */
	static void add(final Map<String, Entry> entries, final TraceRow row) {
		final String text = row.text() == null ? "" : row.text();
		if (text.contains("sysmaster:" + TRACE)) {
			return;
		}
		final SqlLiteralMasker.Result masked = mask(text);
		entries.computeIfAbsent(masked.maskable() ? masked.fingerprint() : NOT_MASKABLE, id -> new Entry(id, masked))
				.add(row, text.length() < row.length());
	}

	static SlowQueryReport buildReport(final Source source, final Instant start, final Instant end,
			final Map<String, Entry> entries, final SlowQueryReadOptions options) {
		final List<String> reasons = new ArrayList<>();
		if (source.onlySomeUsers()) {
			reasons.add("SQL tracing is in user mode and records only the sessions it was switched on for.");
		}
		if (source.tracingSince().isAfter(start)) {
			reasons.add("SQL tracing began at " + source.tracingSince() + ", after the beginning of the interval.");
		}
		if (source.fullSince() != null && !source.fullSince().isBefore(start)) {
			reasons.add("The SQL trace keeps the latest " + source.capacity() + " statements of the server and has "
					+ "dropped those before " + source.fullSince()
					+ ". Use a shorter window or switch tracing on with more traces.");
		}
		final int cut = entries.values().stream().mapToInt(entry -> entry.cut).sum();
		if (cut > 0) {
			reasons.add(cut + " execution(s) have a text that was cut by the trace size, so different statements may be "
					+ "added up. Switch tracing on with a larger trace size.");
		}
		final Entry withheld = entries.get(NOT_MASKABLE);
		if (withheld != null && options.statementText() != StatementTextMode.NONE) {
			reasons.add(withheld.executions
					+ " execution(s) are in one entry without text, because literals could not be masked with certainty.");
		}
		final List<SlowQueryStatement> statements = entries.values().stream()
				.sorted(Comparator.comparingDouble((Entry entry) -> entry.totalSeconds).reversed()
						.thenComparing(entry -> entry.id))
				.limit(options.maxStatements()).map(entry -> entry.statement(options.statementText())).toList();
		return new SlowQueryReport(SlowQueryReport.FORMAT_VERSION, "Informix", source.version(), source.identity(), end,
				SlowQuerySource.INFORMIX_SQL_TRACE,
				Map.of("scope", "connected database", "timeBasis", "completion time of the statement", "traces",
						source.capacity()),
				SlowQueryAggregation.INTERVAL, start, end, null, reasons.isEmpty(), reasons,
				entries.size() > statements.size(), entries.size(),
				entries.values().stream().mapToDouble(entry -> entry.totalSeconds).sum() * 1000, null, statements);
	}

	/**
	 * @param onlySomeUsers whether only chosen sessions are traced
	 * @param tracingSince  when tracing was switched on
	 * @param capacity      number of traces that are kept
	 * @param fullSince     time of the oldest trace when older ones may be gone, or
	 *                      {@code null}
	 */
	record Source(String version, DatabaseIdentity identity, boolean onlySomeUsers, Instant tracingSince, long capacity,
			Instant fullSince) {
	}

	/** One execution. {@code length} is the length of the whole text. */
	record TraceRow(String text, int length, double seconds, boolean failed, long bufferReads) {
	}

	/** The executions whose texts are equal without their literals. */
	static final class Entry {
		private final String id;
		private final SqlLiteralMasker.Result masked;
		private long executions;
		private int cut;
		private long failed;
		private long reads;
		private double totalSeconds;
		private double maxSeconds;

		Entry(final String id, final SqlLiteralMasker.Result masked) {
			this.id = id;
			this.masked = masked;
		}

		void add(final TraceRow row, final boolean isCut) {
			executions++;
			cut += isCut ? 1 : 0;
			failed += row.failed() ? 1 : 0;
			reads += row.bufferReads();
			totalSeconds += row.seconds();
			maxSeconds = Math.max(maxSeconds, row.seconds());
		}

		SlowQueryStatement statement(final StatementTextMode mode) {
			final StatementTextStatus status = mode == StatementTextMode.NONE ? StatementTextStatus.NOT_REQUESTED
					: masked.maskable() ? StatementTextStatus.SHOWN : StatementTextStatus.NOT_MASKABLE;
			final boolean shown = status == StatementTextStatus.SHOWN;
			return new SlowQueryStatement(id, null, null, executions, totalSeconds * 1000,
					totalSeconds * 1000 / executions, maxSeconds * 1000, null, null, reads, (double) reads / executions,
					null, failed, null, null, null, status, shown ? masked.maskedText() : null,
					shown ? masked.fingerprint() : null);
		}
	}
}
