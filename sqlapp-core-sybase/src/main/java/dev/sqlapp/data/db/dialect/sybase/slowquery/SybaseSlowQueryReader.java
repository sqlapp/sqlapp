/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.slowquery;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.dialect.sybase.purge.SybaseMaintenanceSessionSupport;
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
 * Reads the statement cache of SAP ASE, and adds up the cached statements that
 * differ only in literals or in the settings of the session.
 */
public class SybaseSlowQueryReader implements SlowQueryReader {
	private static final int PERMISSION_DENIED = 10330;

	/** The parameter list that the server appends to a text whose literals it replaced. */
	private static final Pattern AUTO_PARAMETERS = Pattern.compile("\\(@@@V0_\\w+ [^']*\\)\\s*$");

	private static final String SETTINGS = "SELECT c.name, r.value FROM master..sysconfigures c, master..syscurconfigs r "
			+ "WHERE c.config = r.config "
			+ "AND c.name IN ('enable monitoring', 'enable stmt cache monitoring', 'statement cache size')";

	private static final String NOW = "SELECT datediff(ss, '19700101', getutcdate())";

	/** Times of the cache are in the time zone of the server. */
	private static final String STATEMENTS = "SELECT Hashkey, MetricsCount, TotalElapsedTime, MaxElapsedTime, TotalCpuTime, "
			+ "TotalLIO, QuotedIdentifier, "
			+ "datediff(ss, '19700101', CachedDate) + datediff(ss, getdate(), getutcdate()), show_cached_text(SSQLID) "
			+ "FROM master..monCachedStatement WHERE DBID = db_id() AND MetricsCount > 0";

	@Override
	public SlowQueryReport read(final Connection connection, final SlowQueryReadOptions options) throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(options, "options");
		if (options.window() != null) {
			throw new SlowQueryException("The window option is only supported for interval sources (such as SQL Server "
					+ "Query Store), not the SAP ASE statement cache, which is cumulative.");
		}
		final DatabaseIdentity identity = new SybaseMaintenanceSessionSupport().identify(connection);
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(options.statementTimeoutSeconds());
			final Map<String, Integer> settings = new LinkedHashMap<>();
			try (ResultSet rs = statement.executeQuery(SETTINGS)) {
				while (rs.next()) {
					settings.put(rs.getString(1).trim(), rs.getInt(2));
				}
			}
			checkSettings(settings);
			final Instant reportedAt;
			try (ResultSet rs = statement.executeQuery(NOW)) {
				rs.next();
				reportedAt = Instant.ofEpochSecond(rs.getLong(1));
			}
			final Map<String, Entry> entries = new LinkedHashMap<>();
			try (ResultSet rs = statement.executeQuery(STATEMENTS)) {
				while (rs.next()) {
					add(entries, new CachedStatement(rs.getInt(1), rs.getLong(2), rs.getLong(3), rs.getLong(4),
							rs.getLong(5), rs.getLong(6), rs.getInt(7) != 0, Instant.ofEpochSecond(rs.getLong(8)),
							rs.getString(9)));
				}
			} catch (SQLException e) {
				if (e.getErrorCode() == PERMISSION_DENIED) {
					throw new SlowQueryException("The user cannot read master..monCachedStatement. "
							+ "Run: GRANT ROLE mon_role TO <login>", e);
				}
				throw e;
			}
			return buildReport(identity, connection.getMetaData().getDatabaseProductVersion(), reportedAt, entries,
					options);
		}
	}

	/** Without these settings the server refuses to read the cache or has none. */
	static void checkSettings(final Map<String, Integer> settings) {
		final List<String> commands = new ArrayList<>();
		for (final String name : List.of("enable monitoring", "enable stmt cache monitoring")) {
			if (settings.getOrDefault(name, 1) == 0) {
				commands.add("sp_configure '" + name + "', 1");
			}
		}
		if (settings.getOrDefault("statement cache size", 1) == 0) {
			commands.add("sp_configure 'statement cache size', <2 KB pages, for example 10000>");
		}
		if (!commands.isEmpty()) {
			throw new SlowQueryException("SAP ASE does not collect statement statistics. As a login with sa_role run: "
					+ String.join("; ", commands));
		}
	}

	static SqlLiteralMasker.Result mask(final CachedStatement row) {
		if (row.text() == null) {
			return SqlLiteralMasker.Result.notMaskable();
		}
		return SqlLiteralMasker.mask(AUTO_PARAMETERS.matcher(row.text()).replaceFirst("").strip(),
				row.quotedIdentifier() ? SqlLiteralMasker.Options.SQL_SERVER_QUOTED_IDENTIFIER_ON
						: SqlLiteralMasker.Options.SQL_SERVER_QUOTED_IDENTIFIER_OFF_OR_UNKNOWN);
	}

	/** Adds one cached statement, unless it is a query of this reader. */
	static void add(final Map<String, Entry> entries, final CachedStatement row) {
		if (row.text() != null && row.text().contains("master..monCachedStatement")) {
			return;
		}
		final SqlLiteralMasker.Result masked = mask(row);
		entries.computeIfAbsent(
				masked.maskable() ? masked.fingerprint() : "hashkey:" + Integer.toUnsignedString(row.hashkey()),
				id -> new Entry(id, masked, row.text() == null)).add(row);
	}

	static SlowQueryReport buildReport(final DatabaseIdentity identity, final String version, final Instant reportedAt,
			final Map<String, Entry> entries, final SlowQueryReadOptions options) {
		final List<String> reasons = new ArrayList<>();
		final long withheld = entries.values().stream().filter(entry -> !entry.masked.maskable()).count();
		if (withheld > 0 && options.statementText() != StatementTextMode.NONE) {
			reasons.add(withheld + " statement(s) are shown without text, because they left the cache during the read or "
					+ "literals could not be masked with certainty.");
		}
		final List<SlowQueryStatement> statements = entries.values().stream()
				.sorted(Comparator.comparingLong((Entry entry) -> entry.elapsed).reversed()
						.thenComparing(entry -> entry.id))
				.limit(options.maxStatements()).map(entry -> entry.statement(options.statementText())).toList();
		return new SlowQueryReport(SlowQueryReport.FORMAT_VERSION, "SAP ASE", version, identity, reportedAt,
				SlowQuerySource.ASE_STATEMENT_CACHE,
				Map.of("scope", "ad hoc statements of the connected database, without stored procedures", "retention",
						"while the statement stays in the statement cache"),
				SlowQueryAggregation.CUMULATIVE, null, reportedAt, null, reasons.isEmpty(), reasons,
				entries.size() > statements.size(), entries.size(),
				entries.values().stream().mapToDouble(entry -> entry.elapsed).sum(), null, statements);
	}

	/** One row of the cache; times are in milliseconds. */
	record CachedStatement(int hashkey, long executions, long elapsed, long maxElapsed, long cpu, long logicalReads,
			boolean quotedIdentifier, Instant cachedAt, String text) {
	}

	/** The cached statements whose texts are equal without their literals. */
	static final class Entry {
		private final String id;
		private final SqlLiteralMasker.Result masked;
		private final boolean discarded;
		private final Set<Integer> texts = new HashSet<>();
		private int plans;
		private long executions;
		private long elapsed;
		private long maxElapsed;
		private long cpu;
		private long reads;
		private Instant since;

		Entry(final String id, final SqlLiteralMasker.Result masked, final boolean discarded) {
			this.id = id;
			this.masked = masked;
			this.discarded = discarded;
		}

		void add(final CachedStatement row) {
			texts.add(row.hashkey());
			plans++;
			executions += row.executions();
			elapsed += row.elapsed();
			maxElapsed = Math.max(maxElapsed, row.maxElapsed());
			cpu += row.cpu();
			reads += row.logicalReads();
			since = since == null || row.cachedAt().isBefore(since) ? row.cachedAt() : since;
		}

		SlowQueryStatement statement(final StatementTextMode mode) {
			final StatementTextStatus status = mode == StatementTextMode.NONE ? StatementTextStatus.NOT_REQUESTED
					: masked.maskable() ? StatementTextStatus.SHOWN
							: discarded ? StatementTextStatus.DISCARDED : StatementTextStatus.NOT_MASKABLE;
			final boolean shown = status == StatementTextStatus.SHOWN;
			return new SlowQueryStatement(id, null, null, executions, elapsed, (double) elapsed / executions,
					(double) maxElapsed, (double) cpu, (double) cpu / executions, reads, (double) reads / executions, null,
					null, texts.size(), plans, since, status, shown ? masked.maskedText() : null,
					shown ? masked.fingerprint() : null);
		}
	}
}
