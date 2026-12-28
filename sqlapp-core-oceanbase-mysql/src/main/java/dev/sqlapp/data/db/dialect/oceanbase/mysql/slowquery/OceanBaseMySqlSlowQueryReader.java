/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.slowquery;

import java.sql.Connection;
import java.sql.PreparedStatement;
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
 * Reads slow query statistics of OceanBase 4.2+ MySQL-mode tenants from
 * {@code oceanbase.GV$OB_SQL_AUDIT}, grouped by {@code SQL_ID} for the current
 * database.
 * <p>
 * {@code GV$OB_SQL_AUDIT} is a bounded in-memory ring buffer that evicts older
 * records as new queries execute, so reports are marked incomplete with that
 * reason. SQL text is masked before inclusion, and is omitted from the query
 * when {@link StatementTextMode#NONE} is requested.
 */
public class OceanBaseMySqlSlowQueryReader implements SlowQueryReader {
	/** Access denied to a database, table, column or operation. */
	private static final Set<Integer> PERMISSION_ERRORS = Set.of(1044, 1142, 1143, 1227);

	private static final String SETTINGS = "SELECT DATABASE(), @@version_comment";

	/** Creates the reader. */
	public OceanBaseMySqlSlowQueryReader() {
	}

	@Override
	public SlowQueryReport read(final Connection connection, final SlowQueryReadOptions options) throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(options, "options");
		if (options.window() != null) {
			throw new SlowQueryException("The window option is only supported for interval sources (such as SQL Server "
					+ "Query Store), not OceanBase GV$OB_SQL_AUDIT ring-buffer statistics.");
		}
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(options.statementTimeoutSeconds());
			final Settings settings = readSettings(statement);
			final List<AuditRow> rows = readRows(connection, settings.schema(), options);
			final Instant reportedAt = readNow(statement);
			return buildReport(settings, reportedAt, rows, options);
		} catch (final SQLException e) {
			if (PERMISSION_ERRORS.contains(e.getErrorCode())) {
				throw new SlowQueryException("Missing privilege to read oceanbase.GV$OB_SQL_AUDIT. "
						+ "Grant SELECT on oceanbase.GV$OB_SQL_AUDIT (or the oceanbase database) to the user.", e);
			}
			throw e;
		}
	}

	private static Settings readSettings(final Statement statement) throws SQLException {
		final Settings settings;
		try (ResultSet rs = statement.executeQuery(SETTINGS)) {
			rs.next();
			final String schema = rs.getString(1);
			if (schema == null || schema.isBlank()) {
				throw new SlowQueryException("No database is selected. Add the database name to the JDBC URL.");
			}
			settings = new Settings(schema, null, null, rs.getString(2));
		}
		// enable_sql_audit is an OceanBase parameter (not a MySQL system variable).
		try (ResultSet rs = statement.executeQuery("SHOW PARAMETERS LIKE 'enable_sql_audit'")) {
			if (rs.next()) {
				final String enabled = rs.getString("value");
				if (enabled != null && ("false".equalsIgnoreCase(enabled.trim()) || "0".equals(enabled.trim()))) {
					throw new SlowQueryException("OceanBase SQL audit is off (enable_sql_audit=" + enabled
							+ "), so GV$OB_SQL_AUDIT collects no statement statistics. Enable it with: "
							+ "ALTER SYSTEM SET enable_sql_audit = true;");
				}
			}
		} catch (final SQLException e) {
			if (!PERMISSION_ERRORS.contains(e.getErrorCode())) {
				throw e;
			}
		}
		return settings;
	}

	private static Instant readNow(final Statement statement) throws SQLException {
		try (ResultSet rs = statement.executeQuery("SELECT UNIX_TIMESTAMP(NOW(6))")) {
			rs.next();
			final var epochSeconds = rs.getBigDecimal(1);
			if (epochSeconds == null) {
				return Instant.now();
			}
			return Instant.ofEpochSecond(epochSeconds.longValue(),
					epochSeconds.remainder(java.math.BigDecimal.ONE).movePointRight(9).longValue());
		}
	}

	static String statementsSql(final boolean text) {
		return "SELECT SQL_ID, " + (text ? "MAX(QUERY_SQL)" : "NULL")
				+ ", COUNT(*), SUM(ELAPSED_TIME) / 1000.0, MAX(ELAPSED_TIME) / 1000.0, "
				+ "SUM(EXECUTE_TIME) / 1000.0, SUM(CASE WHEN RET_CODE <> 0 THEN 1 ELSE 0 END), "
				+ "MIN(REQUEST_TIME), MAX(REQUEST_TIME) "
				+ "FROM oceanbase.GV$OB_SQL_AUDIT "
				+ "WHERE DB_NAME = ? AND IS_INNER_SQL = 0 AND SQL_ID IS NOT NULL AND SQL_ID <> '' "
				+ "GROUP BY SQL_ID";
	}

	private static List<AuditRow> readRows(final Connection connection, final String schema,
			final SlowQueryReadOptions options) throws SQLException {
		final List<AuditRow> rows = new ArrayList<>();
		try (PreparedStatement ps = connection
				.prepareStatement(statementsSql(options.statementText() != StatementTextMode.NONE))) {
			ps.setQueryTimeout(options.statementTimeoutSeconds());
			ps.setString(1, schema);
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					final double execMs = rs.getDouble(6);
					final Double executeTimeMs = rs.wasNull() ? null : execMs;
					final long minReqMicros = rs.getLong(8);
					final Instant firstSeen = rs.wasNull() || minReqMicros <= 0 ? null : microsToInstant(minReqMicros);
					rows.add(new AuditRow(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getDouble(4),
							rs.getDouble(5), executeTimeMs, rs.getLong(7), firstSeen));
				}
			}
		}
		return rows;
	}

	static SlowQueryReport buildReport(final Settings settings, final Instant reportedAt, final List<AuditRow> rows,
			final SlowQueryReadOptions options) {
		final List<String> incompleteReasons = new ArrayList<>();
		incompleteReasons.add("oceanbase.GV$OB_SQL_AUDIT is a bounded in-memory ring buffer; "
				+ "older statement executions may have been evicted before this report was collected.");
		final List<SlowQueryStatement> statements = new ArrayList<>(rows.size());
		double totalMeasuredTimeMs = 0.0;
		int notMaskable = 0;
		Instant earliest = null;
		for (final AuditRow row : rows) {
			if (row.executions() <= 0 || row.sqlId() == null || row.sqlId().isBlank()) {
				continue;
			}
			totalMeasuredTimeMs += row.totalTimeMs();
			if (row.firstSeen() != null && (earliest == null || row.firstSeen().isBefore(earliest))) {
				earliest = row.firstSeen();
			}
			StatementTextStatus textStatus = StatementTextStatus.NOT_REQUESTED;
			SqlLiteralMasker.Result masked = SqlLiteralMasker.Result.notMaskable();
			if (options.statementText() != StatementTextMode.NONE) {
				masked = SqlLiteralMasker.mask(row.text(), SqlLiteralMasker.Options.MYSQL_DIGEST);
				textStatus = masked.maskable() ? StatementTextStatus.SHOWN : StatementTextStatus.NOT_MASKABLE;
				if (!masked.maskable()) {
					notMaskable++;
				}
			}
			statements.add(new SlowQueryStatement(row.sqlId(), null, null, row.executions(), row.totalTimeMs(),
					row.totalTimeMs() / row.executions(), row.maxTimeMs(), row.executeTimeMs(),
					row.executeTimeMs() == null ? null : row.executeTimeMs() / row.executions(), null, null, null,
					row.errors(), null, null, row.firstSeen(), textStatus, masked.maskedText(), masked.fingerprint()));
		}
		if (notMaskable > 0) {
			incompleteReasons.add(notMaskable
					+ " statement(s) had SQL text withheld because literals could not be masked with certainty.");
		}
		statements.sort(Comparator.comparingDouble(SlowQueryStatement::totalTimeMs).reversed()
				.thenComparing(Comparator.comparingLong(SlowQueryStatement::executions).reversed())
				.thenComparing(SlowQueryStatement::identifier));
		final int count = statements.size();
		final boolean truncated = count > options.maxStatements();

		final Map<String, Object> sourceDetails = new LinkedHashMap<>();
		sourceDetails.put("schema", settings.schema());
		if (settings.cluster() != null && !settings.cluster().isBlank()) {
			sourceDetails.put("cluster", settings.cluster());
		}
		if (settings.tenant() != null && !settings.tenant().isBlank()) {
			sourceDetails.put("tenant", settings.tenant());
		}
		final String idKey = settings.cluster() != null && !settings.cluster().isBlank() && settings.tenant() != null
				&& !settings.tenant().isBlank()
						? "oceanbase-mysql:" + settings.cluster() + ":" + settings.tenant() + ":" + settings.schema()
						: "oceanbase-mysql:" + settings.schema();
		final DatabaseIdentity identity = new DatabaseIdentity(idKey, settings.schema(), settings.schema());
		return new SlowQueryReport(SlowQueryReport.FORMAT_VERSION, "OceanBase MySQL", settings.version(), identity,
				reportedAt, SlowQuerySource.OB_SQL_AUDIT, sourceDetails, SlowQueryAggregation.CUMULATIVE, earliest,
				reportedAt, null, false, incompleteReasons, truncated, count, totalMeasuredTimeMs, null,
				truncated ? statements.subList(0, options.maxStatements()) : statements);
	}

	private static Instant microsToInstant(final long micros) {
		return Instant.ofEpochSecond(Math.floorDiv(micros, 1_000_000L), Math.floorMod(micros, 1_000_000L) * 1_000L);
	}

	record Settings(String schema, String cluster, String tenant, String version) {
	}

	record AuditRow(String sqlId, String text, long executions, double totalTimeMs, double maxTimeMs,
			Double executeTimeMs, long errors, Instant firstSeen) {
	}
}
