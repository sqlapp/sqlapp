/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-virtica.
 */
package dev.sqlapp.data.db.dialect.vertica.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.EventReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Event;
import dev.sqlapp.data.schemas.EventType;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * Reads scheduled stored-procedure triggers, available since Vertica 12.0.4.
 */
public class Vertica12_0_4EventReader extends EventReader {

	protected Vertica12_0_4EventReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Event> doGetAll(Connection connection, ParametersContext context,
			ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlNodeCache().getString("events12_0_4.sql");
		List<Event> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				result.add(createEvent(rs));
			}
		});
		return result;
	}

	protected Event createEvent(ExResultSet rs) throws SQLException {
		Event event = new Event(getString(rs, "TRIGGER_NAME"));
		event.setSchemaName(getString(rs, SCHEMA_NAME));
		event.setDefiner(getString(rs, "OWNER"));
		boolean triggerEnabled = rs.getBoolean("TRIGGER_ENABLED");
		boolean scheduleEnabled = rs.getBoolean("SCHEDULE_ENABLED");
		event.setEnabled(triggerEnabled && scheduleEnabled);
		event.getSpecifics().put("TRIGGER_ENABLED", triggerEnabled);
		event.getSpecifics().put("SCHEDULE_ENABLED", scheduleEnabled);
		// A DATE_TIME_LIST can contain multiple instants and has no faithful
		// single executeAt/interval representation in the shared Event model.
		if ("CRON".equalsIgnoreCase(getString(rs, "DATE_TIME_TYPE")))
			event.setEventType(EventType.Recurring);
		setSpecifics(rs, "PROCEDURE_NAME", event);
		setSpecifics(rs, "PROCEDURE_ARGS", event);
		setSpecifics(rs, "SCHEDULE_NAME", event);
		setSpecifics(rs, "DATE_TIME_TYPE", event);
		setSpecifics(rs, "DATE_TIME_STRING", event);
		return event;
	}
}
