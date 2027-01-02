/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.EventReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Event;
import dev.sqlapp.data.schemas.EventType;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/** Scheduler jobs with the procedure call as the statement. */
public class SapHanaEventReader extends EventReader {

	protected SapHanaEventReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Event> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<Event> result = list();
		// SYS.SCHEDULER_JOBS was added in SAP HANA 2.0
		if (productVersionInfo.getMajorVersion() != null && productVersionInfo.getMajorVersion() < 2)
			return result;
		final SqlNode node = getSqlNodeCache().getString("schedulerJobs.sql");
		execute(connection, node, context, new ResultSetNextHandler() {
			private String key;
			private Event job;
			private StringBuilder statement;

			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				// One row for each parameter, ordered by job
				final String current = getString(rs, SCHEMA_NAME) + "\n" + getString(rs, "SCHEDULER_JOB_NAME");
				final boolean first = !current.equals(key);
				if (first) {
					key = current;
					job = createEvent(rs);
					statement = new StringBuilder("PROCEDURE ").append(quote(getString(rs, "PROCEDURE_SCHEMA_NAME")))
							.append('.').append(quote(getString(rs, "PROCEDURE_NAME")));
					result.add(job);
				}
				final String parameter = getString(rs, "PARAMETER_NAME");
				if (parameter != null)
					statement.append(first ? " PARAMETERS " : ", ").append(quote(parameter)).append('=')
							.append(value(rs.getString("PARAMETER_VALUE"), getString(rs, "DATA_TYPE_NAME")));
				job.setStatement(statement.toString());
			}
		});
		return result;
	}

	protected Event createEvent(final ExResultSet rs) throws SQLException {
		final Event job = new Event(getString(rs, "SCHEDULER_JOB_NAME"));
		job.setSchemaName(getString(rs, SCHEMA_NAME));
		job.setDefiner(getString(rs, "USER_NAME"));
		job.setEventType(EventType.Recurring);
		job.setStarts(dateTime(rs.getTimestamp("START_TIME")));
		job.setEnds(dateTime(rs.getTimestamp("END_TIME")));
		job.setEnabled("TRUE".equalsIgnoreCase(getString(rs, "IS_ENABLED")));
		job.setRemarks(getString(rs, "COMMENTS"));
		setSpecifics(rs, "CRON", job);
		return job;
	}

	private static LocalDateTime dateTime(final Timestamp value) {
		return value == null ? null : value.toLocalDateTime();
	}

	private static String quote(final String name) {
		return "\"" + name.replace("\"", "\"\"") + "\"";
	}

	/** The catalog stores values as text, and the syntax needs the type's literal. */
	static String value(final String value, final String type) {
		if (value == null)
			return "NULL";
		final String name = type == null ? "" : type.toUpperCase(Locale.ROOT);
		return switch (name) {
		case "TINYINT", "SMALLINT", "INTEGER", "BIGINT", "DECIMAL", "SMALLDECIMAL", "REAL", "DOUBLE" -> value;
		case "BOOLEAN" -> "1".equals(value) || "TRUE".equalsIgnoreCase(value) ? "TRUE" : "FALSE";
		default -> "'" + value.replace("'", "''") + "'";
		};
	}
}
