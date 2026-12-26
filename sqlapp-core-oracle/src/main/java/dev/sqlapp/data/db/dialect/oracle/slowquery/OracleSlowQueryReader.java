/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.slowquery;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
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
 * Reads slow query statistics of Oracle Database 12c and later from the cursors in
 * the shared pool. No view that needs the Diagnostics Pack, such as
 * {@code DBA_HIST_*} or {@code V$ACTIVE_SESSION_HISTORY}, is read.
 * <p>
 * Only {@code V$SQL} has the parsing schema and the time from which each child
 * cursor counts: a cursor that is invalidated by DDL or new optimizer statistics
 * counts from zero again, and only {@code LAST_LOAD_TIME} of the child shows it.
 * {@code V$SQLSTATS} can keep the statistics of cursors that already left, so its
 * other statements are added, without a start time and mostly without a schema.
 * </p>
 */
public class OracleSlowQueryReader implements SlowQueryReader {

	/** The user cannot see the view, or may not read it. */
	private static final Set<Integer> PERMISSION_ERRORS = Set.of(942, 1031, 41900);

	private static final String THIS_CONTAINER = "IN (0, TO_NUMBER(SYS_CONTEXT('USERENV', 'CON_ID')))";

	private static final String DATABASE = "SELECT d.DBID, d.DB_UNIQUE_NAME, d.CON_DBID, "
			+ "SYS_CONTEXT('USERENV', 'CON_NAME') AS container, i.INSTANCE_NUMBER, i.INSTANCE_NAME, i.VERSION, "
			+ "i.PARALLEL, " + seconds("i.STARTUP_TIME") + " AS started, "
			+ "(SELECT p.VALUE FROM V$PARAMETER p WHERE p.NAME = 'db_block_size') AS block_size "
			+ "FROM V$DATABASE d CROSS JOIN V$INSTANCE i";

	private static final String CLOCK = "SELECT " + seconds("CAST(SYS_EXTRACT_UTC(SYSTIMESTAMP) AS DATE)")
			+ " AS utc_now, " + seconds("SYSDATE") + " AS local_now FROM DUAL";

	private static String seconds(String date) {
		return "ROUND((" + date + " - DATE '1970-01-01') * 86400)";
	}

	/** 23ai adds the user of the last execution. */
	private static final String HAS_LAST_USER = "SELECT COUNT(*) FROM ALL_TAB_COLUMNS WHERE OWNER = 'SYS' "
			+ "AND TABLE_NAME = 'V_$SQLSTATS' AND COLUMN_NAME = 'LAST_EXEC_USER_ID'";

	/**
	 * One query for all statements. Texts that differ in literals only have the same
	 * signature; it is zero for PL/SQL and {@code INSERT ... VALUES}, among others,
	 * which are kept by {@code SQL_ID}.
	 *
	 * @param lastUser whether {@code V$SQLSTATS} has the user of the last execution.
	 *                 Its value 0 is no evidence for {@code SYS}: statements of other
	 *                 users have it too
	 */
	static String statementsSql(boolean text, boolean lastUser) {
		String counters = "s.EXECUTIONS, s.ELAPSED_TIME, s.CPU_TIME, s.BUFFER_GETS, s.PLAN_HASH_VALUE, ";
		String cursors = "SELECT s.SQL_ID, s.FORCE_MATCHING_SIGNATURE AS signature, s.PARSING_SCHEMA_NAME AS owner, "
				+ counters + "s.LAST_LOAD_TIME, 0 AS gone FROM V$SQL s WHERE s.CON_ID " + THIS_CONTAINER;
		String gone = "SELECT s.SQL_ID, s.FORCE_MATCHING_SIGNATURE, " + (lastUser
				? "(SELECT u.USERNAME FROM ALL_USERS u WHERE u.USER_ID = NULLIF(s.LAST_EXEC_USER_ID, 0)), "
				: "NULL, ") + counters + "NULL, 1 FROM V$SQLSTATS s WHERE s.CON_ID " + THIS_CONTAINER
				+ " AND NOT EXISTS (SELECT 1 FROM cursors c WHERE c.SQL_ID = s.SQL_ID)";
		String id = "CASE WHEN a.signature = 0 THEN a.SQL_ID ELSE TO_CHAR(a.signature) END";
		return "WITH cursors AS (" + cursors + "), everything AS (SELECT * FROM cursors UNION ALL " + gone + ") "
				+ "SELECT g.*, " + (text ? "t.SQL_FULLTEXT" : "NULL") + " AS text FROM (SELECT x.*, COUNT(*) OVER () AS cnt, "
				+ "COUNT(CASE WHEN x.owners = 0 THEN 1 END) OVER () AS unknown_owners, "
				+ "ROW_NUMBER() OVER (ORDER BY elapsed DESC, executions DESC, id) AS rn FROM (SELECT " + id
				+ " AS id, SUM(a.EXECUTIONS) AS executions, SUM(a.ELAPSED_TIME) AS elapsed, SUM(a.CPU_TIME) AS cpu, "
				+ "SUM(a.BUFFER_GETS) AS gets, COUNT(DISTINCT a.SQL_ID) AS texts, "
				+ "COUNT(DISTINCT a.PLAN_HASH_VALUE) AS plans, "
				+ "MAX(a.SQL_ID) KEEP (DENSE_RANK LAST ORDER BY a.ELAPSED_TIME, a.SQL_ID) AS sql_id, "
				+ "COUNT(DISTINCT a.owner) AS owners, MIN(a.owner) AS first_owner, MAX(a.owner) AS last_owner, "
				+ "CASE WHEN MAX(a.gone) = 0 THEN "
				+ seconds("TO_DATE(MIN(a.LAST_LOAD_TIME), 'YYYY-MM-DD/HH24:MI:SS')") + " END AS since "
				+ "FROM everything a WHERE a.EXECUTIONS > 0 "
				+ "AND NOT EXISTS (SELECT 1 FROM ALL_USERS u WHERE u.USERNAME = a.owner "
				+ "AND u.ORACLE_MAINTAINED = 'Y') GROUP BY " + id + ") x) g"
				+ (text ? " LEFT JOIN V$SQLSTATS t ON t.SQL_ID = g.sql_id AND t.CON_ID " + THIS_CONTAINER : "")
				+ " WHERE g.rn <= ? ORDER BY g.rn";
	}

	@Override
	public SlowQueryReport read(Connection connection, SlowQueryReadOptions options) throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(options, "options");
		if (options.window() != null) {
			throw new SlowQueryException("The window option is only supported for interval sources (such as SQL Server "
					+ "Query Store), not the Oracle shared pool, which holds cumulative statistics.");
		}
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(options.statementTimeoutSeconds());
			Database database = readDatabase(statement);
			boolean lastUser;
			try (ResultSet rs = statement.executeQuery(HAS_LAST_USER)) {
				rs.next();
				lastUser = rs.getInt(1) > 0;
			}
			List<CursorRow> rows = readRows(connection, lastUser, options);
			try (ResultSet rs = statement.executeQuery(CLOCK)) {
				rs.next();
				long now = rs.getLong("utc_now");
				// The views have the local time of the server
				long offset = Math.round((now - rs.getLong("local_now")) / 60d) * 60;
				return buildReport(database, Instant.ofEpochSecond(now), offset, rows, options);
			}
		} catch (SQLException e) {
			if (PERMISSION_ERRORS.contains(e.getErrorCode())) {
				throw new SlowQueryException("Missing privilege to read the statement statistics. "
						+ "Run: GRANT SELECT_CATALOG_ROLE TO <user>; or grant SELECT on V_$SQL, V_$SQLSTATS, "
						+ "V_$DATABASE, V_$INSTANCE and V_$PARAMETER of SYS.", e);
			}
			throw e;
		}
	}

	private static Database readDatabase(Statement statement) throws SQLException {
		try (ResultSet rs = statement.executeQuery(DATABASE)) {
			rs.next();
			// Data Guard copies share the DBID, and every instance has its own shared pool
			DatabaseIdentity identity = new DatabaseIdentity("oracle:" + rs.getString("DBID") + ":"
					+ rs.getString("DB_UNIQUE_NAME") + ":" + rs.getInt("INSTANCE_NUMBER"), rs.getString("CON_DBID"),
					rs.getString("container"));
			return new Database(identity, rs.getString("VERSION"), rs.getString("INSTANCE_NAME"),
					"YES".equals(rs.getString("PARALLEL")), rs.getLong("started"), rs.getInt("block_size"));
		}
	}

	private static List<CursorRow> readRows(Connection connection, boolean lastUser, SlowQueryReadOptions options)
			throws SQLException {
		List<CursorRow> rows = new ArrayList<>();
		try (PreparedStatement ps = connection
				.prepareStatement(statementsSql(options.statementText() != StatementTextMode.NONE, lastUser))) {
			ps.setQueryTimeout(options.statementTimeoutSeconds());
			ps.setInt(1, options.maxStatements());
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					long since = rs.getLong("since");
					Long knownSince = rs.wasNull() ? null : since;
					rows.add(new CursorRow(rs.getString("id"), rs.getString("sql_id"), rs.getString("text"),
							rs.getLong("executions"), rs.getLong("elapsed"), rs.getLong("cpu"), rs.getLong("gets"),
							rs.getInt("texts"), rs.getInt("plans"), knownSince,
							schema(rs.getInt("owners"), rs.getString("first_owner"), rs.getString("last_owner")),
							rs.getInt("cnt"), rs.getInt("unknown_owners")));
				}
			}
		}
		return rows;
	}

	/** The same text can be parsed in several schemas. */
	static String schema(int owners, String first, String last) {
		return owners < 2 ? first : first + ", " + last + (owners > 2 ? " and " + (owners - 2) + " more" : "");
	}

	/** Builds the report. Package-private for unit testing without a database. */
	static SlowQueryReport buildReport(Database database, Instant reportedAt, long offset, List<CursorRow> rows,
			SlowQueryReadOptions options) {
		List<String> incompleteReasons = new ArrayList<>();
		if (database.cluster()) {
			incompleteReasons.add("The database is a cluster (RAC). Only the statements of instance "
					+ database.instance() + " are included.");
		}
		List<SlowQueryStatement> statements = new ArrayList<>(rows.size());
		int discarded = 0;
		int notMaskable = 0;
		for (CursorRow row : rows) {
			StatementTextStatus textStatus = StatementTextStatus.NOT_REQUESTED;
			SqlLiteralMasker.Result masked = SqlLiteralMasker.Result.notMaskable();
			if (options.statementText() != StatementTextMode.NONE) {
				if (row.text() == null) {
					// The cursor left the shared pool while the report was read
					textStatus = StatementTextStatus.DISCARDED;
					discarded++;
				} else {
					masked = SqlLiteralMasker.mask(row.text(), SqlLiteralMasker.Options.ORACLE);
					textStatus = masked.maskable() ? StatementTextStatus.SHOWN : StatementTextStatus.NOT_MASKABLE;
					notMaskable += masked.maskable() ? 0 : 1;
				}
			}
			double totalMs = row.elapsedMicros() / 1000.0;
			double cpuMs = row.cpuMicros() / 1000.0;
			statements.add(new SlowQueryStatement(row.id(), null, null, row.executions(), totalMs,
					totalMs / row.executions(), null, cpuMs, cpuMs / row.executions(), row.bufferGets(),
					(double) row.bufferGets() / row.executions(), null, null, row.texts(), row.plans(),
					row.since() == null ? null : Instant.ofEpochSecond(row.since() + offset), textStatus, masked.maskedText(), masked.fingerprint(),
					row.sqlId(), row.schema()));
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
		sourceDetails.put("instance", database.instance());
		sourceDetails.put("retention", "statements still in V$SQL or V$SQLSTATS");
		if (!rows.isEmpty() && rows.getFirst().unknownSchemas() > 0) {
			sourceDetails.put("statementsWithUnknownSchema",
					rows.getFirst().unknownSchemas() + " (can include statements of SYS)");
		}
		// No total: the time of a statement in PL/SQL is also part of its caller, and
		// the two cannot be separated for an anonymous block
		return new SlowQueryReport(SlowQueryReport.FORMAT_VERSION, "Oracle", database.version(), database.identity(),
				reportedAt, SlowQuerySource.V_SQL, sourceDetails, SlowQueryAggregation.CUMULATIVE,
				Instant.ofEpochSecond(database.started() + offset), reportedAt, database.blockSize(),
				incompleteReasons.isEmpty(), incompleteReasons, count > statements.size(), count, null, null, statements);
	}

	/** @param started start of the instance in seconds of the local time of the server */
	record Database(DatabaseIdentity identity, String version, String instance, boolean cluster, long started,
			int blockSize) {
	}

	/**
	 * @param since oldest load of a child cursor in seconds of the local time of the
	 *              server, or {@code null} when a cursor already left
	 */
	record CursorRow(String id, String sqlId, String text, long executions, long elapsedMicros, long cpuMicros,
			long bufferGets, int texts, int plans, Long since, String schema, int statementCount, int unknownSchemas) {
	}
}
