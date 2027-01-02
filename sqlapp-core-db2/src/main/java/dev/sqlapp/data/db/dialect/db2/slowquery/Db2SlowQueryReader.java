/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.slowquery;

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
 * Reads slow query statistics of Db2 for Linux, UNIX and Windows from the package
 * cache with {@code MON_GET_PKG_CACHE_STMT}, on all members.
 * <p>
 * Statements that differ only in literals or comments have the same
 * {@code STMTID} and are one entry. An entry of the cache counts from its
 * {@code INSERT_TIMESTAMP}: DDL and {@code RUNSTATS} on a table remove the entries
 * that use it, and the next execution starts a new one. Times are counted only
 * while {@code MON_ACT_METRICS} is not {@code NONE}, so the executions with metrics
 * are reported.
 * </p>
 */
public class Db2SlowQueryReader implements SlowQueryReader {

	private static final DateTimeFormatter UTC = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSSSSS");

	private static final String CACHE = "TABLE(MON_GET_PKG_CACHE_STMT(NULL, NULL, NULL, -2)) p";

	/** The package cache is empty when the database is activated, at {@code DB_CONN_TIME}. */
	private static final String DATABASE = "SELECT i.HOST, i.INST_NAME, i.SERVICE_LEVEL, CURRENT SERVER AS DBNAME, "
			+ "(SELECT CREATE_TIME FROM SYSCAT.SCHEMATA WHERE SCHEMANAME = 'SYSIBM') AS CREATED, "
			+ "(SELECT " + utc("MIN(DB_CONN_TIME)") + " FROM TABLE(MON_GET_DATABASE(-2)) d) AS STARTED, "
			+ utc("CURRENT TIMESTAMP") + " AS REPORTED "
			+ "FROM (SELECT (SELECT HOST_NAME FROM SYSIBMADM.ENV_SYS_INFO) AS HOST, INST_NAME, SERVICE_LEVEL "
			+ "FROM SYSIBMADM.ENV_INST_INFO) i";

	private static final String UNMETERED = "SELECT COALESCE(SUM(p.NUM_COORD_EXEC), 0) FROM " + CACHE;

	private static String utc(String timestamp) {
		return "VARCHAR_FORMAT(" + timestamp + " - CURRENT TIMEZONE, 'YYYY-MM-DD HH24:MI:SS.FF6')";
	}

	/** One scan of the cache; the text is the one of the entry with the highest time. */
	static String statementsSql(boolean text, int maxStatements) {
		String reads = "POOL_DATA_L_READS + POOL_TEMP_DATA_L_READS + POOL_INDEX_L_READS + POOL_TEMP_INDEX_L_READS "
				+ "+ POOL_XDA_L_READS + POOL_TEMP_XDA_L_READS + POOL_COL_L_READS + POOL_TEMP_COL_L_READS";
		return "WITH s AS (SELECT COALESCE(NULLIF(VARCHAR(p.STMTID), '0'), HEX(p.EXECUTABLE_ID)) AS ID, "
				+ "p.EXECUTABLE_ID, p.MEMBER, p.NUM_COORD_EXEC, p.NUM_COORD_EXEC_WITH_METRICS, p.COORD_STMT_EXEC_TIME, "
				+ "p.MAX_COORD_STMT_EXEC_TIME, p.TOTAL_CPU_TIME, " + reads + " AS READS, p.INSERT_TIMESTAMP"
				+ (text ? ", p.STMT_TEXT" : "") + " FROM " + CACHE + "), "
				+ "g AS (SELECT s.*, SUM(NUM_COORD_EXEC_WITH_METRICS) OVER (PARTITION BY ID) AS EXECUTIONS, "
				+ "SUM(COORD_STMT_EXEC_TIME) OVER (PARTITION BY ID) AS ELAPSED, "
				+ "MAX(MAX_COORD_STMT_EXEC_TIME) OVER (PARTITION BY ID) AS MAX_ELAPSED, "
				+ "SUM(TOTAL_CPU_TIME) OVER (PARTITION BY ID) AS CPU, SUM(READS) OVER (PARTITION BY ID) AS ALL_READS, "
				+ "MIN(INSERT_TIMESTAMP) OVER (PARTITION BY ID) AS SINCE, "
				+ "SUM(NUM_COORD_EXEC - NUM_COORD_EXEC_WITH_METRICS) OVER () AS UNMETERED, "
				+ "ROW_NUMBER() OVER (PARTITION BY ID ORDER BY COORD_STMT_EXEC_TIME DESC, EXECUTABLE_ID, MEMBER) AS RN "
				+ "FROM s) SELECT ID, EXECUTIONS, ELAPSED, MAX_ELAPSED, CPU, ALL_READS, " + utc("SINCE")
				+ " AS SINCE, UNMETERED, COUNT(*) OVER () AS CNT, " + (text ? "STMT_TEXT" : "CAST(NULL AS VARCHAR(1))")
				+ " AS TEXT FROM g WHERE RN = 1 AND EXECUTIONS > 0 ORDER BY ELAPSED DESC, EXECUTIONS DESC, ID "
				+ "FETCH FIRST " + maxStatements + " ROWS ONLY";
	}

	@Override
	public SlowQueryReport read(Connection connection, SlowQueryReadOptions options) throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(options, "options");
		if (options.window() != null) {
			throw new SlowQueryException("The window option is only supported for interval sources (such as SQL Server "
					+ "Query Store), not the Db2 package cache, which holds cumulative statistics.");
		}
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(options.statementTimeoutSeconds());
			List<CacheRow> rows = new ArrayList<>();
			try (ResultSet rs = statement.executeQuery(
					statementsSql(options.statementText() != StatementTextMode.NONE, options.maxStatements()))) {
				while (rs.next()) {
					rows.add(new CacheRow(rs.getString("ID"), rs.getString("TEXT"), rs.getLong("EXECUTIONS"),
							rs.getLong("ELAPSED"), rs.getLong("MAX_ELAPSED"), rs.getLong("CPU"),
							rs.getLong("ALL_READS"), instant(rs.getString("SINCE")), rs.getInt("CNT"),
							rs.getLong("UNMETERED")));
				}
			}
			if (rows.isEmpty()) {
				try (ResultSet rs = statement.executeQuery(UNMETERED)) {
					rs.next();
					if (rs.getLong(1) > 0) {
						throw new SlowQueryException("Db2 does not measure statements: none in the package cache has "
								+ "metrics. Run: UPDATE DB CFG USING MON_ACT_METRICS BASE");
					}
				}
			}
			try (ResultSet rs = statement.executeQuery(DATABASE)) {
				rs.next();
				Database database = new Database(
						new DatabaseIdentity("db2:" + rs.getString("HOST") + ":" + rs.getString("INST_NAME"),
								rs.getString("CREATED"), rs.getString("DBNAME").strip()),
						version(rs.getString("SERVICE_LEVEL")), instant(rs.getString("STARTED")));
				return buildReport(database, instant(rs.getString("REPORTED")), rows, options);
			}
		} catch (SQLException e) {
			if ("42501".equals(e.getSQLState())) {
				throw new SlowQueryException("Missing privilege to read the package cache. "
						+ "Run: GRANT EXECUTE ON FUNCTION SYSPROC.MON_GET_PKG_CACHE_STMT TO USER <user>; and "
						+ "GRANT EXECUTE ON FUNCTION SYSPROC.MON_GET_DATABASE TO USER <user>; "
						+ "or grant the database authority SQLADM.", e);
			}
			throw e;
		}
	}

	/** Parses a UTC time formatted by the server, independent of the time zone of the JVM. */
	static Instant instant(String utc) {
		return utc == null ? null : LocalDateTime.parse(utc, UTC).toInstant(ZoneOffset.UTC);
	}

	/** {@code DB2 v11.5.8.0} without the product, so that it starts with the major version. */
	static String version(String serviceLevel) {
		return serviceLevel == null ? null : serviceLevel.strip().replaceFirst("(?i)^DB2\\s+v", "");
	}

	/** Builds the report. Package-private for unit testing without a database. */
	static SlowQueryReport buildReport(Database database, Instant reportedAt, List<CacheRow> rows,
			SlowQueryReadOptions options) {
		List<String> incompleteReasons = new ArrayList<>();
		long unmetered = rows.isEmpty() ? 0 : rows.getFirst().unmetered();
		if (unmetered > 0) {
			incompleteReasons.add(unmetered + " execution(s) in the package cache were not measured, because "
					+ "MON_ACT_METRICS was NONE when they ran.");
		}
		List<SlowQueryStatement> statements = new ArrayList<>(rows.size());
		int discarded = 0;
		int notMaskable = 0;
		for (CacheRow row : rows) {
			StatementTextStatus textStatus = StatementTextStatus.NOT_REQUESTED;
			SqlLiteralMasker.Result masked = SqlLiteralMasker.Result.notMaskable();
			if (options.statementText() != StatementTextMode.NONE) {
				if (row.text() == null) {
					textStatus = StatementTextStatus.DISCARDED;
					discarded++;
				} else {
					masked = SqlLiteralMasker.mask(row.text(), SqlLiteralMasker.Options.DB2);
					textStatus = masked.maskable() ? StatementTextStatus.SHOWN : StatementTextStatus.NOT_MASKABLE;
					notMaskable += masked.maskable() ? 0 : 1;
				}
			}
			double cpuMs = row.cpuMicros() / 1000.0;
			statements.add(new SlowQueryStatement(row.id(), null, null, row.executions(), row.elapsedMillis(),
					(double) row.elapsedMillis() / row.executions(), (double) row.maxMillis(), cpuMs,
					cpuMs / row.executions(), row.logicalReads(), (double) row.logicalReads() / row.executions(), null,
					null, null, null, row.since(), textStatus, masked.maskedText(), masked.fingerprint()));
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
		sourceDetails.put("retention", "statements still in the package cache");
		// No total: the time of a statement in a routine is also part of its caller.
		// No page size: it depends on the table space
		return new SlowQueryReport(SlowQueryReport.FORMAT_VERSION, "DB2", database.version(), database.identity(),
				reportedAt, SlowQuerySource.DB2_PACKAGE_CACHE, sourceDetails, SlowQueryAggregation.CUMULATIVE,
				database.started(), reportedAt, null, incompleteReasons.isEmpty(), incompleteReasons,
				count > statements.size(), count, null, null, statements);
	}

	record Database(DatabaseIdentity identity, String version, Instant started) {
	}

	/**
	 * @param since     oldest insertion of an entry of the statement
	 * @param unmetered executions of all statements without metrics
	 */
	record CacheRow(String id, String text, long executions, long elapsedMillis, long maxMillis, long cpuMicros,
			long logicalReads, Instant since, int statementCount, long unmetered) {
	}
}
