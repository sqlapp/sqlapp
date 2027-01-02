/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.slowquery;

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

import dev.sqlapp.data.db.dialect.h2.purge.H2MaintenanceSessionSupport;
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
 * Reads slow query statistics of H2 2.x from
 * {@code INFORMATION_SCHEMA.QUERY_STATISTICS}, which H2 fills only after
 * {@code SET QUERY_STATISTICS TRUE}.
 * <p>
 * H2 has one entry for each SQL text. Texts that differ only in literals or
 * comments are added up here. H2 records no start time and no reads.
 * </p>
 */
public class H2SlowQueryReader implements SlowQueryReader {

	private static final String VIEW = "INFORMATION_SCHEMA.QUERY_STATISTICS";

	/** Default of {@code QUERY_STATISTICS_MAX_ENTRIES}, which cannot be read. */
	static final int DEFAULT_MAX_ENTRIES = 100;

	/** Identifier of the entry for all texts whose literals cannot be masked. */
	static final String NOT_MASKABLE = "not-maskable";

	@Override
	public SlowQueryReport read(Connection connection, SlowQueryReadOptions options) throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(options, "options");
		if (options.window() != null) {
			throw new SlowQueryException("The window option is only supported for interval sources (such as SQL Server "
					+ "Query Store), not H2 query statistics, which are cumulative.");
		}
		// These queries are recorded too, so the view is empty only when it is off
		DatabaseIdentity identity = new H2MaintenanceSessionSupport().identify(connection);
		List<StatisticsRow> rows = new ArrayList<>();
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(options.statementTimeoutSeconds());
			try (ResultSet rs = statement.executeQuery("SELECT SQL_STATEMENT, EXECUTION_COUNT, "
					+ "CUMULATIVE_EXECUTION_TIME, MAX_EXECUTION_TIME FROM " + VIEW)) {
				while (rs.next()) {
					rows.add(new StatisticsRow(rs.getString(1), rs.getLong(2), rs.getDouble(3), rs.getDouble(4)));
				}
			}
		}
		if (rows.isEmpty()) {
			throw new SlowQueryException("H2 does not collect query statistics. As an administrator run: "
					+ "SET QUERY_STATISTICS TRUE. H2 forgets the setting and the statistics when the database is closed.");
		}
		return buildReport(identity, connection.getMetaData().getDatabaseProductVersion(), Instant.now(), rows,
				options);
	}

	static SqlLiteralMasker.Result mask(String sql) {
		SqlLiteralMasker.Result result = SqlLiteralMasker.mask(sql, SqlLiteralMasker.Options.H2);
		// A // comment is not removed, and a quote in it would hide where literals begin
		return result.maskable() && result.maskedText().contains("//") ? SqlLiteralMasker.Result.notMaskable() : result;
	}

	/** Builds the report. Package-private for unit testing without a database. */
	static SlowQueryReport buildReport(DatabaseIdentity identity, String version, Instant reportedAt,
			List<StatisticsRow> rows, SlowQueryReadOptions options) {
		Map<String, Entry> entries = new LinkedHashMap<>();
		for (StatisticsRow row : rows) {
			if (!row.sql().contains(VIEW)) {
				SqlLiteralMasker.Result masked = mask(row.sql());
				entries.computeIfAbsent(masked.maskable() ? masked.fingerprint() : NOT_MASKABLE,
						id -> new Entry(id, masked)).add(row);
			}
		}
		List<String> incompleteReasons = new ArrayList<>();
		if (rows.size() >= DEFAULT_MAX_ENTRIES) {
			incompleteReasons.add("H2 keeps a limited number of SQL texts (" + DEFAULT_MAX_ENTRIES + " by default) and has "
					+ rows.size() + ", so others may be missing. Raise the limit with SET QUERY_STATISTICS_MAX_ENTRIES.");
		}
		Entry withheld = entries.get(NOT_MASKABLE);
		if (withheld != null && options.statementText() != StatementTextMode.NONE) {
			incompleteReasons.add(withheld.texts
					+ " SQL text(s) are withheld in one entry, because literals could not be masked with certainty.");
		}
		List<SlowQueryStatement> statements = entries.values().stream()
				.sorted(Comparator.comparingDouble((Entry entry) -> entry.totalMillis).reversed()
						.thenComparing(entry -> entry.id))
				.limit(options.maxStatements()).map(entry -> entry.statement(options.statementText())).toList();
		Map<String, Object> sourceDetails = new LinkedHashMap<>();
		sourceDetails.put("retention", "since QUERY_STATISTICS was switched on or the database was opened");
		return new SlowQueryReport(SlowQueryReport.FORMAT_VERSION, "H2", version, identity, reportedAt,
				SlowQuerySource.H2_QUERY_STATISTICS, sourceDetails, SlowQueryAggregation.CUMULATIVE, null, reportedAt,
				null, incompleteReasons.isEmpty(), incompleteReasons, entries.size() > statements.size(),
				entries.size(), entries.values().stream().mapToDouble(entry -> entry.totalMillis).sum(), null,
				statements);
	}

	/** One row of the view; times are in milliseconds. */
	record StatisticsRow(String sql, long executions, double totalMillis, double maxMillis) {
	}

	/** The texts that are equal without their literals. */
	private static final class Entry {
		private final String id;
		private final SqlLiteralMasker.Result masked;
		private int texts;
		private long executions;
		private double totalMillis;
		private double maxMillis;

		Entry(String id, SqlLiteralMasker.Result masked) {
			this.id = id;
			this.masked = masked;
		}

		void add(StatisticsRow row) {
			texts++;
			executions += row.executions();
			totalMillis += row.totalMillis();
			maxMillis = Math.max(maxMillis, row.maxMillis());
		}

		SlowQueryStatement statement(StatementTextMode mode) {
			StatementTextStatus status = mode == StatementTextMode.NONE ? StatementTextStatus.NOT_REQUESTED
					: masked.maskable() ? StatementTextStatus.SHOWN : StatementTextStatus.NOT_MASKABLE;
			boolean shown = status == StatementTextStatus.SHOWN;
			return new SlowQueryStatement(id, null, null, executions, totalMillis, totalMillis / executions, maxMillis,
					null, null, null, null, null, null, texts, null, null, status, shown ? masked.maskedText() : null,
					shown ? masked.fingerprint() : null);
		}
	}
}
