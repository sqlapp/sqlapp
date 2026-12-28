/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.migration.schema;

import java.io.File;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.ConnectionSqlExecutor;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;

/** The schema-only starting point of a replay, validated before any mutation. */
final class ReplayBaseline {

	private final Catalog catalog;
	private final String sourceCatalogName;
	private final List<String> warnings = new ArrayList<>();

	ReplayBaseline(File file, String historyTable) throws Exception {
		final var root = SchemaUtils.readXml(file);
		if (root instanceof Catalog source) {
			sourceCatalogName = source.getName();
			catalog = source.clone();
			// Server objects are prerequisites, never objects owned by replay cleanup.
			final List<List<?>> serverObjects = List.of(catalog.getUsers(), catalog.getRoles(), catalog.getRoleMembers(),
					catalog.getTableSpaces(), catalog.getDirectories(), catalog.getPartitionFunctions(),
					catalog.getPartitionSchemes(), catalog.getAssemblies(), catalog.getPublicSynonyms(),
					catalog.getPublicDbLinks(), catalog.getSettings(), catalog.getObjectPrivileges(),
					catalog.getColumnPrivileges(), catalog.getRoutinePrivileges(), catalog.getSchemaPrivileges(),
					catalog.getUserPrivileges(), catalog.getRolePrivileges());
			if (serverObjects.stream().anyMatch(objects -> !objects.isEmpty())) {
				warnings.add("Baseline catalog server objects and settings are not replayed; prepare required server objects separately.");
				serverObjects.forEach(List::clear);
			}
		} else if (root instanceof Schema schema) {
			sourceCatalogName = schema.getCatalogName();
			catalog = new Catalog().setProductName(schema.getProductName());
			catalog.getSchemas().add(schema.clone());
		} else throw new CommandException("baselineSchemaFile must contain a Schema or Catalog XML root.");
		if (catalog.getSchemas().isEmpty() || catalog.getSchemas().stream().anyMatch(s -> s.getName() == null || s.getName().isBlank()))
			throw new CommandException("baselineSchemaFile must contain explicitly named schemas.");
		removeHistory(historyTable);
		for (Schema schema : catalog.getSchemas()) {
			if (schema.getTables().stream().anyMatch(t -> !t.getRows().isEmpty()))
				throw new CommandException("baselineSchemaFile contains application rows; export with dumpRows = false and prepare rows through setupSqlDirectory.");
		}
	}

	List<String> schemas() { return catalog.getSchemas().stream().map(Schema::getName).toList(); }
	List<String> warnings() { return List.copyOf(warnings); }

	private void removeHistory(String configuredName) {
		if (configuredName == null || configuredName.isBlank()) throw new CommandException("Set baselineHistoryTableName to the original history table name.");
		final String[] parts = configuredName.split("\\.", -1);
		if (parts.length > 2 || java.util.Arrays.stream(parts).anyMatch(String::isBlank))
			throw new CommandException("baselineHistoryTableName must be table or schema.table.");
		final String tableName = parts[parts.length - 1];
		final List<Schema> candidates = catalog.getSchemas().stream().filter(s -> parts.length == 1
				? s.getTables().stream().anyMatch(t -> historyName(t.getName(), tableName))
				: s.getName().equalsIgnoreCase(parts[0])).toList();
		if (candidates.size() > 1) throw new CommandException("Ambiguous baselineHistoryTableName; qualify it with the schema name.");
		for (Schema schema : candidates) {
			for (String name : List.of(tableName, tableName + "_repeatable")) {
				final var matches = schema.getTables().stream().filter(t -> t.getName().equalsIgnoreCase(name)).toList();
				if (matches.size() > 1) throw new CommandException("Ambiguous baseline history table: " + name);
				matches.forEach(t -> schema.getTables().remove(t));
			}
		}
	}

	private boolean historyName(String actual, String configured) {
		return actual.equalsIgnoreCase(configured) || actual.equalsIgnoreCase(configured + "_repeatable");
	}

	void validate(Connection connection, String catalogName) throws Exception {
		if (sourceCatalogName != null && catalogName != null && !sourceCatalogName.equals(catalogName))
			warnings.add("baselineSchemaFile catalog " + sourceCatalogName + " differs from replay catalog " + catalogName
					+ "; baseline objects will be created in replay catalog " + catalogName + ". Schema names are unchanged.");
		final String product = catalog.getProductName();
		if (product != null && !product.equalsIgnoreCase(connection.getMetaData().getDatabaseProductName()))
			throw new CommandException("baselineSchemaFile product " + product + " differs from replay database "
					+ connection.getMetaData().getDatabaseProductName() + ". Use a baseline for the same product.");
	}

	void create(Connection connection, Dialect dialect, String catalogName, Set<String> initial) throws Exception {
		final var registry = dialect.createSqlFactoryRegistry();
		final var executor = new ConnectionSqlExecutor(connection);
		catalog.setDialect(dialect);
		// Cloned reference columns can still point to the source model. Resolve
		// internal targets before changing catalog identity, then bind them to the
		// replay model so dependency ordering cannot mistake them for external FKs.
		record Binding(ForeignKeyConstraint key, Column[] columns) { }
		final List<Binding> bindings = new ArrayList<>();
		for (Schema schema : catalog.getSchemas()) {
			for (var table : schema.getTables()) {
				for (var key : table.getConstraints().getForeignKeyConstraints()) {
					final var related = key.getRelatedTable();
					if (related != null && related.getAncestor(object -> object == catalog) == catalog) {
						bindings.add(new Binding(key, key.getRelatedColumns().stream()
								.map(column -> related.getColumns().get(column.getName())).toArray(Column[]::new)));
					}
				}
			}
		}
		catalog.setName(catalogName);
		bindings.forEach(binding -> binding.key().setRelatedColumns(binding.columns()));
		// Catalog attributes describe the server; only schema contents are created.
		final Catalog empty = catalog.clone();
		empty.getSchemas().clear();
		for (Schema schema : catalog.getSchemas()) {
			final Schema emptySchema = new Schema(schema.getName());
			empty.getSchemas().add(emptySchema);
			if (!initial.contains(schema.getName())) executor.execute(registry.createSql(emptySchema, SqlType.CREATE));
		}
		final var difference = empty.diff(catalog, new DefaultSchemaEqualsHandler());
		if (difference != null) {
			final var factory = registry.getSqlFactory(difference);
			if (factory == null) throw new CommandException("The replay dialect cannot generate baseline schema SQL.");
			executor.execute(factory.createDiffSql(difference));
		}
	}
}
