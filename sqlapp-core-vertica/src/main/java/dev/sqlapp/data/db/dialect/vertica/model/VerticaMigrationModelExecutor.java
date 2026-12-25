/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.vertica.model.VerticaModelCatalog.Key;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelUnitTestDefinition;
import dev.sqlapp.jdbc.transform.AbstractMigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelOutputColumns;
import dev.sqlapp.jdbc.transform.MigrationModelQuery;
import dev.sqlapp.jdbc.transform.MigrationModelStages;
import dev.sqlapp.jdbc.transform.MigrationModelTransactions;
import dev.sqlapp.jdbc.sql.SqlParser;

/**
 * Vertica 25.1+ models (sqlapp Transform). Vertica commits the open transaction
 * before and after every DDL statement, so a run cannot be one transaction: the
 * Runner uses auto-commit, each DDL statement commits, and the rows and lineage
 * of each model are published in one model-owned DML transaction. A later
 * failure leaves earlier models published.
 * <ul>
 * <li>Every output carries a management marker in its comment, written when
 * sqlapp creates it; CREATE OR REPLACE VIEW drops the comment of a view, so the
 * marker is written again after each replacement. Lineage lives in a
 * {@value #STATE} table in the schema of the output and is changed with the
 * rows.</li>
 * <li>A compatible existing table keeps the relation, its projections, grants
 * and dependent views; its rows are replaced by DELETE and INSERT, or merged on
 * the primary key, from a result frozen in a local temporary table. A changed
 * structure, a view whose existing columns would change and a kind change are
 * refused before any DDL.</li>
 * <li>sqlapp takes no locks between runs: callers coordinate writers of the
 * outputs. A lockTimeout bounds lock waits with
 * {@code ALTER SESSION SET LockTimeout} while a model is built; the session
 * value is restored afterwards.</li>
 * </ul>
 * Create one executor per run, as the shared Runner does.
 */
public final class VerticaMigrationModelExecutor extends AbstractMigrationModelExecutor {
	/** Lineage of incremental outputs, one per schema; reserved as a model name. */
	public static final String STATE = "SQLAPP_TRANSFORM_STATE";
	static final String TABLE_PREFIX = "sqlapp-vertica-table:1";
	static final String VIEW_PREFIX = "sqlapp-vertica-view:1";
	static final String STATE_MARKER = "sqlapp-vertica-state:1";
	private static final String OWNER = "OWNER_ID", FINGERPRINT = "FINGERPRINT";
	/** Lineage text kept in the state table, such as {@code sha256:<hex>}. */
	static final Pattern LINEAGE = Pattern.compile("[A-Za-z0-9_:-]{1,128}");
	/** Longest VARCHAR and VARBINARY in bytes. */
	static final int MAX_BYTES = 65000;
	/** Longest LONG VARCHAR and LONG VARBINARY in bytes. */
	static final int MAX_LONG_BYTES = 32000000;
	static final int MAX_PRECISION = 1024;
	/** Vertica rejects names longer than 128 bytes. */
	static final int MAX_IDENTIFIER_BYTES = 128;
	private static final Set<DataType> TYPES = EnumSet.of(DataType.BOOLEAN, DataType.BIGINT, DataType.DOUBLE,
			DataType.DECIMAL, DataType.NUMERIC, DataType.CHAR, DataType.VARCHAR, DataType.LONGVARCHAR, DataType.BINARY,
			DataType.VARBINARY, DataType.LONGVARBINARY, DataType.DATE, DataType.TIME, DataType.TIMESTAMP,
			DataType.TIME_WITH_TIMEZONE, DataType.TIMESTAMP_WITH_TIMEZONE);
	private static final Set<DataType> FLOATS = EnumSet.of(DataType.REAL, DataType.FLOAT, DataType.DOUBLE);
	/** Declared types Vertica stores as another type without loss. */
	private static final Map<DataType, DataType> ALIASES = Map.of(DataType.TINYINT, DataType.BIGINT, DataType.SMALLINT,
			DataType.BIGINT, DataType.INT, DataType.BIGINT, DataType.REAL, DataType.DOUBLE, DataType.FLOAT,
			DataType.DOUBLE);

	/** Parsed table or view marker; owner is null for views. */
	record Marker(boolean view, String id, String owner) {
		String text() {
			return (view ? VIEW_PREFIX : TABLE_PREFIX) + " id=" + id + (owner == null ? "" : " owner=" + owner);
		}

		/** @return the marker, or null when the comment is not one of this format */
		static Marker parse(String comment) {
			if (comment == null)
				return null;
			boolean view = comment.startsWith(VIEW_PREFIX + " ");
			if (!view && !comment.startsWith(TABLE_PREFIX + " "))
				return null;
			Map<String, String> values = new HashMap<>();
			for (String part : comment.substring((view ? VIEW_PREFIX : TABLE_PREFIX).length() + 1).split(" ")) {
				int eq = part.indexOf('=');
				if (eq <= 0 || values.put(part.substring(0, eq), part.substring(eq + 1)) != null)
					return null;
			}
			Set<String> keys = view ? Set.of("id") : Set.of("id", "owner");
			if (!values.keySet().equals(keys))
				return null;
			if (!view)
				try {
					if (!UUID.fromString(values.get("owner")).toString().equals(values.get("owner")))
						return null;
				} catch (IllegalArgumentException invalid) {
					return null;
				}
			return new Marker(view, values.get("id"), values.get("owner"));
		}

		/**
		 * Stable identity of an output: base64url SHA-256 of its schema and name in
		 * lower case, as Vertica compares them.
		 */
		static String id(Key key) {
			try {
				return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256")
						.digest((key.schema() + "\u0000" + key.name()).getBytes(StandardCharsets.UTF_8)));
			} catch (NoSuchAlgorithmException impossible) {
				throw new IllegalStateException(impossible);
			}
		}
	}

	/** What the catalog says about an existing relation. */
	record Output(String schema, String name, boolean view, String comment, List<String> unsafe,
			List<String> primaryKey) {
	}

	private Connection validatedConnection;
	private final Set<MigrationModel> validatedModels = new HashSet<>();
	/** Relations looked up by key; a mapped null means none exists. */
	private final Map<Key, Output> outputs = new HashMap<>();
	/** Lineage by schema key and owner. */
	private final Map<String, Map<String, String>> fingerprints = new HashMap<>();
	private String currentSchema;
	private Integer lockTimeoutSeconds;

	public VerticaMigrationModelExecutor(Dialect dialect) {
		super(dialect);
	}

	@Override
	public boolean supportsTransactions() {
		return false;
	}

	@Override
	public String describeFailure(SQLException failure) {
		return failure instanceof VerticaModelPublicationException ? failure.getMessage()
				: super.describeFailure(failure);
	}

	@Override
	public String identifier(String name) {
		String bare = dialect.unquote(name);
		if (bare.getBytes(StandardCharsets.UTF_8).length > MAX_IDENTIFIER_BYTES)
			throw new IllegalArgumentException(
					"Vertica model identifiers must fit " + MAX_IDENTIFIER_BYTES + " bytes: " + name);
		return super.identifier(name);
	}

	/** The model schema, or the current schema of the connection once validated. */
	@Override
	public String relation(MigrationModel model) {
		return qualified(schemaOf(model), model.name());
	}

	private String schemaOf(MigrationModel model) {
		return model.schemaName() == null ? currentSchema : dialect.unquote(model.schemaName());
	}

	private Key key(MigrationModel model) {
		return Key.of(schemaOf(model), dialect.unquote(model.name()));
	}

	/** Vertica has no VALUES table constructor; a SELECT needs no FROM. */
	@Override
	public String fixtureRelation(MigrationModelUnitTestDefinition.Fixture fixture) {
		return unionFixtureRelation(fixture);
	}

	@Override
	public String predicateNotTrue(String expression) {
		return "CASE WHEN (" + expression + ") THEN 0 ELSE 1 END = 1";
	}

	// ---------------------------------------------------------------- catalog

	/** Read-only checks of the connection, models and existing outputs. */
	@Override
	public void validateModels(Connection connection, List<MigrationModel> models) throws SQLException {
		validateStorage(models);
		validatedConnection = null;
		validatedModels.clear();
		outputs.clear();
		fingerprints.clear();
		if (!connection.getAutoCommit())
			throw new IllegalArgumentException("Vertica model execution requires auto-commit: Vertica commits the"
					+ " open transaction with every DDL statement");
		readContext(connection);
		for (var model : models) {
			if (STATE.equalsIgnoreCase(dialect.unquote(model.name())))
				throw new IllegalArgumentException("Reserved Vertica Transform relation: " + STATE);
			relation(model);
			if (model.materialization() == MigrationModel.Materialization.VIEW && !model.parameters().isEmpty())
				throw new IllegalArgumentException("Vertica VIEW models require parameter-free SQL: " + model.name());
			for (var column : model.columns()) {
				validateType(declared(new Column(column.name()).setDataType(column.dataType())
						.setLength(column.length()).setScale(column.scale())));
				if (FLOATS.contains(column.dataType())
						&& model.primaryKey().stream().anyMatch(key -> key.equalsIgnoreCase(column.name())))
					throw new IllegalArgumentException(
							"Vertica Transform does not support floating-point primary keys: " + column.name());
			}
		}
		if (models.isEmpty())
			return;
		var keys = new LinkedHashSet<Key>();
		var schemas = new LinkedHashSet<String>();
		for (var model : models) {
			keys.add(key(model));
			schemas.add(schemaOf(model));
		}
		for (String schema : schemas)
			keys.add(Key.of(schema, STATE));
		for (Key key : keys)
			outputs.put(key, null);
		outputs.putAll(VerticaModelCatalog.read(connection, List.copyOf(keys)));
		List<String> problems = new ArrayList<>();
		var seen = new HashSet<Key>();
		for (var model : models) {
			if (!seen.add(key(model)))
				problems.add(relation(model) + " is the output of more than one model");
			Output output = outputs.get(key(model));
			if (output != null) {
				String problem = problem(model, output);
				if (problem != null)
					problems.add(problem);
			}
		}
		List<Output> states = new ArrayList<>();
		for (String schema : schemas) {
			Output state = outputs.get(Key.of(schema, STATE));
			if (state == null)
				continue;
			if (state.view() || !STATE_MARKER.equals(state.comment()) || !state.unsafe().isEmpty() || !state
					.primaryKey().stream().map(k -> k.toUpperCase(Locale.ROOT)).toList().equals(List.of(OWNER)))
				problems.add(qualified(state.schema(), state.name())
						+ " is not the lineage table of sqlapp Transform; move it aside, since the name is reserved");
			else
				states.add(state);
		}
		if (!problems.isEmpty()) {
			outputs.clear();
			throw new IllegalArgumentException(
					"Existing outputs cannot be used by sqlapp Transform; nothing was changed:" + problems.stream()
							.distinct().map(p -> System.lineSeparator() + "  " + p).collect(Collectors.joining()));
		}
		readFingerprints(connection, states);
		validatedConnection = connection;
		validatedModels.addAll(models);
	}

	/** One query for the lineage tables of every schema of the run. */
	private void readFingerprints(Connection connection, List<Output> states) throws SQLException {
		if (states.isEmpty())
			return;
		String sql = states.stream()
				.map(state -> "SELECT '" + state.schema().toLowerCase(Locale.ROOT).replace("'", "''") + "', "
						+ identifier(OWNER) + ", " + identifier(FINGERPRINT) + " FROM "
						+ qualified(state.schema(), state.name()))
				.collect(Collectors.joining(" UNION ALL "));
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
			while (rows.next())
				fingerprints.computeIfAbsent(rows.getString(1), k -> new HashMap<>()).put(rows.getString(2),
						rows.getString(3));
		}
	}

	private void readContext(Connection connection) throws SQLException {
		var metadata = connection.getMetaData();
		int major = metadata.getDatabaseMajorVersion(), minor = metadata.getDatabaseMinorVersion();
		if (major < 25 || major == 25 && minor < 1)
			throw new IllegalArgumentException(
					"sqlapp Transform on Vertica requires Vertica 25.1 or later; the server is "
							+ metadata.getDatabaseProductVersion());
		if (connection.isReadOnly())
			throw new IllegalArgumentException("Vertica Transform requires a writable JDBC connection");
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT CURRENT_SCHEMA()")) {
			currentSchema = rows.next() ? rows.getString(1) : null;
		}
		if (currentSchema == null || currentSchema.isEmpty())
			throw new IllegalArgumentException(
					"Vertica Transform needs a current schema: set the search_path of the connection");
	}

	/** Why an existing output must not be changed, or null. */
	private String problem(MigrationModel model, Output output) {
		String where = qualified(output.schema(), output.name());
		Marker marker = Marker.parse(output.comment());
		if (marker == null || marker.view() != output.view())
			return where + " exists but was not created by sqlapp Transform (no management marker)."
					+ " Keep, move or drop it after review; it is never taken over automatically";
		if (!marker.id().equals(Marker.id(Key.of(output.schema(), output.name()))))
			return where + " carries the marker of another relation; a renamed output is not taken over";
		if (!output.unsafe().isEmpty())
			return where + " has " + String.join(", ", output.unsafe())
					+ ", which sqlapp Transform does not support yet";
		boolean view = model.materialization() == MigrationModel.Materialization.VIEW;
		if (view != output.view())
			return where + ": it is a " + (output.view() ? "view" : "table") + " but model " + model.name()
					+ " builds a " + (view ? "view" : "table")
					+ "; Vertica Transform does not rebuild structure yet. Drop it after review to build it again";
		return null;
	}

	// ---------------------------------------------------------------- run

	@Override
	public void beginRun(Connection connection, List<MigrationModel> models, MigrationModelExecutionSettings settings)
			throws SQLException {
		if (settings.rebuildStructure())
			throw new IllegalArgumentException(
					"Structural rebuilds (rebuildStructure) are not supported on Vertica yet");
		if (settings.replacement() == MigrationModelExecutionSettings.Replacement.TRUNCATE)
			throw new IllegalArgumentException("Vertica commits TRUNCATE at once, so it cannot be published with the"
					+ " lineage; Transform replaces rows with DELETE. Set replacement to AUTO or DELETE");
		lockTimeoutSeconds = lockTimeoutSeconds(settings.lockTimeout());
		if (!connection.getAutoCommit())
			throw new IllegalArgumentException("Vertica Transform requires auto-commit; DDL is not transactional");
	}

	/** Whole seconds of a lock timeout, or null for the session value. */
	static Integer lockTimeoutSeconds(Duration timeout) {
		if (timeout == null)
			return null;
		if (timeout.toNanos() % 1_000_000_000L != 0 || timeout.getSeconds() < 1
				|| timeout.getSeconds() > Integer.MAX_VALUE)
			throw new IllegalArgumentException(
					"Vertica LockTimeout is set in whole seconds; use a lockTimeout of at least 1 second: " + timeout);
		return (int) timeout.getSeconds();
	}

	private Output require(Connection connection, MigrationModel model) throws SQLException {
		if (!connection.getAutoCommit() || validatedConnection != connection || !validatedModels.contains(model))
			validateModels(connection, List.of(model));
		return outputs.get(key(model));
	}

	// ---------------------------------------------------------------- build

	@Override
	public IncrementalState incrementalState(Connection connection, MigrationModel model) throws SQLException {
		Output output = require(connection, model);
		if (output == null)
			return new IncrementalState(false, null);
		Marker marker = Marker.parse(output.comment());
		return new IncrementalState(true, marker == null || marker.owner() == null ? null
				: fingerprints.getOrDefault(key(model).schema(), Map.of()).get(marker.owner()));
	}

	@Override
	public void materialize(Connection connection, MigrationModel model, String selectSql) throws SQLException {
		Output output = require(connection, model);
		if (model.isIncremental())
			throw new IllegalArgumentException(
					"Use materializeIncremental with lineage for Vertica incremental models");
		validatedModels.remove(model);
		withLockTimeout(connection, relation(model), () -> {
			if (model.materialization() == MigrationModel.Materialization.VIEW)
				buildView(connection, model, output, selectSql);
			else
				buildTable(connection, model, output, selectSql, false, null);
		});
	}

	@Override
	public void materializeIncremental(Connection connection, MigrationModel model, String selectSql,
			boolean incremental, String fingerprint) throws SQLException {
		Output output = require(connection, model);
		if (!model.isIncremental())
			throw new IllegalArgumentException("Expected a Vertica incremental model");
		if (fingerprint == null || !LINEAGE.matcher(fingerprint).matches())
			throw new IllegalArgumentException("Vertica lineage must be 1 to 128 letters, digits, '_', '-' or ':'");
		if (incremental && !fingerprint.equals(incrementalState(connection, model).fingerprint()))
			throw new IllegalArgumentException(
					"Vertica incremental lineage is missing or changed; use fullRefresh: " + model.name());
		validatedModels.remove(model);
		withLockTimeout(connection, relation(model),
				() -> buildTable(connection, model, output, selectSql, incremental, fingerprint));
	}

	@FunctionalInterface
	private interface Build {
		void run() throws SQLException;
	}

	/**
	 * Bounds lock waits of one build. The Runner calls no endRun for an auto-commit
	 * run, so the session value is restored after each model.
	 */
	private void withLockTimeout(Connection connection, String target, Build build) throws SQLException {
		if (lockTimeoutSeconds == null) {
			build.run();
			return;
		}
		String saved = null;
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT current_value, current_level FROM"
						+ " v_monitor.configuration_parameters WHERE parameter_name = 'LockTimeout'")) {
			if (rows.next() && "SESSION".equalsIgnoreCase(rows.getString(2)))
				saved = rows.getString(1).trim();
		}
		if (saved != null && !saved.matches("\\d+"))
			throw new IllegalStateException("Unexpected session LockTimeout value: " + saved);
		statement(connection, "ALTER SESSION SET LockTimeout = " + lockTimeoutSeconds);
		Throwable failure = null;
		try {
			build.run();
		} catch (SQLException | RuntimeException problem) {
			failure = problem;
			throw problem;
		} finally {
			try {
				statement(connection, saved == null ? "ALTER SESSION CLEAR PARAMETER LockTimeout"
						: "ALTER SESSION SET LockTimeout = " + saved);
			} catch (SQLException restore) {
				if (failure != null)
					failure.addSuppressed(restore);
				else
					throw new VerticaModelPublicationException(
							VerticaModelPublicationException.Outcome.PUBLISHED_CONNECTION_RESTORE_FAILED, target,
							restore);
			}
		}
	}

	/**
	 * Vertica commits CREATE OR REPLACE VIEW at once and drops the comment of the
	 * view, so the new columns are compared with the existing view before any DDL
	 * and the marker is written again.
	 */
	private void buildView(Connection connection, MigrationModel model, Output output, String selectSql)
			throws SQLException {
		String query;
		try (var evaluated = SqlParser.getInstance().parse(dialect, selectSql).eval(new ParametersContext())) {
			if (!evaluated.getBindParameters().isEmpty())
				throw new IllegalArgumentException("Vertica VIEW models require parameter-free SQL: " + model.name());
			query = MigrationModelQuery.select(dialect, evaluated.getSql());
		} catch (java.io.IOException failure) {
			throw new SQLException("Could not close Vertica query parameters", failure);
		}
		String relation = relation(model);
		if (output != null) {
			List<String> before = VerticaModelCatalog.shape(connection, "SELECT * FROM " + relation, false);
			List<String> after = VerticaModelCatalog.shape(connection, query, false);
			if (after.size() < before.size() || !after.subList(0, before.size()).equals(before))
				throw new IllegalArgumentException(relation + ": view model " + model.name() + " changes the names,"
						+ " types or order of existing columns " + before + " to " + after
						+ "; Vertica Transform does not rebuild views yet, and nothing was changed");
		}
		statement(connection,
				(output == null ? "CREATE VIEW " : "CREATE OR REPLACE VIEW ") + relation + " AS\n" + query);
		String marker = new Marker(true, Marker.id(key(model)), null).text();
		try {
			comment(connection, "VIEW", relation, marker);
		} catch (SQLException lost) {
			throw new SQLException("View " + relation + " was " + (output == null ? "created" : "replaced")
					+ " but its management marker could not be written, so later runs refuse it. After review run:"
					+ " COMMENT ON VIEW " + relation + " IS '" + marker + "'", lost);
		}
	}

	private void buildTable(Connection connection, MigrationModel model, Output output, String selectSql,
			boolean incremental, String fingerprint) throws SQLException {
		List<String> stages = new ArrayList<>();
		Throwable failure = null;
		boolean published = false;
		String target = relation(model);
		try {
			Map<String, Object> parameters = new HashMap<>(model.parameters());
			if (model.isIncremental())
				parameters.put(MigrationModel.INCREMENTAL_PARAMETER, incremental);
			var values = new ParametersContext();
			values.putAll(parameters);
			Table source;
			String raw = stageName();
			try (var evaluated = SqlParser.getInstance().parse(dialect, selectSql).eval(values)) {
				var types = evaluated.getBindParameters().stream().flatMap(holder -> holder.stream())
						.map(parameter -> parameterType(parameter.getValue())).toList();
				String query = MigrationModelQuery
						.parameterCasts(MigrationModelQuery.select(dialect, evaluated.getSql()), types);
				try (var prepared = connection.prepareStatement(query)) {
					source = MigrationModelStages.describe(dialect, prepared.getMetaData());
				}
				for (var column : source.getColumns())
					validateType(column);
				declare(connection, raw, source.getColumns(), false);
				stages.add(raw);
				String columns = source.getColumns().stream().map(c -> identifier(c.getName()))
						.collect(Collectors.joining(", "));
				try (var statement = connection
						.prepareStatement("INSERT INTO " + raw + " (" + columns + ")\n" + query)) {
					prepareParameters(evaluated);
					evaluated.setBind(statement);
					statement.execute();
				}
			} catch (java.io.IOException problem) {
				throw new SQLException("Could not close Vertica stage parameters", problem);
			}
			MigrationModelOutputColumns.validate(model, source.getColumns().stream().map(Column::getName).toList(),
					false);
			Table desired = desired(model, source);
			validateConversions(connection, model, source, desired, raw);
			List<String> keys = keys(desired);
			if (!keys.isEmpty())
				checkKeys(connection, model, source, keys, raw);
			String typed = stageName();
			declare(connection, typed, desired.getColumns(), true);
			stages.add(typed);
			String columns = desired.getColumns().stream().map(c -> identifier(c.getName()))
					.collect(Collectors.joining(", "));
			statement(connection, "INSERT INTO " + typed + " (" + columns + ") SELECT "
					+ desired.getColumns().stream()
							.map(c -> cast(c, identifier(MigrationModelStages.find(source, c.getName()).getName())))
							.collect(Collectors.joining(", "))
					+ " FROM " + raw);
			String owner;
			String schema = schemaOf(model);
			if (output == null) {
				owner = UUID.randomUUID().toString();
				if (fingerprint != null)
					ensureStateTable(connection, schema);
				createTable(connection, desired);
				comment(connection, "TABLE", target, new Marker(false, Marker.id(key(model)), owner).text());
			} else {
				owner = Marker.parse(output.comment()).owner();
				List<String> staged = VerticaModelCatalog.shape(connection, "SELECT * FROM " + typed, true),
						actual = VerticaModelCatalog.shape(connection, "SELECT * FROM " + target, true);
				if (!staged.equals(actual) || !lower(keys).equals(lower(output.primaryKey())))
					throw new IllegalArgumentException(target + ": model " + model.name() + " returns columns " + staged
							+ " with primary key " + keys + " but its table has " + actual + " with primary key "
							+ output.primaryKey() + "; Vertica Transform does not rebuild structure yet");
				if (fingerprint != null)
					ensureStateTable(connection, schema);
			}
			publish(connection, schema, target, typed, desired, keys, owner, incremental, fingerprint);
			published = true;
		} catch (SQLException | RuntimeException problem) {
			failure = problem;
			throw problem;
		} finally {
			// DROP is DDL and commits: never while a publication's rollback is
			// unconfirmed.
			boolean safe = false;
			try {
				safe = connection.getAutoCommit();
			} catch (SQLException inspection) {
				if (failure != null)
					failure.addSuppressed(inspection);
			}
			SQLException cleanupFailure = null;
			if (safe)
				for (int i = stages.size() - 1; i >= 0; i--)
					try {
						statement(connection, "DROP TABLE IF EXISTS " + stages.get(i));
					} catch (SQLException cleanup) {
						if (failure != null)
							failure.addSuppressed(cleanup);
						else if (cleanupFailure == null)
							cleanupFailure = cleanup;
					}
			if (failure == null && cleanupFailure != null)
				throw published ? new VerticaModelPublicationException(
						VerticaModelPublicationException.Outcome.PUBLISHED_CLEANUP_FAILED, target, cleanupFailure)
						: cleanupFailure;
		}
	}

	private static Set<String> lower(List<String> names) {
		return names.stream().map(n -> n.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
	}

	private void publish(Connection connection, String schema, String target, String typed, Table desired,
			List<String> keys, String owner, boolean incremental, String fingerprint) throws SQLException {
		String columns = desired.getColumns().stream().map(c -> identifier(c.getName()))
				.collect(Collectors.joining(", "));
		String state = outputs.get(Key.of(schema, STATE)) != null ? qualified(schema, STATE) : null;
		MigrationModelTransactions.publish(connection, () -> {
			if (incremental)
				statement(connection, merge(target, typed, desired, keys));
			else {
				statement(connection, "DELETE FROM " + target);
				statement(connection,
						"INSERT INTO " + target + " (" + columns + ") SELECT " + columns + " FROM " + typed);
			}
			if (state != null) {
				try (var statement = connection
						.prepareStatement("DELETE FROM " + state + " WHERE " + identifier(OWNER) + " = ?")) {
					statement.setString(1, owner);
					statement.executeUpdate();
				}
				if (fingerprint != null)
					try (var statement = connection.prepareStatement("INSERT INTO " + state + " (" + identifier(OWNER)
							+ ", " + identifier(FINGERPRINT) + ") VALUES (?, ?)")) {
						statement.setString(1, owner);
						statement.setString(2, fingerprint);
						statement.executeUpdate();
					}
			}
		}, (outcome, cause) -> new VerticaModelPublicationException(
				VerticaModelPublicationException.Outcome.valueOf(outcome.name()), target, cause));
		var lineage = fingerprints.computeIfAbsent(schema.toLowerCase(Locale.ROOT), k -> new HashMap<>());
		if (fingerprint == null)
			lineage.remove(owner);
		else
			lineage.put(owner, fingerprint);
	}

	private void ensureStateTable(Connection connection, String schema) throws SQLException {
		Key key = Key.of(schema, STATE);
		if (outputs.get(key) != null)
			return;
		var table = new Table(STATE);
		table.setSchemaName(schema);
		table.setDialect(dialect);
		table.getColumns().add(new Column(OWNER).setDataType(DataType.VARCHAR).setLength(36L).setNotNull(true));
		table.getColumns().add(new Column(FINGERPRINT).setDataType(DataType.VARCHAR).setLength(128L).setNotNull(true));
		table.setPrimaryKey("PK_" + shortId(), table.getColumns().get(OWNER));
		createTable(connection, table);
		comment(connection, "TABLE", qualified(schema, STATE), STATE_MARKER);
		outputs.put(key, new Output(schema, STATE, false, STATE_MARKER, List.of(), List.of(OWNER)));
	}

	private Table desired(MigrationModel model, Table source) {
		var table = new Table(dialect.unquote(model.name()));
		table.setSchemaName(schemaOf(model));
		table.setDialect(dialect);
		if (model.hasDeclaredColumns())
			MigrationModelOutputColumns.populate(model, table);
		else
			for (var column : source.getColumns())
				table.getColumns().add(column.clone().setIdentity(false).setDefaultValue(null).setNullable(true));
		for (var column : table.getColumns())
			validateType(declared(column));
		if (!model.primaryKey().isEmpty()) {
			var key = model.primaryKey().stream().map(name -> MigrationModelStages.find(table, name))
					.toArray(Column[]::new);
			// Vertica makes primary key columns NOT NULL.
			for (var column : key)
				column.setNotNull(true);
			table.setPrimaryKey("PK_" + shortId(), key);
		}
		return table;
	}

	/** Declared types that Vertica stores as a wider type of the same kind. */
	static Column declared(Column column) {
		DataType alias = ALIASES.get(column.getDataType());
		if (alias != null)
			column.setDataType(alias).setLength((Number) null).setScale((Number) null);
		return column;
	}

	private static List<String> keys(Table table) {
		var key = table.getConstraints().getPrimaryKeyConstraint();
		return key == null ? List.of() : key.getColumns().stream().map(c -> c.getName()).toList();
	}

	/** Rejects NULL and duplicated primary keys among the staged rows. */
	private void checkKeys(Connection connection, MigrationModel model, Table source, List<String> keys, String raw)
			throws SQLException {
		List<String> names = keys.stream().map(key -> identifier(MigrationModelStages.find(source, key).getName()))
				.toList();
		String list = String.join(", ", names);
		String sql = "SELECT (SELECT COUNT(*) FROM " + raw + " WHERE "
				+ names.stream().map(n -> n + " IS NULL").collect(Collectors.joining(" OR "))
				+ "), (SELECT COUNT(*) FROM (SELECT " + list + " FROM " + raw + " WHERE "
				+ names.stream().map(n -> n + " IS NOT NULL").collect(Collectors.joining(" AND ")) + " GROUP BY " + list
				+ " HAVING COUNT(*) > 1) AS DUPLICATED)";
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
			rows.next();
			long nulls = rows.getLong(1), duplicated = rows.getLong(2);
			if (nulls > 0 || duplicated > 0)
				throw new IllegalArgumentException("Rows of model " + model.name() + " do not fit primary key " + keys
						+ ": " + nulls + " rows with a NULL key, " + duplicated
						+ " duplicated keys. Make the model SQL return one row per key.");
		}
	}

	private String merge(String target, String typed, Table desired, List<String> keys) {
		String on = keys.stream().map(key -> "T." + identifier(key) + " = S." + identifier(key))
				.collect(Collectors.joining(" AND "));
		var updates = desired.getColumns().stream().map(Column::getName).filter(name -> !keys.contains(name))
				.map(name -> identifier(name) + " = S." + identifier(name)).toList();
		String columns = desired.getColumns().stream().map(c -> identifier(c.getName()))
				.collect(Collectors.joining(", "));
		String values = desired.getColumns().stream().map(c -> "S." + identifier(c.getName()))
				.collect(Collectors.joining(", "));
		return "MERGE INTO " + target + " T USING " + typed + " S ON " + on
				+ (updates.isEmpty() ? "" : " WHEN MATCHED THEN UPDATE SET " + String.join(", ", updates))
				+ " WHEN NOT MATCHED THEN INSERT (" + columns + ") VALUES (" + values + ")";
	}

	/**
	 * Fails when casting a value to its output type would change it. Vertica
	 * truncates text and rounds numbers and times silently, so every value is cast
	 * back and compared; CHAR comparisons ignore trailing blanks, so byte lengths
	 * are compared too (CHARACTER_LENGTH does not take LONG VARCHAR). Text and
	 * binary lengths are bytes.
	 */
	private void validateConversions(Connection connection, MigrationModel model, Table source, Table desired,
			String stage) throws SQLException {
		var sql = new MigrationModelStages.SqlExpressions(this::cast, VerticaMigrationModelExecutor::different,
				expression -> "OCTET_LENGTH(" + expression + ")",
				expression -> "CAST(" + expression + " AS VARCHAR(64))",
				(column, expression) -> "OCTET_LENGTH(" + expression + ") > " + column.getLength());
		try {
			MigrationModelStages.validateConversions(connection, model, source, desired, stage, TYPES, this::identifier,
					(back, name) -> different(back, name) + " OR OCTET_LENGTH(" + back + ") <> OCTET_LENGTH(" + name
							+ ")",
					sql);
		} catch (SQLException e) {
			if (e.getSQLState() != null && e.getSQLState().startsWith("22"))
				throw new IllegalArgumentException("Model " + model.name() + " has values that do not fit its"
						+ " declared columns (" + e.getSQLState() + "); convert them explicitly in the model SELECT",
						e);
			throw e;
		}
	}

	static String different(String left, String right) {
		// Vertica rejects IS DISTINCT FROM inside aggregates and <=> for LONG types.
		return "(" + left + " <> " + right + " OR " + left + " IS NULL AND " + right + " IS NOT NULL OR " + left
				+ " IS NOT NULL AND " + right + " IS NULL)";
	}

	private void validateType(Column column) {
		if (!TYPES.contains(column.getDataType()))
			throw new IllegalArgumentException("Unsupported Vertica Transform type " + column.getDataType()
					+ " of column " + column.getName() + "; convert it explicitly in the model SELECT");
		if ((column.getDataType().isBinary() || column.getDataType().isCharacter()) && column.getLength() == null)
			throw new IllegalArgumentException(
					"Vertica text and binary model columns require an explicit length: " + column.getName());
		if (column.getLength() != null && column.getDataType() != DataType.LONGVARCHAR
				&& column.getDataType() != DataType.LONGVARBINARY
				&& (column.getDataType().isBinary() || column.getDataType().isCharacter())
				&& column.getLength() > MAX_BYTES)
			throw new IllegalArgumentException("Vertica " + column.getDataType() + " holds at most " + MAX_BYTES
					+ " bytes; declare LONGVARCHAR or LONGVARBINARY for column " + column.getName());
		identifier(column.getName());
		type(column);
	}

	String type(Column column) {
		String sql = dialect.createSqlBuilder().addTypeDefinition(column).toString().strip();
		if (sql.isEmpty() || sql.contains("$"))
			throw new IllegalArgumentException(
					"Specify the length or precision of Vertica model column " + column.getName());
		return sql;
	}

	private String cast(Column column, String expression) {
		return "CAST(" + expression + " AS " + type(column) + ")";
	}

	/**
	 * Type of a bound parameter, so that the statement can be prepared: Vertica
	 * cannot describe an untyped parameter.
	 */
	static String parameterType(Object value) {
		if (value == null)
			return "VARCHAR(1)";
		if (value instanceof CharSequence || value instanceof Character) {
			int bytes = value.toString().getBytes(StandardCharsets.UTF_8).length;
			if (bytes > MAX_LONG_BYTES)
				throw new IllegalArgumentException(
						"Vertica text model parameters hold at most " + MAX_LONG_BYTES + " bytes");
			return (bytes > MAX_BYTES ? "LONG VARCHAR(" : "VARCHAR(") + Math.max(1, bytes) + ")";
		}
		if (value instanceof byte[] bytes) {
			if (bytes.length > MAX_LONG_BYTES)
				throw new IllegalArgumentException(
						"Vertica binary model parameters hold at most " + MAX_LONG_BYTES + " bytes");
			return (bytes.length > MAX_BYTES ? "LONG VARBINARY(" : "VARBINARY(") + Math.max(1, bytes.length) + ")";
		}
		if (value instanceof Boolean)
			return "BOOLEAN";
		if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long)
			return "INTEGER";
		if (value instanceof Float || value instanceof Double)
			return "FLOAT";
		if (value instanceof java.math.BigDecimal decimal) {
			int scale = Math.max(0, decimal.scale());
			int precision = Math.max(1, Math.max(decimal.precision() - decimal.scale(), 1) + scale);
			if (precision > MAX_PRECISION)
				throw new IllegalArgumentException(
						"Vertica decimal model parameter exceeds precision " + MAX_PRECISION);
			return "NUMERIC(" + precision + "," + scale + ")";
		}
		if (value instanceof java.math.BigInteger integer) {
			int precision = Math.max(1, integer.abs().toString().length());
			if (precision > MAX_PRECISION)
				throw new IllegalArgumentException(
						"Vertica decimal model parameter exceeds precision " + MAX_PRECISION);
			return "NUMERIC(" + precision + ",0)";
		}
		if (value instanceof java.time.OffsetDateTime || value instanceof java.time.Instant)
			return "TIMESTAMPTZ";
		if (value instanceof java.sql.Timestamp || value instanceof java.time.LocalDateTime)
			return "TIMESTAMP";
		if (value instanceof java.sql.Date || value instanceof java.time.LocalDate)
			return "DATE";
		if (value instanceof java.sql.Time || value instanceof java.time.LocalTime)
			return "TIME";
		throw new IllegalArgumentException(
				"Unsupported Vertica model parameter type: " + value.getClass().getSimpleName());
	}

	/**
	 * A local temporary table: its rows and definition are private to the session.
	 */
	private void declare(Connection connection, String stage, List<Column> columns, boolean notNull)
			throws SQLException {
		statement(connection,
				"CREATE LOCAL TEMPORARY TABLE " + stage + " (" + columns.stream().map(
						c -> identifier(c.getName()) + " " + type(c) + (notNull && c.isNotNull() ? " NOT NULL" : ""))
						.collect(Collectors.joining(", ")) + ") ON COMMIT PRESERVE ROWS");
	}

	private void createTable(Connection connection, Table table) throws SQLException {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setCreateIfNotExists(false);
		registry.getOptions().setDecorateSchemaName(true);
		registry.getOptions().setForceQuoteNames(true);
		for (var operation : registry.createSqlRequired(table, SqlType.CREATE))
			statement(connection, operation.getSqlText());
	}

	private static void comment(Connection connection, String kind, String relation, String text) throws SQLException {
		statement(connection, "COMMENT ON " + kind + " " + relation + " IS '" + text.replace("'", "''") + "'");
	}

	private static void statement(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	private static String shortId() {
		return UUID.randomUUID().toString().replace("-", "").substring(0, 20).toUpperCase(Locale.ROOT);
	}

	private static String stageName() {
		return "\"sqlapp_m_" + shortId() + "\"";
	}

	@Override
	public String toString() {
		return "VerticaMigrationModelExecutor[" + Objects.toString(validatedConnection) + "]";
	}
}
