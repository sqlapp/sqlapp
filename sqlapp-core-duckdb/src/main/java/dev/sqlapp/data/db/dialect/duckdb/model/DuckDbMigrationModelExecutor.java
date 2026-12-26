/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-duckdb.
 */
package dev.sqlapp.data.db.dialect.duckdb.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.datatype.DbDataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelColumn;
import dev.sqlapp.data.schemas.migration.MigrationModelSource;
import dev.sqlapp.data.schemas.migration.MigrationTreeStep;
import dev.sqlapp.data.db.dialect.duckdb.model.DuckDbModelCatalog.Key;
import dev.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult;
import dev.sqlapp.jdbc.transform.AbstractMigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelRebuildPlan;
import dev.sqlapp.jdbc.transform.MigrationModelViewReferences;
import dev.sqlapp.jdbc.transform.MigrationModelViewReferences.Definition;

/**
 * Builds models inside DuckDB. Tables are replaced with
 * {@code CREATE OR REPLACE TABLE ... AS}, views with
 * {@code CREATE OR REPLACE VIEW ... AS}; file sources are read in place by the
 * DuckDB file readers.
 * <p>
 * A table with declared columns is created with those types, NOT NULL
 * constraints, the primary key and a length check for character columns, and is
 * then filled with {@code INSERT ... SELECT}. DuckDB ignores declared string
 * lengths, so the length check is what rejects values that would not fit the
 * target. The query result is staged once in a temporary table, so the rows
 * that are checked are the rows that are inserted. A value that would change
 * when cast to its declared type (rounding, truncation, overflow) or cannot be
 * cast fails the model; conversions that change values belong in the model SQL.
 * A value that violates a constraint fails the model too.
 * </p>
 * <p>
 * An incremental model is built the same way the first time. Later runs merge
 * the staged rows into the table with {@code INSERT ... ON CONFLICT DO UPDATE}
 * on the primary key. The lineage fingerprint is kept as the table comment.
 * </p>
 * <p>
 * DuckDB outputs are recreated by every full build, whatever their structure.
 * With {@code rebuildStructure} a change of kind or structure is also reviewed,
 * and the result names what was lost and the views and triggers it may affect.
 * </p>
 */
public final class DuckDbMigrationModelExecutor extends AbstractMigrationModelExecutor {
	private static final String EXISTING_TYPE_SQL = "SELECT table_type FROM information_schema.tables"
			+ " WHERE table_catalog = current_database() AND lower(table_schema) = lower(coalesce(?, current_schema()))"
			+ " AND lower(table_name) = lower(?)";

	private static final String COMMENT_SQL = "SELECT comment FROM duckdb_tables()"
			+ " WHERE database_name = current_database() AND lower(schema_name) = lower(coalesce(?, current_schema()))"
			+ " AND lower(table_name) = lower(?)";

	/**
	 * Table comment prefix and format version of the recorded lineage fingerprint.
	 */
	static final String FINGERPRINT_PREFIX = "sqlapp-model:1:";

	/** Holds the model result while it is checked, so the query runs once. */
	private static final String STAGE = "sqlapp_model_stage";

	/** Connection of the run that {@link #beginRun} started, or null. */
	private Connection active;
	/** Catalog of a run with rebuildStructure, or null. */
	private DuckDbModelCatalog tracked;
	private List<MigrationModel> selected = List.of();
	private final Set<Key> built = new HashSet<>();
	private final Map<Key, String> notes = new HashMap<>();
	private Map<String, List<Key>> stepTables = Map.of();

	public DuckDbMigrationModelExecutor(final Dialect dialect) {
		super(dialect);
	}

	@Override
	public List<String> reviewModels(final Connection connection, final List<MigrationModel> models,
			final MigrationModelExecutionSettings settings) throws SQLException {
		checkSettings(settings);
		validateModels(connection, models);
		if (!settings.rebuildStructure()) {
			return List.of();
		}
		final DuckDbModelCatalog catalog = DuckDbModelCatalog.read(connection);
		final List<String> lines = new ArrayList<>();
		for (final var entry : knownRebuilds(connection, catalog, models).entrySet()) {
			final var plan = rebuildPlan(catalog, entry.getKey(), models, Set.of());
			plan.requireAllowed();
			lines.add(plan.describe(entry.getValue()) + affected(catalog, entry.getKey(), plan));
		}
		return List.copyOf(lines);
	}

	private static void checkSettings(final MigrationModelExecutionSettings settings) {
		if (settings.replacement() != MigrationModelExecutionSettings.Replacement.AUTO
				|| settings.lockTimeout() != null) {
			throw new IllegalArgumentException(
					"DuckDB Transform does not support the replacement mode or lock timeout settings: " + settings);
		}
	}

	@Override
	public boolean supportsTreeSteps() {
		return true;
	}

	@Override
	public void beginRun(final Connection connection, final List<MigrationModel> models,
			final MigrationModelExecutionSettings settings) throws SQLException {
		beginRun(connection, models, List.of(), settings);
	}

	@Override
	public void beginRun(final Connection connection, final List<MigrationModel> models,
			final List<MigrationTreeStep> steps, final MigrationModelExecutionSettings settings) throws SQLException {
		active = null;
		tracked = null;
		stepTables = Map.of();
		built.clear();
		notes.clear();
		checkSettings(settings);
		if (steps.isEmpty() && !settings.rebuildStructure()) {
			return;
		}
		if (connection.getAutoCommit()) {
			throw new IllegalArgumentException(
					"DuckDB tree steps and structural rebuilds require a caller-owned transaction");
		}
		final DuckDbModelCatalog catalog = DuckDbModelCatalog.read(connection);
		if (settings.rebuildStructure()) {
			for (final MigrationModel model : knownRebuilds(connection, catalog, models).keySet()) {
				rebuildPlan(catalog, model, models, Set.of()).requireAllowed();
			}
			tracked = catalog;
		}
		stepTables = DuckDbModelTreeSteps.check(catalog, steps, keys(catalog, models));
		selected = List.copyOf(models);
		active = connection;
	}

	private static Set<Key> keys(final DuckDbModelCatalog catalog, final Collection<MigrationModel> models) {
		return models.stream().map(model -> catalog.key(model.schemaName(), model.name())).collect(Collectors.toSet());
	}

	/** Models whose kind or declared structure differs from the catalog. */
	private Map<MigrationModel, String> knownRebuilds(final Connection connection, final DuckDbModelCatalog catalog,
			final List<MigrationModel> models) throws SQLException {
		final Map<MigrationModel, String> result = new LinkedHashMap<>();
		final Map<String, String> types = canonicalTypes(connection, models);
		for (final MigrationModel model : models) {
			final var existing = catalog.relations.get(catalog.key(model.schemaName(), model.name()));
			if (existing == null) {
				continue;
			}
			final boolean view = model.materialization() == MigrationModel.Materialization.VIEW;
			if (existing.view() != view) {
				result.put(model, "output kind changed");
			} else if (model.hasDeclaredColumns() && !existing.structure().equals(structure(model, types))) {
				result.put(model, "columns, types or keys changed");
			}
		}
		return result;
	}

	/** DuckDB's own names of the declared types, resolved by one query. */
	private Map<String, String> canonicalTypes(final Connection connection, final List<MigrationModel> models)
			throws SQLException {
		final Map<String, String> result = new LinkedHashMap<>();
		for (final MigrationModel model : models) {
			for (final MigrationModelColumn column : model.columns()) {
				result.put(type(model, column), null);
			}
		}
		if (result.isEmpty()) {
			return result;
		}
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(result.keySet().stream()
						.map(type -> "typeof(CAST(NULL AS " + type + "))").collect(Collectors.joining(", ", "SELECT ", "")))) {
			rows.next();
			int i = 1;
			for (final var entry : result.entrySet()) {
				entry.setValue(rows.getString(i++));
			}
		}
		return result;
	}

	private List<String> structure(final MigrationModel model, final Map<String, String> types) {
		final List<String> result = new ArrayList<>();
		for (final MigrationModelColumn column : model.columns()) {
			final boolean key = model.primaryKey().stream().anyMatch(column.name()::equalsIgnoreCase);
			result.add(DuckDbModelCatalog.column(column.name(), types.get(type(model, column)),
					column.notNull() || key));
			if (column.length() != null && column.dataType().isCharacter()) {
				result.add(DuckDbModelCatalog.lengthCheck(column.name(), column.length()));
			}
		}
		if (!model.primaryKey().isEmpty()) {
			result.add(DuckDbModelCatalog.primaryKey(model.primaryKey()));
		}
		return DuckDbModelCatalog.sorted(result);
	}

	/**
	 * Names the triggers of other tables and the views that no later model builds.
	 * They cannot be checked here, because a failed bind aborts the transaction.
	 * DuckDB itself refuses to drop a table that a trigger really depends on.
	 */
	private String affected(final DuckDbModelCatalog catalog, final MigrationModel model,
			final MigrationModelRebuildPlan plan) {
		final Key key = catalog.key(model.schemaName(), model.name());
		final List<Definition> changed = new ArrayList<>(views(catalog, model));
		final List<String> affected = new ArrayList<>();
		for (final Definition view : changed) {
			final String relation = qualified(view.schema(), view.name());
			if (!plan.dependentViews().contains(relation)) {
				affected.add("view " + relation);
			}
		}
		changed.add(new Definition(key.schema(), key.name(), null));
		for (final var trigger : catalog.triggers) {
			if (!trigger.table().equals(key) && changed.stream().anyMatch(relation -> MigrationModelViewReferences
					.mentions(trigger.sql(), relation, catalog.database, DuckDbModelCatalog::fold))) {
				affected.add("trigger " + trigger.name() + " on " + trigger.table());
			}
		}
		return affected.isEmpty() ? "" : "; may affect " + affected;
	}

	/** Views that may depend on the output, by name, nearest first. */
	private static List<Definition> views(final DuckDbModelCatalog catalog, final MigrationModel model) {
		final Key key = catalog.key(model.schemaName(), model.name());
		final List<Definition> views = new ArrayList<>(catalog.temporaryViews);
		catalog.relations.forEach((name, relation) -> {
			if (relation.view() && !name.equals(key)) {
				views.add(new Definition(name.schema(), name.name(), relation.sql()));
			}
		});
		views.sort(java.util.Comparator.comparing(Definition::schema).thenComparing(Definition::name));
		return MigrationModelViewReferences.dependents(new Definition(key.schema(), key.name(), null), views,
				catalog.database, DuckDbModelCatalog::fold);
	}

	private MigrationModelRebuildPlan rebuildPlan(final DuckDbModelCatalog catalog, final MigrationModel model,
			final List<MigrationModel> models, final Set<Key> alreadyBuilt) {
		final Key key = catalog.key(model.schemaName(), model.name());
		final Set<Key> pending = new HashSet<>(keys(catalog, models));
		pending.removeAll(alreadyBuilt);
		final List<String> refusals = new ArrayList<>();
		for (final var foreignKey : catalog.foreignKeys) {
			if (foreignKey.parent().equals(key)) {
				refusals.add("foreign key of " + foreignKey.child() + " references it");
			}
		}
		return new MigrationModelRebuildPlan(relation(model),
				views(catalog, model).stream()
						.filter(view -> !catalog.temporaryViews.contains(view)
								&& pending.contains(Key.of(view.schema(), view.name())))
						.map(view -> qualified(view.schema(), view.name())).toList(),
				catalog.attached.getOrDefault(key, List.of()), refusals);
	}

	/**
	 * With rebuildStructure, compares the output with the one before the build. A
	 * change found only now, such as other columns of an undeclared table, is
	 * checked like a known one; the caller rolls back when it is refused.
	 */
	private void track(final Connection connection, final MigrationModel model) throws SQLException {
		if (tracked == null || active != connection) {
			return;
		}
		final Key key = tracked.key(model.schemaName(), model.name());
		final var before = tracked.relations.get(key);
		final var after = tracked.refresh(connection, key);
		if (before != null && after != null
				&& (before.view() != after.view() || !before.structure().equals(after.structure()))) {
			final var plan = rebuildPlan(tracked, model, selected, built);
			plan.requireAllowed();
			notes.put(key, plan
					.describe(before.view() != after.view() ? "output kind changed" : "columns, types or keys changed")
					.replaceFirst("^rebuild ", "rebuilt ") + affected(tracked, model, plan));
		}
		built.add(key);
	}

	@Override
	public String buildNote(final MigrationModel model) {
		return tracked == null ? null : notes.get(tracked.key(model.schemaName(), model.name()));
	}

	/**
	 * Runs a step in the run transaction. REPLACE deletes the rows, or creates
	 * tables with foreign keys among them again, because DuckDB cannot delete
	 * referenced rows there. DuckDB has no savepoints, so the caller's rollback of
	 * the run is what undoes a failed step.
	 */
	@Override
	public JdbcTreeDataExecutionResult buildTreeStep(final Connection connection, final MigrationTreeStep step,
			final TreeStepWork work) throws SQLException {
		if (active != connection || connection.getAutoCommit() || !stepTables.containsKey(step.name())) {
			throw new IllegalStateException(
					"Call beginRun with tree step " + step.name() + " in the owning transaction before building it");
		}
		if (step.replacement() == MigrationTreeStep.Replacement.REPLACE) {
			// The run itself can have changed the catalog since beginRun: check again.
			final DuckDbModelCatalog catalog = DuckDbModelCatalog.read(connection);
			empty(connection, catalog, DuckDbModelTreeSteps.check(catalog, List.of(step), Set.of()).get(step.name()));
		}
		return work.run();
	}

	/** Removes every row of the tables, given children first. */
	private void empty(final Connection connection, final DuckDbModelCatalog catalog, final List<Key> tables)
			throws SQLException {
		final Set<Key> recreated = DuckDbModelTreeSteps.recreated(catalog, tables);
		final List<Key> order = tables.stream().filter(recreated::contains).toList();
		final List<String> create = order.isEmpty() ? List.of()
				: DuckDbModelTreeSteps.createStatements(connection, catalog, order, this::identifier);
		for (final Key table : tables) {
			execute(connection, (recreated.contains(table) ? "DROP TABLE " : "DELETE FROM ")
					+ qualified(table.schema(), table.name()), Map.of());
		}
		if (order.isEmpty()) {
			return;
		}
		try (var statement = connection.createStatement()) {
			for (final String sql : create) {
				// DuckDB's own text, which must not be read as a sqlapp template.
				statement.execute(sql);
			}
		}
		final DuckDbModelCatalog after = DuckDbModelCatalog.read(connection);
		for (final Key table : order) {
			if (!catalog.relations.get(table).equals(after.relations.get(table))
					|| !java.util.Objects.equals(catalog.attached.get(table), after.attached.get(table))) {
				throw new IllegalStateException("REPLACE could not create " + table
						+ " again with the same definition; the run is rolled back");
			}
		}
	}

	@Override
	public void materialize(final Connection connection, final MigrationModel model, final String selectSql)
			throws SQLException {
		build(connection, model, selectSql);
		track(connection, model);
	}

	private void build(final Connection connection, final MigrationModel model, final String selectSql)
			throws SQLException {
		final String relation = relation(model);
		if (model.schemaName() != null) {
			execute(connection, "CREATE SCHEMA IF NOT EXISTS " + identifier(model.schemaName()), Map.of());
		}
		// CREATE OR REPLACE cannot change an existing relation between table and view.
		if (model.hasDeclaredColumns()) {
			materializeDeclared(connection, model, relation, selectSql, model.parameters());
			return;
		}
		final String existing = existingType(connection, model);
		final boolean table = model.materialization() == MigrationModel.Materialization.TABLE;
		if (existing != null) {
			final boolean existingView = "VIEW".equalsIgnoreCase(existing);
			if (table && existingView) {
				execute(connection, "DROP VIEW " + relation, Map.of());
			} else if (!table && !existingView) {
				execute(connection, "DROP TABLE " + relation, Map.of());
			}
		}
		execute(connection, "CREATE OR REPLACE " + (table ? "TABLE " : "VIEW ") + relation + " AS\n" + selectSql,
				model.parameters());
	}

	/** DuckDB error kinds whose messages describe the SQL or catalog, not rows. */
	private static final java.util.Set<String> SQL_ONLY_ERRORS = java.util.Set.of("Parser Error", "Syntax Error",
			"Catalog Error", "Binder Error", "Not implemented Error", "Permission Error", "Dependency Error");
	private static final java.util.regex.Pattern ERROR_KIND = java.util.regex.Pattern
			.compile("^(?:[A-Za-z]+ )*?([A-Z][A-Za-z]*(?: [A-Za-z]+)* Error):");

	/**
	 * Keeps parser, catalog, binder and dependency messages, which quote the SQL or
	 * name database objects only; other kinds, such as conversion and constraint errors, are reduced to their kind.
	 */
	@Override
	public String describeFailure(final SQLException failure) {
		final String message = failure.getMessage();
		final var matcher = message == null ? null : ERROR_KIND.matcher(message);
		if (matcher == null || !matcher.find()) {
			return dev.sqlapp.jdbc.transform.MigrationModelFailures.category(failure, null);
		}
		final String kind = matcher.group(1);
		if (SQL_ONLY_ERRORS.contains(kind)) {
			return message.length() > 2000 ? message.substring(0, 2000) + "..." : message;
		}
		return dev.sqlapp.jdbc.transform.MigrationModelFailures.category(failure, kind);
	}

	@Override
	public IncrementalState incrementalState(final Connection connection, final MigrationModel model)
			throws SQLException {
		final String existing = existingType(connection, model);
		if (existing == null) {
			return new IncrementalState(false, null);
		}
		if (!"BASE TABLE".equalsIgnoreCase(existing)) {
			return new IncrementalState(true, null);
		}
		try (var statement = connection.prepareStatement(COMMENT_SQL)) {
			statement.setString(1, model.schemaName());
			statement.setString(2, model.name());
			try (var resultSet = statement.executeQuery()) {
				final String comment = resultSet.next() ? resultSet.getString(1) : null;
				return new IncrementalState(true,
						comment != null && comment.startsWith(FINGERPRINT_PREFIX)
								&& comment.length() > FINGERPRINT_PREFIX.length()
										? comment.substring(FINGERPRINT_PREFIX.length())
										: null);
			}
		}
	}

	/**
	 * Builds the table from all rows, or merges the new rows into it by primary
	 * key: NULL and duplicated keys and values that the declared types would change
	 * are rejected on the same staged rows that are merged. The lineage fingerprint
	 * is written as the table comment in the same transaction.
	 */
	@Override
	public void materializeIncremental(final Connection connection, final MigrationModel model, final String selectSql,
			final boolean incremental, final String fingerprint) throws SQLException {
		final String relation = relation(model);
		if (model.schemaName() != null) {
			execute(connection, "CREATE SCHEMA IF NOT EXISTS " + identifier(model.schemaName()), Map.of());
		}
		final Map<String, Object> parameters = new java.util.HashMap<>(model.parameters());
		parameters.put(MigrationModel.INCREMENTAL_PARAMETER, incremental);
		if (incremental) {
			stage(connection, model, selectSql, parameters);
			try {
				checkKeys(connection, model);
				execute(connection, upsert(model, relation), Map.of());
			} catch (final SQLException | RuntimeException e) {
				dropStageAfter(connection, e);
				throw e;
			}
			dropStage(connection);
		} else {
			materializeDeclared(connection, model, relation, selectSql, parameters);
		}
		execute(connection,
				"COMMENT ON TABLE " + relation + " IS '" + (FINGERPRINT_PREFIX + fingerprint).replace("'", "''") + "'",
				Map.of());
		track(connection, model);
	}

	/** Stages the query result once and checks its columns and conversions. */
	private void stage(final Connection connection, final MigrationModel model, final String selectSql,
			final Map<String, Object> parameters) throws SQLException {
		execute(connection,
				"CREATE OR REPLACE TEMP TABLE " + STAGE + " AS\nSELECT * FROM (\n" + selectSql + "\n) AS model_result",
				parameters);
		try {
			final Map<String, String> resultTypes = resultTypes(connection);
			dev.sqlapp.jdbc.transform.MigrationModelOutputColumns.validate(model, new ArrayList<>(resultTypes.keySet()),
					false);
			checkLosslessConversion(connection, model, resultTypes);
		} catch (final SQLException | RuntimeException e) {
			dropStageAfter(connection, e);
			throw e;
		}
	}

	/** Rejects NULL and duplicated primary keys among the staged rows. */
	private void checkKeys(final Connection connection, final MigrationModel model) throws SQLException {
		final List<String> keys = model.primaryKey().stream().map(this::identifier).toList();
		final String keyList = String.join(", ", keys);
		final String sql = "SELECT (SELECT count(*) FROM " + STAGE + " WHERE "
				+ keys.stream().map(key -> key + " IS NULL").collect(Collectors.joining(" OR "))
				+ "), (SELECT count(*) FROM (SELECT " + keyList + " FROM " + STAGE + " WHERE "
				+ keys.stream().map(key -> key + " IS NOT NULL").collect(Collectors.joining(" AND ")) + " GROUP BY "
				+ keyList + " HAVING count(*) > 1) AS duplicated)";
		try (var statement = connection.createStatement(); var resultSet = statement.executeQuery(sql)) {
			resultSet.next();
			final long nulls = resultSet.getLong(1);
			final long duplicated = resultSet.getLong(2);
			if (nulls > 0 || duplicated > 0) {
				throw new IllegalArgumentException(
						"New rows of incremental model " + model.name() + " cannot be merged by primary key "
								+ model.primaryKey() + ": " + nulls + " rows with a NULL key, " + duplicated
								+ " duplicated keys. Make the model SQL return one row per key.");
			}
		}
	}

	private String upsert(final MigrationModel model, final String relation) {
		final String columns = model.columns().stream().map(column -> identifier(column.name()))
				.collect(Collectors.joining(", "));
		final List<String> updates = model.columns().stream()
				.filter(column -> model.primaryKey().stream().noneMatch(key -> key.equalsIgnoreCase(column.name())))
				.map(column -> identifier(column.name()) + " = EXCLUDED." + identifier(column.name())).toList();
		return "INSERT INTO " + relation + " (" + columns + ")\nSELECT " + columns + " FROM " + STAGE
				+ "\nON CONFLICT ("
				+ model.primaryKey().stream().map(this::identifier).collect(Collectors.joining(", ")) + ") DO "
				+ (updates.isEmpty() ? "NOTHING" : "UPDATE SET " + String.join(", ", updates));
	}

	private void dropStageAfter(final Connection connection, final Exception failure) {
		// A failed statement can abort the transaction; keep the original error.
		try {
			dropStage(connection);
		} catch (final SQLException dropFailure) {
			failure.addSuppressed(dropFailure);
		}
	}

	private void materializeDeclared(final Connection connection, final MigrationModel model, final String relation,
			final String selectSql, final Map<String, Object> parameters) throws SQLException {
		// The query runs once; the checked rows are the inserted rows.
		stage(connection, model, selectSql, parameters);
		try {
			final String existing = existingType(connection, model);
			if (existing != null) {
				execute(connection, ("VIEW".equalsIgnoreCase(existing) ? "DROP VIEW " : "DROP TABLE ") + relation,
						Map.of());
			}
			execute(connection, createTable(model, relation), Map.of());
			final String columns = model.columns().stream().map(column -> identifier(column.name()))
					.collect(Collectors.joining(", "));
			execute(connection, "INSERT INTO " + relation + " (" + columns + ")\nSELECT " + columns + " FROM " + STAGE,
					Map.of());
		} catch (final SQLException | RuntimeException e) {
			dropStageAfter(connection, e);
			throw e;
		}
		dropStage(connection);
	}

	private void dropStage(final Connection connection) throws SQLException {
		execute(connection, "DROP TABLE IF EXISTS " + STAGE, Map.of());
	}

	/** Column names and DuckDB types of the staged query result, in order. */
	private static Map<String, String> resultTypes(final Connection connection) throws SQLException {
		final Map<String, String> types = new LinkedHashMap<>();
		try (var statement = connection.createStatement();
				var resultSet = statement.executeQuery("DESCRIBE " + STAGE)) {
			while (resultSet.next()) {
				types.put(resultSet.getString("column_name"), resultSet.getString("column_type"));
			}
		}
		return types;
	}

	/**
	 * Fails when casting a value to its declared type would change it: rounding,
	 * truncation, overflow or a failed conversion. A value is kept when casting it
	 * to the declared type and back gives the same value. Only counts are reported,
	 * never the values.
	 */
	private void checkLosslessConversion(final Connection connection, final MigrationModel model,
			final Map<String, String> resultTypes) throws SQLException {
		final List<MigrationModelColumn> checked = new ArrayList<>();
		final List<String> sourceTypes = new ArrayList<>();
		final StringBuilder sql = new StringBuilder("SELECT ");
		for (final MigrationModelColumn column : model.columns()) {
			final String sourceType = resultTypes.entrySet().stream()
					.filter(entry -> entry.getKey().equalsIgnoreCase(column.name())).map(Map.Entry::getValue)
					.findFirst().orElseThrow();
			final String declaredType = type(model, column);
			if (sourceType.equalsIgnoreCase(declaredType)) {
				continue;
			}
			final String name = identifier(column.name());
			final String cast = "TRY_CAST(" + name + " AS " + declaredType + ")";
			sql.append(checked.isEmpty() ? "" : ", ").append("count(*) FILTER (WHERE ").append(name)
					.append(" IS NOT NULL AND (").append(cast).append(" IS NULL OR TRY_CAST(").append(cast)
					.append(" AS ").append(sourceType).append(") IS DISTINCT FROM ").append(name).append("))");
			checked.add(column);
			sourceTypes.add(sourceType);
		}
		if (checked.isEmpty()) {
			return;
		}
		sql.append(" FROM ").append(STAGE);
		final List<String> failures = new ArrayList<>();
		try (var statement = connection.createStatement(); var resultSet = statement.executeQuery(sql.toString())) {
			resultSet.next();
			for (int i = 0; i < checked.size(); i++) {
				final long count = resultSet.getLong(i + 1);
				if (count > 0) {
					failures.add(checked.get(i).name() + " (" + count + " rows, " + sourceTypes.get(i) + " to "
							+ checked.get(i).typeText() + ")");
				}
			}
		}
		if (!failures.isEmpty()) {
			throw new IllegalArgumentException("Model " + model.name()
					+ " has values that change or fail when cast to the declared type: " + String.join(", ", failures)
					+ ". Convert them explicitly in the model SQL, for example with ROUND or CAST.");
		}
	}

	private String createTable(final MigrationModel model, final String relation) {
		final StringBuilder sql = new StringBuilder("CREATE TABLE ").append(relation).append(" (");
		for (int i = 0; i < model.columns().size(); i++) {
			final MigrationModelColumn column = model.columns().get(i);
			sql.append(i == 0 ? "\n  " : ",\n  ").append(identifier(column.name())).append(' ')
					.append(type(model, column));
			if (column.notNull()) {
				sql.append(" NOT NULL");
			}
			if (column.length() != null && column.dataType().isCharacter()) {
				sql.append(" CHECK (length(").append(identifier(column.name())).append(") <= ").append(column.length())
						.append(')');
			}
		}
		if (!model.primaryKey().isEmpty()) {
			sql.append(",\n  PRIMARY KEY (")
					.append(model.primaryKey().stream().map(this::identifier).collect(Collectors.joining(", ")))
					.append(')');
		}
		return sql.append("\n)").toString();
	}

	private String type(final MigrationModel model, final MigrationModelColumn column) {
		final DbDataType<?> type = dialect.getDbDataTypes().getDbType(column.dataType(), column.length());
		if (type == null) {
			throw new IllegalArgumentException("DuckDB has no type for " + column.typeText() + " of column "
					+ column.name() + " in model " + model.name());
		}
		final String definition = type
				.getColumnCreateDefinition(column.dataType().isCharacter() ? null : column.length(), column.scale());
		if (definition.contains("$")) {
			throw new IllegalArgumentException("Specify the precision of " + column.typeText() + " for column "
					+ column.name() + " in model " + model.name());
		}
		return definition;
	}

	private static String existingType(final Connection connection, final MigrationModel model) throws SQLException {
		try (var statement = connection.prepareStatement(EXISTING_TYPE_SQL)) {
			statement.setString(1, model.schemaName());
			statement.setString(2, model.name());
			try (var resultSet = statement.executeQuery()) {
				return resultSet.next() ? resultSet.getString(1) : null;
			}
		}
	}

	@Override
	protected String fileRelation(final MigrationModelSource source) {
		final String path = "'" + source.file().replace("'", "''") + "'";
		final String format = source.format() != null ? source.format().toLowerCase(Locale.ROOT)
				: extension(source.file());
		return switch (format) {
		case "parquet" -> "read_parquet(" + path + ")";
		case "csv" -> "read_csv(" + path + ")";
		case "tsv" -> "read_csv(" + path + ", delim = '\\t')";
		case "json", "jsonl", "ndjson" -> "read_json_auto(" + path + ")";
		default -> throw new IllegalArgumentException("Unsupported file format for source " + source.name() + ": "
				+ format + ". Specify format: parquet, csv, tsv or json.");
		};
	}

	private static String extension(final String file) {
		String name = file.toLowerCase(Locale.ROOT);
		for (final String compression : new String[] { ".gz", ".zst" }) {
			if (name.endsWith(compression)) {
				name = name.substring(0, name.length() - compression.length());
			}
		}
		final int dot = name.lastIndexOf('.');
		return dot < 0 ? "" : name.substring(dot + 1);
	}
}
