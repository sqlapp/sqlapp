/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas.diagnostics;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.SchemaReader;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.diagnostics.DiagnosticConfigurationException;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.diagnostics.DdlRehearsalOptions.RehearsalStatement;
import dev.sqlapp.data.schemas.diagnostics.DdlRehearsalResult.StatementOutcome;
import dev.sqlapp.data.schemas.diagnostics.DdlRehearsalResult.StatementResult;

/** Empty-schema validation and best-effort cleanup shared by rehearsal and replay.
 * Call cleanup only after every selected schema passed validation, and only for
 * those schemas and schemas created exclusively by the caller's run. */
public final class DisposableSchemaScope {
	private final Connection connection;
	private final Dialect dialect;
	private final String catalogName;
	private final SqlFactoryRegistry registry;

	public DisposableSchemaScope(Connection connection, Dialect dialect, String catalogName) {
		this.connection = connection;
		this.dialect = dialect;
		this.catalogName = catalogName;
		this.registry = dialect.createSqlFactoryRegistry();
	}

	@FunctionalInterface
	public interface StatementRunner {
		boolean run(List<RehearsalStatement> statements, List<StatementResult> results);
	}

	/** Returns whether each named schema existed. Does not mutate the database. */
	public Map<String, Boolean> checkEmpty(java.util.Collection<String> names) throws SQLException {
		final Map<String, Boolean> result = new LinkedHashMap<>();
		final List<String> found = new ArrayList<>();
		for (String name : names) {
			final Schema existing = read(name);
			result.put(name, existing != null);
			if (existing != null) found.addAll(objectsOf(existing));
		}
		if (!found.isEmpty()) {
			throw new DiagnosticConfigurationException("The rehearsal database is not empty; sqlapp drops only "
					+ "objects that it created. Use an empty, disposable database. Found: "
					+ String.join(", ", found));
		}
		return result;
	}

	public Schema read(String name) throws SQLException {
		final SchemaReader reader = dialect.getCatalogReader().getSchemaReader();
		if (reader.isSystemSchema(name)) {
			throw new DiagnosticConfigurationException("System schema cannot be used as a disposable application scope: " + name);
		}
		reader.setCatalogName(catalogName);
		reader.setSchemaName(name);
		final List<Schema> schemas = reader.getAllFull(connection);
		final Schema exact = schemas.stream().filter(s -> name.equals(s.getName())).findFirst().orElse(null);
		if (exact != null) return exact;
		rejectCaseMismatch(name, schemas);
		// A case-sensitive catalog query may return no rows for a misspelled case.
		// Check the unfiltered name inventory before declaring a schema absent.
		reader.setSchemaName(null);
		rejectCaseMismatch(name, reader.getAll(connection));
		return null;
	}

	private static void rejectCaseMismatch(String requested, List<Schema> schemas) {
		for (Schema schema : schemas) {
			if (requested.equalsIgnoreCase(schema.getName())) {
				if (requested.equals(schema.getName())) {
					throw new DiagnosticConfigurationException("Schema " + requested
							+ " exists but its metadata could not be read; refusing to treat it as missing.");
				}
				throw new DiagnosticConfigurationException("Schema name case mismatch: requested " + requested
						+ " but the database reports " + schema.getName() + ". Use the reported schema name.");
			}
		}
	}

	private Schema emptySchema(String name) {
		final Schema schema = new Schema(name);
		if (catalogName != null) new Catalog(catalogName).getSchemas().add(schema);
		return schema;
	}

	public String cleanUp(final java.util.Collection<String> schemas, final List<String> createdSchemas,
		final StatementRunner runner) {
		try {
			for (final String name : schemas) {
				String lastFailure = null;
				while (true) {
					final Schema read = read(name);
					final List<Object> objects = read == null ? List.of() : droppable(read);
					if (objects.isEmpty()) {
						break;
					}
					int dropped = 0;
					for (final Object object : objects) {
						final List<RehearsalStatement> drops = new ArrayList<>();
						for (final SqlOperation operation : registry.createSql(object, SqlType.DROP)) {
							drops.add(new RehearsalStatement("CLEANUP", operation.getSqlText()));
						}
						final List<StatementResult> results = new ArrayList<>();
						if (!drops.isEmpty() && runner.run(drops, results)) {
							dropped++;
						} else {
							lastFailure = drops.isEmpty() ? "No DROP statement for " + object : failure(results);
						}
					}
					if (dropped == 0) {
						return "Objects remain in schema " + name + ": " + String.join(", ", objectsOf(read))
								+ (lastFailure != null ? ". Last failure: " + lastFailure : "");
					}
				}
			}
			final List<StatementResult> results = new ArrayList<>();
			for (final String name : createdSchemas.reversed()) {
				final List<RehearsalStatement> drops = new ArrayList<>();
				for (final SqlOperation operation : registry.createSql(emptySchema(name), SqlType.DROP)) {
					drops.add(new RehearsalStatement("CLEANUP", operation.getSqlText()));
				}
				if (!runner.run(drops, results)) {
					return failure(results);
				}
			}
			return null;
		} catch (final SQLException | RuntimeException e) {
			return e.getMessage();
		}
	}

	/** Objects to drop, dependents first where the type makes it clear. */
	private static List<Object> droppable(final Schema schema) {
		final List<Object> result = new ArrayList<>();
		result.addAll(schema.getTriggers());
		result.addAll(schema.getViews());
		result.addAll(schema.getMaterializedViews());
		result.addAll(schema.getTables());
		result.addAll(schema.getSequences());
		result.addAll(schema.getSynonyms());
		result.addAll(schema.getFunctions());
		result.addAll(schema.getProcedures());
		result.addAll(schema.getPackages());
		result.addAll(schema.getTypes());
		result.addAll(schema.getDomains());
		return result;
	}

	private static String failure(final List<StatementResult> results) {
		final StatementResult failed = results.stream().filter(r -> r.outcome() == StatementOutcome.FAILED)
				.findFirst().orElseThrow();
		return failed.message() + " SQL: " + failed.sql();
	}

	/** Objects that make a schema non-empty, as "TYPE name". */
	public static List<String> objectsOf(final Schema schema) {
		final List<String> result = new ArrayList<>();
		schema.getTables().forEach(o -> result.add("TABLE " + schema.getName() + "." + o.getName()));
		schema.getViews().forEach(o -> result.add("VIEW " + schema.getName() + "." + o.getName()));
		schema.getMaterializedViews().forEach(o -> result.add("MATERIALIZED VIEW " + schema.getName() + "." + o.getName()));
		schema.getSequences().forEach(o -> result.add("SEQUENCE " + schema.getName() + "." + o.getName()));
		schema.getFunctions().forEach(o -> result.add("FUNCTION " + schema.getName() + "." + o.getName()));
		schema.getProcedures().forEach(o -> result.add("PROCEDURE " + schema.getName() + "." + o.getName()));
		schema.getPackages().forEach(o -> result.add("PACKAGE " + schema.getName() + "." + o.getName()));
		schema.getTriggers().forEach(o -> result.add("TRIGGER " + schema.getName() + "." + o.getName()));
		schema.getTypes().forEach(o -> result.add("TYPE " + schema.getName() + "." + o.getName()));
		schema.getDomains().forEach(o -> result.add("DOMAIN " + schema.getName() + "." + o.getName()));
		schema.getSynonyms().forEach(o -> result.add("SYNONYM " + schema.getName() + "." + o.getName()));
		return result;
	}
}
