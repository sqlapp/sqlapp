/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.slowquery;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
 * Reads slow query statistics of SAP HANA from {@code M_SQL_PLAN_CACHE}, on all
 * hosts.
 * <p>
 * The entries of one {@code STATEMENT_HASH}, for example of several users, are one
 * statement. Statements that differ in literals have different hashes. DDL makes HANA
 * prepare a statement again and keeps its counters; only an entry that was prepared
 * once therefore shows when its counters started.
 * </p>
 */
public class SapHanaSlowQueryReader implements SlowQueryReader {

	private static final DateTimeFormatter UTC = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSSSSS");

	/** The time zone of the server can differ from UTC. */
	private static String utc(String timestamp) {
		return "TO_VARCHAR(ADD_SECONDS(" + timestamp + ", SECONDS_BETWEEN(CURRENT_TIMESTAMP, CURRENT_UTCTIMESTAMP)), "
				+ "'YYYY-MM-DD HH24:MI:SS.FF6')";
	}

	private static final String DATABASE = "SELECT d.SYSTEM_ID, d.HOST, d.DATABASE_NAME, d.VERSION, "
			+ utc("d.START_TIME") + " AS STARTED, " + utc("CURRENT_TIMESTAMP") + " AS REPORTED, "
			+ "(SELECT TO_VARCHAR(CREATE_TIME) FROM SYS.SCHEMAS WHERE SCHEMA_NAME = 'SYS') AS CREATED, "
			+ "(SELECT COUNT(*) FROM SYS.EFFECTIVE_PRIVILEGES WHERE USER_NAME = CURRENT_USER "
			+ "AND PRIVILEGE = 'CATALOG READ') AS ALL_USERS, "
			+ "(SELECT COUNT(*) FROM SYS.VIEW_COLUMNS WHERE SCHEMA_NAME = 'SYS' AND VIEW_NAME = 'M_SQL_PLAN_CACHE' "
			+ "AND COLUMN_NAME = 'TOTAL_EXECUTION_CPU_TIME') AS HAS_CPU, "
			+ "(SELECT COUNT(*) FROM SYS.M_SQL_PLAN_CACHE_OVERVIEW WHERE STATISTICS_COLLECTION_ENABLED = 'FALSE') "
			+ "AS DISABLED FROM SYS.M_DATABASE d";

	/** One scan of the cache; the text is the one of the entry with the highest time. */
	static String statementsSql(boolean text, boolean cpu, int maxStatements) {
		return "SELECT TOP " + maxStatements + " ID, EXECUTIONS, ELAPSED, MAX_ELAPSED, CPU, "
				+ "CASE WHEN PREPARATIONS = 1 THEN " + utc("SINCE") + " END AS SINCE, "
				+ "CASE WHEN FIRST_SCHEMA = LAST_SCHEMA THEN FIRST_SCHEMA END AS DEFAULT_SCHEMA, "
				+ "COUNT(*) OVER () AS CNT, " + (text ? "STATEMENT_STRING" : "NULL") + " AS TEXT FROM (SELECT "
				+ "c.STATEMENT_HASH AS ID, " + (text ? "c.STATEMENT_STRING, " : "")
				+ "SUM(c.EXECUTION_COUNT) OVER (PARTITION BY c.STATEMENT_HASH) AS EXECUTIONS, "
				+ "SUM(c.TOTAL_EXECUTION_TIME) OVER (PARTITION BY c.STATEMENT_HASH) AS ELAPSED, "
				+ "MAX(c.MAX_EXECUTION_TIME) OVER (PARTITION BY c.STATEMENT_HASH) AS MAX_ELAPSED, "
				+ (cpu ? "SUM(c.TOTAL_EXECUTION_CPU_TIME) OVER (PARTITION BY c.STATEMENT_HASH)" : "0") + " AS CPU, "
				+ "MAX(c.PREPARATION_COUNT) OVER (PARTITION BY c.STATEMENT_HASH) AS PREPARATIONS, "
				+ "MIN(c.LAST_PREPARATION_TIMESTAMP) OVER (PARTITION BY c.STATEMENT_HASH) AS SINCE, "
				+ "MIN(c.SCHEMA_NAME) OVER (PARTITION BY c.STATEMENT_HASH) AS FIRST_SCHEMA, "
				+ "MAX(c.SCHEMA_NAME) OVER (PARTITION BY c.STATEMENT_HASH) AS LAST_SCHEMA, "
				+ "ROW_NUMBER() OVER (PARTITION BY c.STATEMENT_HASH ORDER BY c.TOTAL_EXECUTION_TIME DESC, c.PLAN_ID) "
				+ "AS RN FROM SYS.M_SQL_PLAN_CACHE c "
				+ "WHERE c.USER_NAME <> 'SYS' AND LEFT(c.USER_NAME, 5) <> '_SYS_') "
				+ "WHERE RN = 1 AND EXECUTIONS > 0 ORDER BY ELAPSED DESC, EXECUTIONS DESC, ID";
	}

	@Override
	public SlowQueryReport read(Connection connection, SlowQueryReadOptions options) throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(options, "options");
		if (options.window() != null) {
			throw new SlowQueryException("The window option is only supported for interval sources (such as SQL Server "
					+ "Query Store), not the SAP HANA plan cache, which holds cumulative statistics.");
		}
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(options.statementTimeoutSeconds());
			Database database;
			boolean cpu;
			Instant reportedAt;
			try (ResultSet rs = statement.executeQuery(DATABASE)) {
				rs.next();
				if (rs.getInt("DISABLED") > 0) {
					throw new SlowQueryException("SAP HANA does not collect plan cache statistics. Run: "
							+ "ALTER SYSTEM ALTER CONFIGURATION ('indexserver.ini', 'DATABASE') "
							+ "SET ('sql', 'plan_cache_statistics_enabled') = 'true' WITH RECONFIGURE");
				}
				database = new Database(
						new DatabaseIdentity("hana:" + rs.getString("SYSTEM_ID") + ":" + rs.getString("HOST"),
								rs.getString("CREATED"), rs.getString("DATABASE_NAME")),
						rs.getString("VERSION"), instant(rs.getString("STARTED")), rs.getInt("ALL_USERS") > 0);
				cpu = rs.getInt("HAS_CPU") > 0;
				reportedAt = instant(rs.getString("REPORTED"));
			}
			List<PlanRow> rows = new ArrayList<>();
			try (ResultSet rs = statement.executeQuery(
					statementsSql(options.statementText() != StatementTextMode.NONE, cpu, options.maxStatements()))) {
				while (rs.next()) {
					rows.add(new PlanRow(rs.getString("ID"), rs.getString("TEXT"), rs.getLong("EXECUTIONS"),
							rs.getLong("ELAPSED"), rs.getLong("MAX_ELAPSED"), rs.getLong("CPU"),
							instant(rs.getString("SINCE")), rs.getString("DEFAULT_SCHEMA"), rs.getInt("CNT")));
				}
			}
			return buildReport(database, reportedAt, rows, options);
		}
	}

	/** Parses a UTC time formatted by the server, independent of the time zone of the JVM. */
	static Instant instant(String utc) {
		return utc == null ? null : LocalDateTime.parse(utc, UTC).toInstant(ZoneOffset.UTC);
	}

	/** Builds the report. Package-private for unit testing without a database. */
	static SlowQueryReport buildReport(Database database, Instant reportedAt, List<PlanRow> rows,
			SlowQueryReadOptions options) {
		List<String> incompleteReasons = new ArrayList<>();
		if (!database.allUsers()) {
			incompleteReasons.add("The user lacks CATALOG READ, so only its own statements are included. "
					+ "Run: GRANT CATALOG READ TO <user>");
		}
		List<SlowQueryStatement> statements = new ArrayList<>(rows.size());
		int discarded = 0;
		int notMaskable = 0;
		for (PlanRow row : rows) {
			StatementTextStatus textStatus = StatementTextStatus.NOT_REQUESTED;
			SqlLiteralMasker.Result masked = SqlLiteralMasker.Result.notMaskable();
			if (options.statementText() != StatementTextMode.NONE) {
				if (row.text() == null) {
					textStatus = StatementTextStatus.DISCARDED;
					discarded++;
				} else {
					masked = SqlLiteralMasker.mask(row.text(), SqlLiteralMasker.Options.SAP_HANA);
					textStatus = masked.maskable() ? StatementTextStatus.SHOWN : StatementTextStatus.NOT_MASKABLE;
					notMaskable += masked.maskable() ? 0 : 1;
				}
			}
			double totalMs = row.elapsedMicros() / 1000.0;
			// Zero when resource tracking is off
			Double cpuMs = row.cpuMicros() > 0 ? row.cpuMicros() / 1000.0 : null;
			statements.add(new SlowQueryStatement(row.id(), null, null, row.executions(), totalMs,
					totalMs / row.executions(), row.maxMicros() / 1000.0, cpuMs,
					cpuMs == null ? null : Double.valueOf(cpuMs / row.executions()), null, null, null, null, null, null,
					row.since(), textStatus, masked.maskedText(), masked.fingerprint(), null, row.schema()));
		}
		if (discarded > 0) {
			incompleteReasons.add(discarded + " statement(s) had SQL text discarded by the server.");
		}
		if (notMaskable > 0) {
			incompleteReasons.add(notMaskable
					+ " statement(s) had SQL text withheld because literals could not be masked with certainty.");
		}
		int count = rows.isEmpty() ? 0 : rows.getFirst().statementCount();
		Map<String, Object> sourceDetails = new LinkedHashMap<>();
		sourceDetails.put("retention", "statements still in the SQL plan cache");
		// No total: the time of a statement in a procedure is also part of its caller
		return new SlowQueryReport(SlowQueryReport.FORMAT_VERSION, "SAP HANA", database.version(), database.identity(),
				reportedAt, SlowQuerySource.M_SQL_PLAN_CACHE, sourceDetails, SlowQueryAggregation.CUMULATIVE,
				database.started(), reportedAt, null, incompleteReasons.isEmpty(), incompleteReasons,
				count > statements.size(), count, null, null, statements);
	}

	/** @param allUsers whether the user sees the statements of other users */
	record Database(DatabaseIdentity identity, String version, Instant started, boolean allUsers) {
	}

	/**
	 * @param since  start of the counters, or {@code null} when it is not known
	 * @param schema default schema, or {@code null} when the users had different ones
	 */
	record PlanRow(String id, String text, long executions, long elapsedMicros, long maxMicros, long cpuMicros,
			Instant since, String schema, int statementCount) {
	}
}
