/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.TriggerReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Trigger;

/**
 * Reads user triggers in bulk from {@code pg_catalog.pg_trigger}. CockroachDB
 * does not implement {@code pg_get_triggerdef()}, so trigger timing, orientation,
 * events, and target function are decoded directly from catalog columns.
 */
public class CockroachTriggerReader extends TriggerReader {
	private static final int TRIGGER_TYPE_ROW = 1 << 0;
	private static final int TRIGGER_TYPE_BEFORE = 1 << 1;
	private static final int TRIGGER_TYPE_INSERT = 1 << 2;
	private static final int TRIGGER_TYPE_DELETE = 1 << 3;
	private static final int TRIGGER_TYPE_UPDATE = 1 << 4;
	private static final int TRIGGER_TYPE_TRUNCATE = 1 << 5;
	private static final int TRIGGER_TYPE_INSTEAD = 1 << 6;

	public CockroachTriggerReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Trigger> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<Trigger> result = new ArrayList<>();
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"SELECT n.nspname AS table_schema, c.relname AS table_name, "
								+ "t.tgname, t.tgtype, t.tgenabled, t.tgqual, "
								+ "fn.nspname AS fn_schema, p.proname AS fn_name, "
								+ "obj_description(t.oid, 'pg_trigger') AS remarks "
								+ "FROM pg_catalog.pg_trigger t "
								+ "JOIN pg_catalog.pg_class c ON c.oid = t.tgrelid "
								+ "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
								+ "JOIN pg_catalog.pg_proc p ON p.oid = t.tgfoid "
								+ "JOIN pg_catalog.pg_namespace fn ON fn.oid = p.pronamespace "
								+ "WHERE NOT t.tgisinternal "
								+ "AND n.nspname NOT IN ('pg_catalog', 'information_schema', 'crdb_internal') "
								+ "ORDER BY n.nspname, c.relname, t.tgname")) {
			while (rows.next()) {
				final String schema = rows.getString("table_schema");
				final String name = rows.getString("tgname");
				if (!CockroachMetadata.userSchema(schema) || !CockroachMetadata.matches(context, "schemaName", schema)
						|| !CockroachMetadata.matches(context, "triggerName", name)) {
					continue;
				}
				final Trigger trigger = new Trigger(name);
				trigger.setCatalogName(connection.getCatalog());
				trigger.setSchemaName(schema);
				trigger.setTableSchemaName(schema);
				trigger.setTableName(rows.getString("table_name"));
				final int tgtype = rows.getInt("tgtype");
				trigger.setActionOrientation((tgtype & TRIGGER_TYPE_ROW) != 0 ? "ROW" : "STATEMENT");
				if ((tgtype & TRIGGER_TYPE_BEFORE) != 0) {
					trigger.setActionTiming("BEFORE");
				} else if ((tgtype & TRIGGER_TYPE_INSTEAD) != 0) {
					trigger.setActionTiming("INSTEAD OF");
				} else {
					trigger.setActionTiming("AFTER");
				}
				if ((tgtype & TRIGGER_TYPE_INSERT) != 0) {
					trigger.addEventManipulation("INSERT");
				}
				if ((tgtype & TRIGGER_TYPE_UPDATE) != 0) {
					trigger.addEventManipulation("UPDATE");
				}
				if ((tgtype & TRIGGER_TYPE_DELETE) != 0) {
					trigger.addEventManipulation("DELETE");
				}
				if ((tgtype & TRIGGER_TYPE_TRUNCATE) != 0) {
					trigger.addEventManipulation("TRUNCATE");
				}
				final String fnSchema = rows.getString("fn_schema");
				final String fnName = rows.getString("fn_name");
				final String qualifiedFn = (fnSchema == null || fnSchema.isBlank())
						? CockroachMetadata.quote(fnName)
						: CockroachMetadata.quote(fnSchema) + "." + CockroachMetadata.quote(fnName);
				trigger.setStatement("EXECUTE FUNCTION " + qualifiedFn + "()");
				final String enabled = rows.getString("tgenabled");
				trigger.setEnabled(!"D".equals(enabled));
				final String when = rows.getString("tgqual");
				if (when != null && !when.isBlank()) {
					trigger.setWhen(when);
				}
				trigger.setRemarks(rows.getString("remarks"));
				result.add(trigger);
			}
		} catch (SQLException e) {
			throw new IllegalStateException("Cannot read CockroachDB triggers", e);
		}
		return result;
	}
}
