/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.metadata;

import java.sql.*;
import java.util.*;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.*;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.*;

/**
 * Complete executable definitions retain arguments/defaults and overload
 * identity for both functions and procedures.
 */
public class CockroachFunctionReader extends FunctionReader {
	// CockroachDB 24.3+ exposes user-defined routine descriptor IDs as pg_proc
	// OIDs with this offset. Built-in routine OIDs use a separate namespace.
	private static final long USER_DEFINED_ROUTINE_OID_OFFSET = 100_000;

	public CockroachFunctionReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected RoutineArgumentReader<?> newRoutineArgumentReader() {
		return null;
	}

	@Override
	protected List<Function> doGetAll(Connection c, ParametersContext context, ProductVersionInfo version) {
		var result = new ArrayList<Function>();
		var needsProcedureDdl = new LinkedHashMap<Long, Function>();
		try (var sql = c.createStatement();
				var rows = sql.executeQuery(
						"SELECT n.nspname, p.proname, p.oid, p.prokind, "
								+ "pg_get_functiondef(p.oid), "
								+ "pg_get_function_identity_arguments(p.oid) "
								+ "FROM pg_catalog.pg_proc p "
								+ "JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace "
								+ "WHERE p.prokind IN ('f', 'p') "
								+ "AND n.nspname NOT IN ('pg_catalog', 'information_schema', 'crdb_internal') "
								+ "ORDER BY n.nspname, p.proname, p.oid")) {
			while (rows.next()) {
				String schema = rows.getString(1), name = rows.getString(2);
				if (!CockroachMetadata.userSchema(schema) || !CockroachMetadata.matches(context, "schemaName", schema)
						|| !CockroachMetadata.matches(context, "functionName", name))
					continue;
				var function = new Function(name).setSchemaName(schema)
						.setSpecificName(name + "(" + rows.getString(6) + ")");
				String def = rows.getString(5);
				if ("p".equals(rows.getString(4))) {
					function.getSpecifics().put("ROUTINE_KIND", "PROCEDURE");
					if (def == null || !def.stripLeading().toUpperCase(Locale.ROOT).startsWith("CREATE ")) {
						needsProcedureDdl.put(rows.getLong(3), function);
					}
				}
				function.setDefinition(def);
				result.add(function);
			}
			if (!needsProcedureDdl.isEmpty()) {
				fillProcedureDefinitions(c, needsProcedureDdl);
			}
		} catch (SQLException e) {
			throw new IllegalStateException("Cannot read CockroachDB functions and procedures", e);
		}
		return result;
	}

	/**
	 * CockroachDB 24.3 returns only the body from {@code pg_get_functiondef()} for
	 * procedures; fetch complete {@code CREATE PROCEDURE} statements in one bulk
	 * query from {@code crdb_internal.create_procedure_statements}.
	 */
	private static void fillProcedureDefinitions(Connection c, Map<Long, Function> procedures) throws SQLException {
		Map<Long, String> definitions = new HashMap<>();
		try (var sql = c.createStatement();
				var rows = sql.executeQuery(
						"SELECT procedure_id, create_statement "
								+ "FROM crdb_internal.create_procedure_statements "
								+ "WHERE database_name = current_database() "
								+ "ORDER BY schema_name, procedure_name, procedure_id")) {
			while (rows.next()) {
				definitions.put(rows.getLong(1) + USER_DEFINED_ROUTINE_OID_OFFSET, rows.getString(2));
			}
		}
		for (var entry : procedures.entrySet()) {
			Function proc = entry.getValue();
			String definition = definitions.get(entry.getKey());
			if (definition == null || !definition.stripLeading().toUpperCase(Locale.ROOT).startsWith("CREATE ")) {
				throw new IllegalStateException("Cannot read complete CockroachDB procedure definition: "
						+ proc.getSchemaName() + "." + proc.getSpecificName() + " (OID " + entry.getKey() + ")");
			}
			proc.setDefinition(definition);
		}
	}
}
