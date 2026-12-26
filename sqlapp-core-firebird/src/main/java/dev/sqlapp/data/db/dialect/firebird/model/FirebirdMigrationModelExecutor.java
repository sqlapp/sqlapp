/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HashMap;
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
 * Firebird 3.0+ models (sqlapp Transform). Firebird commits DDL with its
 * transaction and a statement cannot use a table, view or column created
 * earlier in the same transaction, so a run cannot be one transaction: the
 * Runner uses auto-commit, each DDL statement commits, and the rows and lineage
 * of each model are published in one model-owned DML transaction. A later
 * failure leaves earlier models published.
 * <ul>
 * <li>Every output carries a management marker in its comment, written when
 * sqlapp creates it. Lineage lives in the {@value #STATE} table and is changed
 * with the rows.</li>
 * <li>A compatible existing table keeps the relation, its indexes, grants and
 * dependent views; its rows are replaced by DELETE and INSERT, or merged on the
 * primary key, from a result frozen in a global temporary table private to the
 * connection. A changed structure, a view whose existing columns would change
 * and a kind change are refused before any DDL.</li>
 * <li>sqlapp takes no locks between runs: callers coordinate writers of the
 * outputs. Lock waits follow the Jaybird transaction parameters of the
 * connection.</li>
 * </ul>
 * Create one executor per run, as the shared Runner does.
 */
public final class FirebirdMigrationModelExecutor extends AbstractMigrationModelExecutor {
	/** Lineage of incremental outputs; reserved as a model name. */
	public static final String STATE = "SQLAPP_TRANSFORM_STATE";
	static final String TABLE_PREFIX = "sqlapp-firebird-table:1";
	static final String VIEW_PREFIX = "sqlapp-firebird-view:1";
	static final String STATE_MARKER = "sqlapp-firebird-state:1";
	private static final String OWNER = "OWNER_ID", FINGERPRINT = "FINGERPRINT";
	/** Lineage text kept in the state table, such as {@code sha256:<hex>}. */
	static final Pattern LINEAGE = Pattern.compile("[A-Za-z0-9_:-]{1,128}");
	/** Longest VARCHAR in UTF8 characters (32765 bytes). */
	private static final int MAX_TEXT = 8191;
	private static final int MAX_OCTETS = 32765;
	private static final Set<DataType> TYPES = EnumSet.of(DataType.BOOLEAN, DataType.SMALLINT, DataType.INT,
			DataType.BIGINT, DataType.REAL, DataType.DOUBLE, DataType.DECIMAL, DataType.NUMERIC, DataType.CHAR,
			DataType.VARCHAR, DataType.VARBINARY, DataType.DATE, DataType.TIME, DataType.TIMESTAMP,
			DataType.TIME_WITH_TIMEZONE, DataType.TIMESTAMP_WITH_TIMEZONE);
	private static final Set<DataType> TIME_ZONES = EnumSet.of(DataType.TIME_WITH_TIMEZONE,
			DataType.TIMESTAMP_WITH_TIMEZONE);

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

		/** Stable identity of an output: base64url SHA-256 of its name. */
		static String id(String name) {
			try {
				return Base64.getUrlEncoder().withoutPadding().encodeToString(
						MessageDigest.getInstance("SHA-256").digest(name.getBytes(StandardCharsets.UTF_8)));
			} catch (NoSuchAlgorithmException impossible) {
				throw new IllegalStateException(impossible);
			}
		}
	}

	/** What the catalog says about an existing relation. */
	record Output(String name, int type, String comment, List<String> unsafe, List<String> primaryKey) {
		boolean view() {
			return type == 1;
		}
	}

	private Connection validatedConnection;
	private final Set<MigrationModel> validatedModels = new java.util.HashSet<>();
	/** Relations looked up by name; a mapped null means none exists. */
	private final Map<String, Output> outputs = new HashMap<>();
	private final Map<String, String> fingerprints = new HashMap<>();
	private int major = 5;

	public FirebirdMigrationModelExecutor(Dialect dialect) {
		super(dialect);
	}

	@Override
	public boolean supportsTransactions() {
		return false;
	}

	@Override
	public String describeFailure(SQLException failure) {
		return failure instanceof FirebirdModelPublicationException ? failure.getMessage()
				: super.describeFailure(failure);
	}

	/** Firebird 3: 31 bytes; Firebird 4 and later: 63 characters. */
	@Override
	public String identifier(String name) {
		String bare = dialect.unquote(name);
		if (major < 4 ? bare.getBytes(StandardCharsets.UTF_8).length > 31 : bare.codePointCount(0, bare.length()) > 63)
			throw new IllegalArgumentException(
					"Firebird model identifiers must fit " + (major < 4 ? "31 bytes" : "63 characters") + ": " + name);
		return super.identifier(name);
	}

	/** Firebird has no schemas: a relation is its name. */
	@Override
	public String relation(MigrationModel model) {
		if (model.schemaName() != null)
			throw new IllegalArgumentException(
					"Firebird has no schemas; remove schema " + model.schemaName() + " from model " + model.name());
		return identifier(model.name());
	}

	/** Firebird has no VALUES table constructor and needs FROM RDB$DATABASE. */
	@Override
	public String fixtureRelation(MigrationModelUnitTestDefinition.Fixture fixture) {
		if (fixture.sql() != null)
			return super.fixtureRelation(fixture);
		if (fixture.rows().isEmpty())
			return "(SELECT " + fixture.columns().stream().map(c -> "CAST(NULL AS VARCHAR(1)) AS " + identifier(c))
					.collect(Collectors.joining(", ")) + " FROM RDB$DATABASE WHERE 1=0)";
		List<String> rows = new ArrayList<>();
		for (var row : fixture.rows()) {
			List<String> values = new ArrayList<>();
			for (int i = 0; i < fixture.columns().size(); i++)
				values.add(literal(row.get(i)) + " AS " + identifier(fixture.columns().get(i)));
			rows.add("SELECT " + String.join(", ", values) + " FROM RDB$DATABASE");
		}
		return "(" + String.join(" UNION ALL ", rows) + ")";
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
			throw new IllegalArgumentException("Firebird model execution requires auto-commit: a Firebird statement"
					+ " cannot use objects created earlier in its own transaction");
		readContext(connection);
		for (var model : models) {
			if (STATE.equals(dialect.unquote(model.name())))
				throw new IllegalArgumentException("Reserved Firebird Transform relation: " + STATE);
			relation(model);
			if (model.materialization() == MigrationModel.Materialization.VIEW && !model.parameters().isEmpty())
				throw new IllegalArgumentException("Firebird VIEW models require parameter-free SQL: " + model.name());
			for (var column : model.columns()) {
				validateType(new Column(column.name()).setDataType(column.dataType()).setLength(column.length())
						.setScale(column.scale()));
				if ((column.dataType() == DataType.REAL || column.dataType() == DataType.DOUBLE)
						&& model.primaryKey().stream().anyMatch(key -> key.equalsIgnoreCase(column.name())))
					throw new IllegalArgumentException(
							"Firebird Transform does not support floating-point primary keys: " + column.name());
			}
		}
		if (models.isEmpty())
			return;
		var names = new LinkedHashSet<String>();
		for (var model : models)
			names.add(dialect.unquote(model.name()));
		names.add(STATE);
		for (String name : names)
			outputs.put(name, null);
		for (var output : FirebirdModelCatalog.read(connection, List.copyOf(names)))
			outputs.put(output.name(), output);
		List<String> problems = new ArrayList<>();
		for (var model : models) {
			Output output = outputs.get(dialect.unquote(model.name()));
			if (output != null) {
				String problem = problem(model, output);
				if (problem != null)
					problems.add(problem);
			}
		}
		Output state = outputs.get(STATE);
		if (state != null && (state.type() != 0 || !STATE_MARKER.equals(state.comment()) || !state.unsafe().isEmpty()
				|| !state.primaryKey().equals(List.of(OWNER))))
			problems.add(identifier(STATE)
					+ " is not the lineage table of sqlapp Transform; move it aside, since the name is reserved");
		if (!problems.isEmpty()) {
			outputs.clear();
			throw new IllegalArgumentException(
					"Existing outputs cannot be used by sqlapp Transform; nothing was changed:" + problems.stream()
							.distinct().map(p -> System.lineSeparator() + "  " + p).collect(Collectors.joining()));
		}
		if (state != null)
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT " + identifier(OWNER) + ", " + identifier(FINGERPRINT)
							+ " FROM " + identifier(STATE))) {
				while (rows.next())
					fingerprints.put(rows.getString(1), rows.getString(2));
			}
		validatedConnection = connection;
		validatedModels.addAll(models);
	}

	private void readContext(Connection connection) throws SQLException {
		var metadata = connection.getMetaData();
		if (metadata.getDatabaseMajorVersion() < 3)
			throw new IllegalArgumentException(
					"sqlapp Transform on Firebird requires Firebird 3.0 or later; the server is "
							+ metadata.getDatabaseProductVersion());
		if (connection.isReadOnly())
			throw new IllegalArgumentException("Firebird Transform requires a writable JDBC connection");
		major = metadata.getDatabaseMajorVersion();
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT TRIM(RDB$CHARACTER_SET_NAME) FROM RDB$DATABASE")) {
			String charset = rows.next() ? rows.getString(1) : null;
			if (!"UTF8".equalsIgnoreCase(charset))
				throw new IllegalArgumentException("Firebird Transform requires a database whose default character set"
						+ " is UTF8, so that text outputs keep every character; this database uses " + charset);
		}
	}

	/** Why an existing output must not be changed, or null. */
	private String problem(MigrationModel model, Output output) {
		String where = identifier(output.name());
		if (output.type() != 0 && output.type() != 1)
			return where + " is not a regular table or view (relation type " + output.type() + ")";
		Marker marker = Marker.parse(output.comment());
		if (marker == null || marker.view() != output.view())
			return where + " exists but was not created by sqlapp Transform (no management marker)."
					+ " Keep, move or drop it after review; it is never taken over automatically";
		if (!marker.id().equals(Marker.id(output.name())))
			return where + " carries the marker of another relation; a renamed output is not taken over";
		if (!output.unsafe().isEmpty())
			return where + " has " + String.join(", ", output.unsafe())
					+ ", which sqlapp Transform does not support yet";
		boolean view = model.materialization() == MigrationModel.Materialization.VIEW;
		if (view != output.view())
			return where + ": it is a " + (output.view() ? "view" : "table") + " but model " + model.name()
					+ " builds a " + (view ? "view" : "table")
					+ "; Firebird Transform does not rebuild structure yet. Drop it after review to build it again";
		return null;
	}

	// ---------------------------------------------------------------- run

	@Override
	public void beginRun(Connection connection, List<MigrationModel> models, MigrationModelExecutionSettings settings)
			throws SQLException {
		if (settings.rebuildStructure())
			throw new IllegalArgumentException(
					"Structural rebuilds (rebuildStructure) are not supported on Firebird yet");
		if (settings.replacement() == MigrationModelExecutionSettings.Replacement.TRUNCATE)
			throw new IllegalArgumentException(
					"Firebird has no TRUNCATE; Transform replaces rows with DELETE. Set replacement to AUTO or DELETE");
		if (settings.lockTimeout() != null)
			throw new IllegalArgumentException("Firebird Transform does not set lockTimeout: configure the lock wait"
					+ " in the Jaybird transaction parameters of the connection (isc_tpb_lock_timeout)");
		if (!connection.getAutoCommit())
			throw new IllegalArgumentException("Firebird Transform requires auto-commit; DDL is not transactional");
	}

	private Output require(Connection connection, MigrationModel model) throws SQLException {
		if (!connection.getAutoCommit() || validatedConnection != connection || !validatedModels.contains(model))
			validateModels(connection, List.of(model));
		return outputs.get(dialect.unquote(model.name()));
	}

	// ---------------------------------------------------------------- build

	@Override
	public IncrementalState incrementalState(Connection connection, MigrationModel model) throws SQLException {
		Output output = require(connection, model);
		if (output == null)
			return new IncrementalState(false, null);
		Marker marker = Marker.parse(output.comment());
		return new IncrementalState(true,
				marker == null || marker.owner() == null ? null : fingerprints.get(marker.owner()));
	}

	@Override
	public void materialize(Connection connection, MigrationModel model, String selectSql) throws SQLException {
		Output output = require(connection, model);
		if (model.isIncremental())
			throw new IllegalArgumentException(
					"Use materializeIncremental with lineage for Firebird incremental models");
		validatedModels.remove(model);
		if (model.materialization() == MigrationModel.Materialization.VIEW)
			buildView(connection, model, output, selectSql);
		else
			buildTable(connection, model, output, selectSql, false, null);
	}

	@Override
	public void materializeIncremental(Connection connection, MigrationModel model, String selectSql,
			boolean incremental, String fingerprint) throws SQLException {
		Output output = require(connection, model);
		if (!model.isIncremental())
			throw new IllegalArgumentException("Expected a Firebird incremental model");
		if (fingerprint == null || !LINEAGE.matcher(fingerprint).matches())
			throw new IllegalArgumentException("Firebird lineage must be 1 to 128 letters, digits, '_', '-' or ':'");
		if (incremental && !fingerprint.equals(incrementalState(connection, model).fingerprint()))
			throw new IllegalArgumentException(
					"Firebird incremental lineage is missing or changed; use fullRefresh: " + model.name());
		validatedModels.remove(model);
		buildTable(connection, model, output, selectSql, incremental, fingerprint);
	}

	/**
	 * Firebird commits CREATE OR ALTER VIEW at once, so the new columns are
	 * compared with the existing view before any DDL.
	 */
	private void buildView(Connection connection, MigrationModel model, Output output, String selectSql)
			throws SQLException {
		String query;
		try (var evaluated = SqlParser.getInstance().parse(dialect, selectSql).eval(new ParametersContext())) {
			if (!evaluated.getBindParameters().isEmpty())
				throw new IllegalArgumentException("Firebird VIEW models require parameter-free SQL: " + model.name());
			query = MigrationModelQuery.select(dialect, evaluated.getSql());
		} catch (java.io.IOException failure) {
			throw new SQLException("Could not close Firebird query parameters", failure);
		}
		String relation = relation(model);
		if (output != null) {
			List<String> before = FirebirdModelCatalog.shape(connection, "SELECT * FROM " + relation, false);
			List<String> after = FirebirdModelCatalog.shape(connection, query, false);
			if (after.size() < before.size() || !after.subList(0, before.size()).equals(before))
				throw new IllegalArgumentException(relation + ": view model " + model.name() + " changes the names,"
						+ " types or order of existing columns " + before + " to " + after
						+ "; Firebird Transform does not rebuild views yet, and nothing was changed");
		}
		statement(connection, (output == null ? "CREATE VIEW " : "CREATE OR ALTER VIEW ") + relation + " AS\n" + query);
		if (output == null)
			comment(connection, "VIEW", relation,
					new Marker(true, Marker.id(dialect.unquote(model.name())), null).text());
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
				throw new SQLException("Could not close Firebird stage parameters", problem);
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
			if (output == null) {
				owner = UUID.randomUUID().toString();
				if (fingerprint != null)
					ensureStateTable(connection);
				createTable(connection, desired);
				comment(connection, "TABLE", target, new Marker(false, Marker.id(desired.getName()), owner).text());
			} else {
				owner = Marker.parse(output.comment()).owner();
				List<String> staged = FirebirdModelCatalog.shape(connection, "SELECT * FROM " + typed, true),
						actual = FirebirdModelCatalog.shape(connection, "SELECT * FROM " + target, true);
				if (!staged.equals(actual) || !Set.copyOf(keys).equals(Set.copyOf(output.primaryKey())))
					throw new IllegalArgumentException(target + ": model " + model.name() + " returns columns " + staged
							+ " with primary key " + keys + " but its table has " + actual + " with primary key "
							+ output.primaryKey() + "; Firebird Transform does not rebuild structure yet");
				if (fingerprint != null)
					ensureStateTable(connection);
			}
			publish(connection, model, target, typed, desired, keys, owner, incremental, fingerprint);
			published = true;
		} catch (SQLException | RuntimeException problem) {
			failure = problem;
			throw problem;
		} finally {
			// DROP is DDL: never while a publication's rollback is unconfirmed.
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
						statement(connection, "DROP TABLE " + stages.get(i));
					} catch (SQLException cleanup) {
						if (failure != null)
							failure.addSuppressed(cleanup);
						else if (cleanupFailure == null)
							cleanupFailure = cleanup;
					}
			if (failure == null && cleanupFailure != null)
				throw published ? new FirebirdModelPublicationException(
						FirebirdModelPublicationException.Outcome.PUBLISHED_CLEANUP_FAILED, target, cleanupFailure)
						: cleanupFailure;
		}
	}

	private void publish(Connection connection, MigrationModel model, String target, String typed, Table desired,
			List<String> keys, String owner, boolean incremental, String fingerprint) throws SQLException {
		String columns = desired.getColumns().stream().map(c -> identifier(c.getName()))
				.collect(Collectors.joining(", "));
		boolean state = outputs.get(STATE) != null;
		MigrationModelTransactions.publish(connection, () -> {
			if (incremental)
				statement(connection, merge(target, typed, desired, keys));
			else {
				statement(connection, "DELETE FROM " + target);
				statement(connection,
						"INSERT INTO " + target + " (" + columns + ") SELECT " + columns + " FROM " + typed);
			}
			if (state) {
				try (var statement = connection.prepareStatement(
						"DELETE FROM " + identifier(STATE) + " WHERE " + identifier(OWNER) + " = ?")) {
					statement.setString(1, owner);
					statement.executeUpdate();
				}
				if (fingerprint != null)
					try (var statement = connection.prepareStatement("INSERT INTO " + identifier(STATE) + " ("
							+ identifier(OWNER) + ", " + identifier(FINGERPRINT) + ") VALUES (?, ?)")) {
						statement.setString(1, owner);
						statement.setString(2, fingerprint);
						statement.executeUpdate();
					}
			}
		}, (outcome, cause) -> new FirebirdModelPublicationException(
				FirebirdModelPublicationException.Outcome.valueOf(outcome.name()), target, cause));
		if (fingerprint == null)
			fingerprints.remove(owner);
		else
			fingerprints.put(owner, fingerprint);
	}

	private void ensureStateTable(Connection connection) throws SQLException {
		if (outputs.get(STATE) != null)
			return;
		var table = new Table(STATE);
		table.setDialect(dialect);
		table.getColumns().add(new Column(OWNER).setDataType(DataType.VARCHAR).setLength(36L).setNotNull(true));
		table.getColumns().add(new Column(FINGERPRINT).setDataType(DataType.VARCHAR).setLength(128L).setNotNull(true));
		table.setPrimaryKey("PK_" + shortId(), table.getColumns().get(OWNER));
		createTable(connection, table);
		comment(connection, "TABLE", identifier(STATE), STATE_MARKER);
		outputs.put(STATE, new Output(STATE, 0, STATE_MARKER, List.of(), List.of(OWNER)));
	}

	private Table desired(MigrationModel model, Table source) {
		var table = new Table(dialect.unquote(model.name()));
		table.setDialect(dialect);
		if (model.hasDeclaredColumns())
			MigrationModelOutputColumns.populate(model, table);
		else
			for (var column : source.getColumns())
				table.getColumns().add(column.clone().setIdentity(false).setDefaultValue(null).setNullable(true));
		for (var column : table.getColumns())
			validateType(column);
		if (!model.primaryKey().isEmpty())
			table.setPrimaryKey("PK_" + shortId(), model.primaryKey().stream()
					.map(key -> MigrationModelStages.find(table, key)).toArray(Column[]::new));
		return table;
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
				+ " HAVING COUNT(*) > 1) AS DUPLICATED) FROM RDB$DATABASE";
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
	 * Fails when casting a value to its output type would change it. Firebird
	 * compares text ignoring trailing blanks, so lengths are compared too, and it
	 * raises an error instead of truncating text or overflowing numbers.
	 */
	private void validateConversions(Connection connection, MigrationModel model, Table source, Table desired,
			String stage) throws SQLException {
		var sql = new MigrationModelStages.SqlExpressions(this::cast, FirebirdMigrationModelExecutor::different,
				expression -> "OCTET_LENGTH(" + expression + ")",
				expression -> "CAST(" + expression + " AS VARCHAR(64))",
				(column, expression) -> "CHAR_LENGTH(" + expression + ") > " + column.getLength());
		try {
			MigrationModelStages.validateConversions(connection, model, source, desired, stage, TYPES, this::identifier,
					(back, name) -> different(back, name) + " OR CHAR_LENGTH(" + back + ") <> CHAR_LENGTH(" + name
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
		return "(" + left + " IS DISTINCT FROM " + right + ")";
	}

	private void validateType(Column column) {
		if (!TYPES.contains(column.getDataType()))
			throw new IllegalArgumentException("Unsupported Firebird Transform type " + column.getDataType()
					+ " of column " + column.getName() + "; convert it explicitly in the model SELECT");
		if (major < 4 && TIME_ZONES.contains(column.getDataType()))
			throw new IllegalArgumentException("Firebird 3 has no time zone types: " + column.getName());
		if ((column.getDataType().isBinary() || column.getDataType().isCharacter()) && column.getLength() == null)
			throw new IllegalArgumentException(
					"Firebird text and binary model columns require an explicit length: " + column.getName());
		identifier(column.getName());
		type(column);
	}

	String type(Column column) {
		String sql = dialect.createSqlBuilder().addTypeDefinition(column).toString().strip();
		if (sql.isEmpty() || sql.contains("$"))
			throw new IllegalArgumentException(
					"Specify the length or precision of Firebird model column " + column.getName());
		return sql;
	}

	private String cast(Column column, String expression) {
		return "CAST(" + expression + " AS " + type(column) + ")";
	}

	/**
	 * Type of a bound parameter, so that the statement can be prepared: Firebird
	 * cannot describe an untyped parameter.
	 */
	String parameterType(Object value) {
		if (value == null)
			return "VARCHAR(1)";
		if (value instanceof CharSequence || value instanceof Character) {
			String text = value.toString();
			int length = text.codePointCount(0, text.length());
			if (length > MAX_TEXT)
				throw new IllegalArgumentException(
						"Firebird text model parameters hold at most " + MAX_TEXT + " characters");
			return "VARCHAR(" + Math.max(1, length) + ")";
		}
		if (value instanceof byte[] bytes) {
			if (bytes.length > MAX_OCTETS)
				throw new IllegalArgumentException(
						"Firebird binary model parameters hold at most " + MAX_OCTETS + " bytes");
			return "VARCHAR(" + Math.max(1, bytes.length) + ") CHARACTER SET OCTETS";
		}
		if (value instanceof Boolean)
			return "BOOLEAN";
		if (value instanceof Byte || value instanceof Short)
			return "SMALLINT";
		if (value instanceof Integer)
			return "INTEGER";
		if (value instanceof Long)
			return "BIGINT";
		if (value instanceof Float)
			return "FLOAT";
		if (value instanceof Double)
			return "DOUBLE PRECISION";
		int precision = major < 4 ? 18 : 38;
		if (value instanceof java.math.BigDecimal decimal) {
			int scale = Math.max(0, decimal.scale());
			if (scale > precision || decimal.precision() - decimal.scale() > precision - scale)
				throw new IllegalArgumentException("Firebird decimal model parameter exceeds precision " + precision);
			return "DECIMAL(" + precision + "," + scale + ")";
		}
		if (value instanceof java.math.BigInteger integer) {
			if (integer.abs().toString().length() > precision)
				throw new IllegalArgumentException("Firebird decimal model parameter exceeds precision " + precision);
			return "DECIMAL(" + precision + ",0)";
		}
		if (value instanceof java.sql.Timestamp || value instanceof java.time.LocalDateTime)
			return "TIMESTAMP";
		if (value instanceof java.sql.Date || value instanceof java.time.LocalDate)
			return "DATE";
		if (value instanceof java.sql.Time || value instanceof java.time.LocalTime)
			return "TIME";
		throw new IllegalArgumentException(
				"Unsupported Firebird model parameter type: " + value.getClass().getSimpleName());
	}

	/** A global temporary table whose rows are private to this connection. */
	private void declare(Connection connection, String stage, List<Column> columns, boolean notNull)
			throws SQLException {
		statement(connection,
				"CREATE GLOBAL TEMPORARY TABLE " + stage + " (" + columns.stream().map(
						c -> identifier(c.getName()) + " " + type(c) + (notNull && c.isNotNull() ? " NOT NULL" : ""))
						.collect(Collectors.joining(", ")) + ") ON COMMIT PRESERVE ROWS");
	}

	private void createTable(Connection connection, Table table) throws SQLException {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setCreateIfNotExists(false);
		registry.getOptions().setDecorateSchemaName(false);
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

	/** Fits the 31-byte names of Firebird 3. */
	private static String stageName() {
		return "\"SQLAPP_M_" + shortId() + "\"";
	}

	/** For tests: the marker text of an output. */
	static String markerText(String name, boolean view) {
		return new Marker(view, Marker.id(name), view ? null : UUID.nameUUIDFromBytes(name.getBytes()).toString())
				.text();
	}

	@Override
	public String toString() {
		return "FirebirdMigrationModelExecutor[" + Objects.toString(validatedConnection) + "]";
	}
}
