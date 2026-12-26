/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.spanner.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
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
import dev.sqlapp.data.db.dialect.spanner.model.SpannerModelCatalog.Output;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelColumn;
import dev.sqlapp.data.schemas.migration.MigrationModelUnitTestDefinition;
import dev.sqlapp.jdbc.sql.SqlParser;
import dev.sqlapp.jdbc.transform.AbstractMigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelOutputColumns;
import dev.sqlapp.jdbc.transform.MigrationModelQuery;
import dev.sqlapp.jdbc.transform.MigrationModelTransactions;

/**
 * Cloud Spanner (GoogleSQL) model builds.
 * <p>
 * Spanner runs DDL outside transactions, so the executor needs an auto-commit
 * connection. It creates an output first, then publishes its rows, its
 * ownership record and its lineage in one read-write transaction per model; a
 * later failure leaves earlier models published.
 * <p>
 * Spanner has no temporary tables. A TABLE build evaluates the query once, in
 * an {@code INSERT ... SELECT} whose expressions check every declared
 * conversion and stop with {@code ERROR()} when a value would change. Duplicate
 * keys, NULLs in NOT NULL columns and values longer than a column are errors of
 * the engine. All of them roll the transaction back.
 * <p>
 * A commit holds at most {@value #MAX_MUTATIONS} mutations, secondary indexes
 * included. A build whose estimate exceeds it is refused and rolled back; the
 * executor never splits a model over several commits.
 * <p>
 * Ownership is kept in {@value #STATE}. Spanner has no comments and no object
 * ids, so every table that sqlapp creates carries one hidden column named after
 * a creation token that the record keeps: {@code SQLAPP_ROW_<token>}, the
 * generated key of a model without a primary key, or
 * {@code SQLAPP_TABLE_<token>} otherwise. A table of the same name created
 * outside sqlapp lacks it and is refused. Views have no such column: a view is
 * owned by its record alone.
 */
public final class SpannerMigrationModelExecutor extends AbstractMigrationModelExecutor {
	/** The ownership and lineage table. */
	public static final String STATE = "SQLAPP_TRANSFORM_STATE";
	/** Spanner's limit of mutations per commit, secondary indexes included. */
	public static final long MAX_MUTATIONS = 80_000;
	static final String ROW_PREFIX = "SQLAPP_ROW_", TABLE_PREFIX = "SQLAPP_TABLE_";
	private static final String NAME = "OBJECT_NAME", KIND = "KIND", TOKEN = "TOKEN", FINGERPRINT = "FINGERPRINT";
	private static final List<String> STATE_SHAPE = List.of("object_name:STRING(MAX):NOT NULL",
			"kind:STRING(1):NOT NULL", "token:STRING(36):NULL", "fingerprint:STRING(MAX):NULL");
	/** Columns written for the ownership record of one build. */
	private static final int STATE_WIDTH = 4;
	private static final int MAX_IDENTIFIER = 128;
	static final long MAX_STRING = 2_621_440, MAX_BYTES = 10_485_760;
	private static final Pattern LINEAGE = Pattern.compile("[A-Za-z0-9_:\\-]{1,128}");
	private static final String GUARD = "sqlapp-guard:";
	private static final Set<DataType> TYPES = EnumSet.of(DataType.BOOLEAN, DataType.TINYINT, DataType.SMALLINT,
			DataType.INT, DataType.BIGINT, DataType.REAL, DataType.FLOAT, DataType.DOUBLE, DataType.DECIMAL,
			DataType.NUMERIC, DataType.VARCHAR, DataType.NVARCHAR, DataType.VARBINARY, DataType.DATE,
			DataType.TIMESTAMP, DataType.JSON);
	private static final Set<String> SCALARS = Set.of("BOOL", "INT64", "FLOAT32", "FLOAT64", "NUMERIC", "STRING",
			"BYTES", "DATE", "TIMESTAMP", "JSON");

	private record State(String kind, String token, String fingerprint) {
	}

	/** A result column of the model query. */
	record Source(String label, String type) {
	}

	/** An output column and the expression that writes it. */
	record Target(String name, String type, boolean notNull, String expression) {
		String shape() {
			return name.toLowerCase(Locale.ROOT) + ":" + type + ":" + (notNull ? "NOT NULL" : "NULL");
		}
	}

	private final Map<String, Output> outputs = new HashMap<>();
	private final Map<String, State> states = new HashMap<>();
	private final Set<MigrationModel> validatedModels = new HashSet<>();
	private Connection validatedConnection;

	public SpannerMigrationModelExecutor(Dialect dialect) {
		super(dialect);
	}

	@Override
	public boolean supportsTransactions() {
		return false;
	}

	@Override
	public String describeFailure(SQLException failure) {
		return failure instanceof SpannerModelPublicationException ? failure.getMessage()
				: super.describeFailure(failure);
	}

	/** Backquoted names. GoogleSQL cannot escape a backquote inside one. */
	@Override
	public String identifier(String name) {
		String bare = dialect.unquote(Objects.requireNonNull(name, "name"));
		if (bare.isEmpty() || bare.indexOf('`') >= 0)
			throw new IllegalArgumentException(
					"Cloud Spanner model identifiers must not be empty or contain a backquote: " + name);
		if (bare.codePointCount(0, bare.length()) > MAX_IDENTIFIER)
			throw new IllegalArgumentException(
					"Cloud Spanner model identifiers hold at most " + MAX_IDENTIFIER + " characters: " + name);
		return "`" + bare + "`";
	}

	/** Outputs live in the default schema. */
	@Override
	public String relation(MigrationModel model) {
		if (model.schemaName() != null)
			throw new IllegalArgumentException("Cloud Spanner Transform builds outputs in the default schema;"
					+ " remove schema " + model.schemaName() + " from model " + model.name());
		return identifier(model.name());
	}

	/** GoogleSQL has no VALUES table constructor. */
	@Override
	public String fixtureRelation(MigrationModelUnitTestDefinition.Fixture fixture) {
		return unionFixtureRelation(fixture);
	}

	@Override
	protected String literal(Object value) {
		if (value instanceof CharSequence || value instanceof Character)
			return string(value.toString());
		return super.literal(value);
	}

	@Override
	public String dataTestLiteral(Object value) {
		if (value instanceof Number || value instanceof Boolean)
			return value.toString();
		return string(value.toString());
	}

	/** A GoogleSQL string literal; it has no {@code ''} escape. */
	static String string(String value) {
		var text = new StringBuilder("'");
		value.codePoints().forEach(c -> {
			if (c == '\\' || c == '\'')
				text.append('\\').appendCodePoint(c);
			else if (c < 0x20 || c == 0x7f)
				text.append(String.format(Locale.ROOT, "\\u%04x", c));
			else
				text.appendCodePoint(c);
		});
		return text.append('\'').toString();
	}

	private String key(String name) {
		return dialect.unquote(name).toLowerCase(Locale.ROOT);
	}

	// ---------------------------------------------------------------- catalog

	/** Read-only checks of the connection, models and existing outputs. */
	@Override
	public void validateModels(Connection connection, List<MigrationModel> models) throws SQLException {
		validateStorage(models);
		validatedModels.clear();
		validatedConnection = null;
		if (!connection.getAutoCommit())
			throw new IllegalArgumentException("Cloud Spanner runs DDL outside transactions, so its Transform needs"
					+ " an auto-commit connection and publishes each model in a transaction of its own");
		if (connection.isReadOnly())
			throw new IllegalArgumentException("Cloud Spanner Transform needs a read-write connection");
		Set<String> keys = new HashSet<>();
		Set<String> names = new LinkedHashSet<>(List.of(STATE));
		for (var model : models) {
			relation(model);
			String key = key(model.name());
			if (key.equals(key(STATE)))
				throw new IllegalArgumentException(STATE + " is reserved for sqlapp Transform: " + model.name());
			if (!keys.add(key))
				throw new IllegalArgumentException("Cloud Spanner names are case-insensitive; models " + model.name()
						+ " and another model build the same output");
			if (model.materialization() == MigrationModel.Materialization.VIEW && !model.parameters().isEmpty())
				throw new IllegalArgumentException(
						"Cloud Spanner VIEW models require parameter-free SQL: " + model.name());
			for (var column : model.columns()) {
				identifier(column.name());
				validateType(model, column);
				String upper = column.name().toUpperCase(Locale.ROOT);
				if (upper.startsWith(ROW_PREFIX) || upper.startsWith(TABLE_PREFIX))
					throw new IllegalArgumentException("Column names starting with " + ROW_PREFIX + " or "
							+ TABLE_PREFIX + " are reserved for sqlapp ownership: " + column.name());
			}
			for (String primaryKey : model.primaryKey())
				if (model.columns().stream()
						.anyMatch(c -> c.name().equalsIgnoreCase(primaryKey) && c.dataType() == DataType.JSON))
					throw new IllegalArgumentException("Cloud Spanner keys cannot be JSON: " + primaryKey);
			names.add(dialect.unquote(model.name()));
		}
		checkDatabaseDialect(connection);
		outputs.clear();
		outputs.putAll(SpannerModelCatalog.read(connection, names));
		states.clear();
		Output state = outputs.get(key(STATE));
		if (state != null) {
			checkStateTable(state);
			loadStates(connection);
		}
		List<String> problems = new ArrayList<>();
		for (var model : models) {
			String problem = problem(model, outputs.get(key(model.name())));
			if (problem != null)
				problems.add(problem);
		}
		if (!problems.isEmpty())
			throw new IllegalArgumentException("Cloud Spanner Transform cannot build these models; nothing was changed:"
					+ problems.stream().map(p -> System.lineSeparator() + "  " + p).collect(Collectors.joining()));
		validatedModels.addAll(models);
		validatedConnection = connection;
	}

	private static void checkDatabaseDialect(Connection connection) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT OPTION_VALUE FROM INFORMATION_SCHEMA.DATABASE_OPTIONS"
						+ " WHERE OPTION_NAME = 'database_dialect'")) {
			String value = rows.next() ? rows.getString(1) : null;
			if (value != null && !"GOOGLE_STANDARD_SQL".equals(value))
				throw new IllegalArgumentException(
						"Cloud Spanner Transform supports GoogleSQL databases; this database uses " + value);
		}
	}

	private void checkStateTable(Output state) {
		var shape = state.visible().stream().map(SpannerModelCatalog.StoredColumn::shape).toList();
		if (state.view || !shape.equals(STATE_SHAPE) || !state.hidden().isEmpty() || state.primaryKey.size() != 1
				|| !state.primaryKey.getFirst().equalsIgnoreCase(NAME) || unsafe(state) != null)
			throw new IllegalArgumentException(state.name + " is reserved for sqlapp Transform and has an unexpected"
					+ " structure " + shape + "; expected " + STATE_SHAPE);
	}

	private void loadStates(Connection connection) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT " + identifier(NAME) + ", " + identifier(KIND) + ", "
						+ identifier(TOKEN) + ", " + identifier(FINGERPRINT) + " FROM " + identifier(STATE))) {
			while (rows.next())
				states.put(rows.getString(1), new State(rows.getString(2), rows.getString(3), rows.getString(4)));
		}
	}

	/** Why an existing output must not be built, or null. */
	private String problem(MigrationModel model, Output output) {
		if (output == null)
			return null;
		State state = states.get(key(model.name()));
		if (state == null)
			return output.name + " exists and is not managed by sqlapp (it has no row in " + STATE
					+ "); move it aside or drop it";
		boolean view = model.materialization() == MigrationModel.Materialization.VIEW;
		if (output.view != view || !state.kind().equals(output.view ? "V" : "T"))
			return output.name + " is a " + (output.view ? "view" : "table") + " and model " + model.name()
					+ " builds a " + (view ? "view" : "table")
					+ "; Cloud Spanner Transform does not rebuild outputs (rebuildStructure), so drop it first";
		if (output.view)
			return null;
		var hidden = output.hidden();
		if (state.token() == null || hidden.size() != 1
				|| !hidden.getFirst().name().equalsIgnoreCase(ROW_PREFIX + state.token())
						&& !hidden.getFirst().name().equalsIgnoreCase(TABLE_PREFIX + state.token()))
			return output.name + " was recreated outside sqlapp: its ownership column does not match the record in "
					+ STATE;
		String unsafe = unsafe(output);
		if (unsafe != null)
			return output.name + " " + unsafe + "; Cloud Spanner Transform replaces the rows of an output, so it is"
					+ " refused";
		if (model.hasDeclaredColumns()) {
			List<String> desired = model.columns().stream()
					.map(c -> new Target(c.name(), spannerType(c),
							c.notNull() || model.primaryKey().stream().anyMatch(c.name()::equalsIgnoreCase), null)
							.shape())
					.toList();
			return structure(model, output, desired, model.primaryKey());
		}
		return null;
	}

	private static String unsafe(Output output) {
		List<String> found = new ArrayList<>();
		if (output.parent != null)
			found.add("is interleaved in " + output.parent);
		if (output.children)
			found.add("has interleaved child tables");
		if (output.referenced)
			found.add("is referenced by foreign keys");
		if (output.rowDeletionPolicy != null)
			found.add("has a row deletion policy");
		if (output.columns.stream().anyMatch(c -> c.generated() || c.identity()))
			found.add("has generated or identity columns");
		return found.isEmpty() ? null : String.join(", ", found);
	}

	/** Compares the visible columns and the key of an existing table, or null. */
	private static String structure(MigrationModel model, Output output, List<String> desired, List<String> keys) {
		var actual = output.visible().stream().map(SpannerModelCatalog.StoredColumn::shape).toList();
		List<String> actualKey = keys.isEmpty() ? List.of()
				: output.primaryKey.stream().map(k -> k.toLowerCase(Locale.ROOT)).toList();
		boolean keyless = output.primaryKey.size() == 1
				&& output.primaryKey.getFirst().toUpperCase(Locale.ROOT).startsWith(ROW_PREFIX);
		if (!new HashSet<>(actual).equals(new HashSet<>(desired)) || keys.isEmpty() != keyless
				|| !actualKey.equals(keys.stream().map(k -> k.toLowerCase(Locale.ROOT)).toList()))
			return output.name + ": model " + model.name() + " changes the columns or the key of the table from "
					+ actual + " key " + output.primaryKey + " to " + desired + " key " + keys
					+ "; Cloud Spanner Transform does not rebuild tables (rebuildStructure), so nothing was changed";
		return null;
	}

	// ---------------------------------------------------------------- run

	@Override
	public void beginRun(Connection connection, List<MigrationModel> models, MigrationModelExecutionSettings settings)
			throws SQLException {
		if (settings.rebuildStructure())
			throw new IllegalArgumentException(
					"Structural rebuilds (rebuildStructure) are not supported on Cloud Spanner yet");
		if (settings.replacement() == MigrationModelExecutionSettings.Replacement.TRUNCATE)
			throw new IllegalArgumentException("Cloud Spanner has no TRUNCATE; use replacement AUTO or DELETE");
		if (settings.lockTimeout() != null)
			throw new IllegalArgumentException("Cloud Spanner has no lock wait setting: conflicting transactions abort"
					+ " and are retried. Remove lockTimeout");
		validateModels(connection, models);
	}

	private Output require(Connection connection, MigrationModel model) {
		if (validatedConnection != connection || !validatedModels.contains(model))
			throw new IllegalStateException("Call validateModels or beginRun before building Cloud Spanner models");
		return outputs.get(key(model.name()));
	}

	@Override
	public IncrementalState incrementalState(Connection connection, MigrationModel model) throws SQLException {
		Output output = require(connection, model);
		if (output == null)
			return new IncrementalState(false, null);
		State state = states.get(key(model.name()));
		return new IncrementalState(true, state == null ? null : state.fingerprint());
	}

	@Override
	public void materialize(Connection connection, MigrationModel model, String selectSql) throws SQLException {
		Output output = require(connection, model);
		if (model.isIncremental())
			throw new IllegalArgumentException(
					"Use materializeIncremental with lineage for Cloud Spanner incremental models");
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
			throw new IllegalArgumentException("Expected a Cloud Spanner incremental model");
		if (fingerprint == null || !LINEAGE.matcher(fingerprint).matches())
			throw new IllegalArgumentException(
					"Cloud Spanner lineage must be 1 to 128 letters, digits, '_', '-' or ':'");
		if (incremental && !fingerprint.equals(incrementalState(connection, model).fingerprint()))
			throw new IllegalArgumentException(
					"Cloud Spanner incremental lineage is missing or changed; use fullRefresh: " + model.name());
		validatedModels.remove(model);
		buildTable(connection, model, output, selectSql, incremental, fingerprint);
	}

	/**
	 * Spanner commits CREATE OR REPLACE VIEW at once, so the new columns are
	 * compared with the existing view before any DDL. Spanner itself refuses a
	 * replacement that breaks a dependent view.
	 */
	private void buildView(Connection connection, MigrationModel model, Output output, String selectSql)
			throws SQLException {
		String query;
		try (var evaluated = SqlParser.getInstance().parse(dialect, selectSql).eval(new ParametersContext())) {
			if (!evaluated.getBindParameters().isEmpty())
				throw new IllegalArgumentException(
						"Cloud Spanner VIEW models require parameter-free SQL: " + model.name());
			query = MigrationModelQuery.select(dialect, evaluated.getSql());
		} catch (java.io.IOException failure) {
			throw new SQLException("Could not close Cloud Spanner query parameters", failure);
		}
		String relation = relation(model);
		List<String> after = shape(sources(connection, query, model));
		if (output != null) {
			List<String> before = shape(sources(connection, "SELECT * FROM " + relation, model));
			if (after.size() < before.size() || !after.subList(0, before.size()).equals(before))
				throw new IllegalArgumentException(relation + ": view model " + model.name() + " changes the names,"
						+ " types or order of existing columns " + before + " to " + after
						+ "; Cloud Spanner Transform does not rebuild views yet, and nothing was changed");
			viewStatement(connection, model,
					"CREATE OR REPLACE VIEW " + relation + " SQL SECURITY INVOKER AS\n" + query);
			return;
		}
		ensureStateTable(connection);
		viewStatement(connection, model, "CREATE VIEW " + relation + " SQL SECURITY INVOKER AS\n" + query);
		try {
			record(connection, relation, key(model.name()), new State("V", null, null), () -> {
			});
		} catch (SpannerModelPublicationException uncertain) {
			throw uncertain;
		} catch (SQLException | RuntimeException failure) {
			dropUnrecorded(connection, "VIEW", relation, failure);
			throw failure;
		}
		refresh(connection, model);
	}

	/**
	 * Runs view DDL; Spanner analyses view queries in strict name resolution mode.
	 */
	private static void viewStatement(Connection connection, MigrationModel model, String sql) throws SQLException {
		try {
			statement(connection, sql);
		} catch (SQLException failure) {
			if (String.valueOf(failure.getMessage()).contains("strict name resolution"))
				throw new IllegalArgumentException("Cloud Spanner view model " + model.name() + " must qualify every"
						+ " column with its table or alias, such as t.id, because Spanner resolves view queries in"
						+ " strict name resolution mode; nothing was changed", failure);
			throw failure;
		}
	}

	private void buildTable(Connection connection, MigrationModel model, Output existing, String selectSql,
			boolean incremental, String fingerprint) throws SQLException {
		Map<String, Object> parameters = new HashMap<>(model.parameters());
		if (model.isIncremental())
			parameters.put(MigrationModel.INCREMENTAL_PARAMETER, incremental);
		var values = new ParametersContext();
		values.putAll(parameters);
		String relation = relation(model), key = key(model.name());
		try (var evaluated = SqlParser.getInstance().parse(dialect, selectSql).eval(values)) {
			var types = evaluated.getBindParameters().stream().flatMap(holder -> holder.stream())
					.map(parameter -> parameterType(parameter.getValue())).toList();
			String query = MigrationModelQuery.parameterCasts(MigrationModelQuery.select(dialect, evaluated.getSql()),
					types);
			List<Source> sources = sources(connection, MigrationModelQuery.metadataQuery(query), model);
			MigrationModelOutputColumns.validate(model, sources.stream().map(Source::label).toList(), false);
			List<Target> targets = targets(model, sources);
			List<String> keys = model.primaryKey();
			Output output = existing;
			State state;
			boolean created = false;
			if (output == null) {
				ensureStateTable(connection);
				String token = token();
				createTable(connection, table(model, targets, keys, token));
				created = true;
				output = refresh(connection, model);
				state = new State("T", token, null);
			} else {
				String problem = structure(model, output, targets.stream().map(Target::shape).toList(), keys);
				if (problem != null)
					throw new IllegalArgumentException(problem);
				state = states.get(key);
			}
			State next = new State("T", state.token(), model.isIncremental() ? fingerprint : null);
			String insert = (incremental ? "INSERT OR UPDATE INTO " : "INSERT INTO ") + relation + " ("
					+ targets.stream().map(t -> identifier(t.name())).collect(Collectors.joining(", ")) + ")\nSELECT "
					+ targets.stream().map(Target::expression).collect(Collectors.joining(", ")) + "\nFROM (\n" + query
					+ "\n) q";
			long insertWidth = targets.size() + (keys.isEmpty() ? 1 : 0) + output.indexColumns
					+ (long) output.indexes * output.primaryKey.size();
			long deleteWidth = 1 + output.indexes;
			try {
				record(connection, relation, key, next, () -> {
					long deleted = incremental ? 0 : update(connection, "DELETE FROM " + relation + " WHERE TRUE");
					long inserted;
					try (var statement = connection.prepareStatement(insert)) {
						prepareParameters(evaluated);
						evaluated.setBind(statement);
						inserted = statement.executeUpdate();
					}
					long mutations = mutations(deleted, deleteWidth, inserted, insertWidth);
					if (mutations > MAX_MUTATIONS)
						throw new IllegalArgumentException("Model " + model.name() + " would write about " + mutations
								+ " mutations in one commit (" + deleted + " deleted and " + inserted
								+ " written rows, secondary indexes included), more than the " + MAX_MUTATIONS
								+ " that Cloud Spanner allows; nothing was changed. Cloud Spanner Transform does not"
								+ " split a model over several commits: reduce the rows or indexes of one build");
				});
			} catch (SpannerModelPublicationException uncertain) {
				throw uncertain;
			} catch (SQLException failure) {
				RuntimeException translated = translate(model, targets, failure);
				if (created)
					dropUnrecorded(connection, "TABLE", relation, translated == null ? failure : translated);
				if (translated != null)
					throw translated;
				throw failure;
			} catch (RuntimeException failure) {
				if (created)
					dropUnrecorded(connection, "TABLE", relation, failure);
				throw failure;
			}
		} catch (java.io.IOException failure) {
			throw new SQLException("Could not close Cloud Spanner query parameters", failure);
		}
	}

	/**
	 * The mutations of one build: a deleted row counts once plus once per secondary
	 * index; a written row counts each written column plus the key and stored
	 * columns of each secondary index. The ownership record is added.
	 */
	static long mutations(long deleted, long deleteWidth, long inserted, long insertWidth) {
		return Math.addExact(Math.multiplyExact(deleted, deleteWidth),
				Math.addExact(Math.multiplyExact(inserted, insertWidth), STATE_WIDTH));
	}

	/** Engine refusals rephrased without row values, or null. */
	private RuntimeException translate(MigrationModel model, List<Target> targets, SQLException failure) {
		String message = String.valueOf(failure.getMessage());
		int guard = message.indexOf(GUARD);
		if (guard >= 0) {
			var digits = new StringBuilder();
			for (int i = guard + GUARD.length(); i < message.length() && Character.isDigit(message.charAt(i)); i++)
				digits.append(message.charAt(i));
			String column = digits.isEmpty() ? "?" : targets.get(Integer.parseInt(digits.toString())).name();
			return new IllegalArgumentException("Model " + model.name() + ": a value of column " + column
					+ " would change in the conversion to its declared type; convert it explicitly in the model"
					+ " SELECT. Nothing was changed", failure);
		}
		if (message.contains("previously existing row") || message.contains("previously inserted row")
				|| message.contains("ALREADY_EXISTS") || message.contains("Cannot affect a row second time"))
			return new IllegalArgumentException("Model " + model.name() + " returns duplicate primary key values "
					+ model.primaryKey() + "; nothing was changed", failure);
		if (message.contains("Cannot specify a null value for column"))
			return new IllegalArgumentException("Model " + model.name() + " returns NULL for a NOT NULL or key column"
					+ between(message, "column: ", " in table") + "; nothing was changed", failure);
		if (message.contains("exceeds the maximum size limit"))
			return new IllegalArgumentException("Model " + model.name() + " returns a value longer than its column"
					+ between(message, "column: ", ",") + "; nothing was changed", failure);
		if (message.contains("too many mutations"))
			return new IllegalArgumentException("Model " + model.name() + " writes more than the mutations that Cloud"
					+ " Spanner allows in one commit; nothing was changed", failure);
		return null;
	}

	private static String between(String text, String start, String end) {
		int from = text.indexOf(start);
		if (from < 0)
			return "";
		from += start.length();
		int to = text.indexOf(end, from);
		return " " + (to < 0 ? text.substring(from) : text.substring(from, to)).strip();
	}

	/** The output columns: the declared ones in order, or the query's. */
	private List<Target> targets(MigrationModel model, List<Source> sources) {
		List<Target> targets = new ArrayList<>();
		if (model.hasDeclaredColumns()) {
			for (var column : model.columns()) {
				Source source = sources.stream().filter(s -> s.label().equalsIgnoreCase(column.name())).findFirst()
						.orElseThrow();
				boolean key = model.primaryKey().stream().anyMatch(column.name()::equalsIgnoreCase);
				targets.add(new Target(column.name(), spannerType(column), column.notNull() || key,
						guard(targets.size(), column, source)));
			}
			return targets;
		}
		for (var source : sources)
			targets.add(
					new Target(source.label(), inferredType(model, source), false, "q." + identifier(source.label())));
		return targets;
	}

	/**
	 * The expression that writes a declared column: the source value when the types
	 * match, otherwise a cast that is accepted only when casting back gives the
	 * same value, within the declared range and scale.
	 */
	String guard(int index, MigrationModelColumn column, Source source) {
		String x = "q." + identifier(source.label());
		String target = base(spannerType(column)), from = base(source.type());
		if (!SCALARS.contains(from))
			throw new IllegalArgumentException("Column " + source.label() + " has type " + source.type()
					+ ", which Cloud Spanner Transform does not store; convert it in the model SELECT");
		String value = x;
		List<String> checks = new ArrayList<>();
		if (!from.equals(target)) {
			if ("JSON".equals(from) || "JSON".equals(target))
				throw new IllegalArgumentException("Column " + source.label() + " has type " + source.type()
						+ " and is declared " + target + "; convert it explicitly in the model SELECT");
			value = "CAST(" + x + " AS " + target + ")";
			String back = "CAST(" + value + " AS " + from + ") = " + x;
			if (from.startsWith("FLOAT") && target.startsWith("FLOAT"))
				back = "IS_NAN(" + x + ") OR " + back;
			checks.add(back);
		}
		switch (column.dataType()) {
		case TINYINT -> checks.add(value + " BETWEEN -128 AND 127");
		case SMALLINT -> checks.add(value + " BETWEEN -32768 AND 32767");
		case INT -> checks.add(value + " BETWEEN -2147483648 AND 2147483647");
		case DECIMAL, NUMERIC -> {
			int scale = column.scale() == null ? 0 : column.scale();
			long precision = column.length() == null ? 38 : column.length();
			checks.add("ROUND(" + value + ", " + scale + ") = " + value);
			if (precision - scale < 29)
				checks.add("ABS(" + value + ") < NUMERIC '1" + "0".repeat((int) (precision - scale)) + "'");
		}
		default -> {
		}
		}
		if (checks.isEmpty())
			return value;
		return "IF(" + x + " IS NULL OR ((" + String.join(") AND (", checks) + ")), " + value + ", ERROR('" + GUARD
				+ index + "'))";
	}

	private static String base(String type) {
		int paren = type.indexOf('(');
		return (paren < 0 ? type : type.substring(0, paren)).toUpperCase(Locale.ROOT);
	}

	/** The Spanner column type of a declared column. */
	static String spannerType(MigrationModelColumn column) {
		return switch (column.dataType()) {
		case BOOLEAN -> "BOOL";
		case TINYINT, SMALLINT, INT, BIGINT -> "INT64";
		case REAL -> "FLOAT32";
		case FLOAT, DOUBLE -> "FLOAT64";
		case DECIMAL, NUMERIC -> "NUMERIC";
		case VARCHAR, NVARCHAR -> column.length() == null || column.length() >= MAX_STRING ? "STRING(MAX)"
				: "STRING(" + column.length() + ")";
		case VARBINARY ->
			column.length() == null || column.length() >= MAX_BYTES ? "BYTES(MAX)" : "BYTES(" + column.length() + ")";
		case DATE -> "DATE";
		case TIMESTAMP -> "TIMESTAMP";
		case JSON -> "JSON";
		default -> throw new IllegalArgumentException(
				"Unsupported Cloud Spanner Transform type " + column.dataType() + ": " + column.name());
		};
	}

	/** The column type of an undeclared result column. */
	private static String inferredType(MigrationModel model, Source source) {
		return switch (base(source.type())) {
		case "STRING" -> "STRING(MAX)";
		case "BYTES" -> "BYTES(MAX)";
		case "BOOL", "INT64", "FLOAT32", "FLOAT64", "NUMERIC", "DATE", "TIMESTAMP", "JSON" -> base(source.type());
		default -> throw new IllegalArgumentException("Column " + source.label() + " of model " + model.name()
				+ " has type " + source.type() + ", which Cloud Spanner Transform does not store;"
				+ " convert it in the model SELECT or declare the columns");
		};
	}

	private static void validateType(MigrationModel model, MigrationModelColumn column) {
		if (!TYPES.contains(column.dataType()))
			throw new IllegalArgumentException("Unsupported Cloud Spanner Transform type " + column.dataType()
					+ " of column " + column.name() + " in model " + model.name());
		if (column.dataType() == DataType.DECIMAL || column.dataType() == DataType.NUMERIC) {
			int scale = column.scale() == null ? 0 : column.scale();
			long precision = column.length() == null ? 38 : column.length();
			if (precision > 38 || scale > 9 || precision - scale > 29 || scale > precision)
				throw new IllegalArgumentException("Cloud Spanner NUMERIC holds 29 digits before and 9 after the"
						+ " decimal point; column " + column.name() + " is declared (" + precision + "," + scale + ")");
		}
	}

	/** The Schema table of a new output, with its hidden ownership column. */
	Table table(MigrationModel model, List<Target> targets, List<String> keys, String token) {
		Table table = new Table(dialect.unquote(model.name()));
		table.setDialect(dialect);
		for (var target : targets)
			table.getColumns().add(column(target));
		if (keys.isEmpty()) {
			Column row = new Column(ROW_PREFIX + token).setDataType(DataType.VARCHAR).setLength(36L).setNotNull(true)
					.setDefaultValue("GENERATE_UUID()").setHidden(true);
			table.getColumns().add(row);
			table.setPrimaryKey(row);
		} else {
			table.getColumns().add(new Column(TABLE_PREFIX + token).setDataType(DataType.BOOLEAN).setHidden(true));
			table.setPrimaryKey(keys.stream().map(k -> table.getColumns().stream()
					.filter(c -> c.getName().equalsIgnoreCase(k)).findFirst().orElseThrow()).toArray(Column[]::new));
		}
		return table;
	}

	private static Column column(Target target) {
		String type = target.type();
		var column = new Column(target.name()).setNotNull(target.notNull());
		switch (base(type)) {
		case "STRING" -> column.setDataType(DataType.VARCHAR)
				.setLength(type.contains("MAX") ? MAX_STRING : Long.parseLong(type.substring(7, type.length() - 1)));
		case "BYTES" -> column.setDataType(DataType.VARBINARY)
				.setLength(type.contains("MAX") ? MAX_BYTES : Long.parseLong(type.substring(6, type.length() - 1)));
		case "BOOL" -> column.setDataType(DataType.BOOLEAN);
		case "INT64" -> column.setDataType(DataType.BIGINT);
		case "FLOAT32" -> column.setDataType(DataType.REAL);
		case "FLOAT64" -> column.setDataType(DataType.DOUBLE);
		case "NUMERIC" -> column.setDataType(DataType.NUMERIC);
		case "DATE" -> column.setDataType(DataType.DATE);
		case "TIMESTAMP" -> column.setDataType(DataType.TIMESTAMP);
		case "JSON" -> column.setDataType(DataType.JSON);
		default -> throw new IllegalArgumentException("Unsupported Cloud Spanner column type " + type);
		}
		return column;
	}

	/** Labels and types of the query result, read with LIMIT 0. */
	private List<Source> sources(Connection connection, String query, MigrationModel model) throws SQLException {
		List<Source> sources = new ArrayList<>();
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT * FROM (\n" + query + "\n) LIMIT 0")) {
			var metadata = rows.getMetaData();
			for (int i = 1; i <= metadata.getColumnCount(); i++) {
				String label = metadata.getColumnLabel(i);
				if (label == null || label.isEmpty())
					throw new IllegalArgumentException(
							"Column " + i + " of model " + model.name() + " has no name; give it an alias");
				if (sources.stream().anyMatch(s -> s.label().equalsIgnoreCase(label)))
					throw new IllegalArgumentException("Model " + model.name() + " returns column " + label
							+ " more than once; Cloud Spanner names are case-insensitive");
				sources.add(new Source(label, metadata.getColumnTypeName(i)));
			}
		}
		return sources;
	}

	private static List<String> shape(List<Source> sources) {
		return sources.stream().map(s -> s.label().toLowerCase(Locale.ROOT) + ":" + base(s.type())).toList();
	}

	/** The Spanner type of a bound parameter, for its CAST. */
	static String parameterType(Object value) {
		if (value == null || value instanceof CharSequence || value instanceof Character)
			return "STRING";
		if (value instanceof byte[])
			return "BYTES";
		if (value instanceof Boolean)
			return "BOOL";
		if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long)
			return "INT64";
		if (value instanceof Float)
			return "FLOAT32";
		if (value instanceof Double)
			return "FLOAT64";
		if (value instanceof java.math.BigDecimal || value instanceof java.math.BigInteger)
			return "NUMERIC";
		if (value instanceof java.sql.Timestamp || value instanceof java.time.Instant
				|| value instanceof java.time.OffsetDateTime)
			return "TIMESTAMP";
		if (value instanceof java.sql.Date || value instanceof java.time.LocalDate)
			return "DATE";
		throw new IllegalArgumentException(
				"Unsupported Cloud Spanner model parameter type: " + value.getClass().getSimpleName());
	}

	// ---------------------------------------------------------------- writes

	/** Changes the rows, if any, and the ownership record in one transaction. */
	private void record(Connection connection, String target, String key, State state,
			MigrationModelTransactions.Work rows) throws SQLException {
		MigrationModelTransactions.publish(connection, () -> {
			rows.execute();
			try (var statement = connection.prepareStatement(
					"INSERT OR UPDATE INTO " + identifier(STATE) + " (" + identifier(NAME) + ", " + identifier(KIND)
							+ ", " + identifier(TOKEN) + ", " + identifier(FINGERPRINT) + ") VALUES (?, ?, ?, ?)")) {
				statement.setString(1, key);
				statement.setString(2, state.kind());
				statement.setString(3, state.token());
				statement.setString(4, state.fingerprint());
				statement.executeUpdate();
			}
		}, (outcome, cause) -> new SpannerModelPublicationException(
				SpannerModelPublicationException.Outcome.valueOf(outcome.name()), target, cause));
		states.put(key, state);
	}

	private void ensureStateTable(Connection connection) throws SQLException {
		if (outputs.containsKey(key(STATE)))
			return;
		statement(connection,
				"CREATE TABLE " + identifier(STATE) + " (" + identifier(NAME) + " STRING(MAX) NOT NULL, "
						+ identifier(KIND) + " STRING(1) NOT NULL, " + identifier(TOKEN) + " STRING(36), "
						+ identifier(FINGERPRINT) + " STRING(MAX)) PRIMARY KEY (" + identifier(NAME) + ")");
		outputs.putAll(SpannerModelCatalog.read(connection, List.of(STATE)));
	}

	private Output refresh(Connection connection, MigrationModel model) throws SQLException {
		outputs.putAll(SpannerModelCatalog.read(connection, List.of(dialect.unquote(model.name()))));
		return outputs.get(key(model.name()));
	}

	/**
	 * Drops an output created by this build whose ownership record was rolled back,
	 * so that a retry can create it again.
	 */
	private void dropUnrecorded(Connection connection, String kind, String relation, Throwable failure) {
		try {
			if (connection.getAutoCommit())
				statement(connection, "DROP " + kind + " " + relation);
		} catch (SQLException drop) {
			failure.addSuppressed(drop);
		}
	}

	private void createTable(Connection connection, Table table) throws SQLException {
		for (String sql : createTableSql(table))
			statement(connection, sql);
	}

	List<String> createTableSql(Table table) {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setCreateIfNotExists(false);
		registry.getOptions().setDecorateSchemaName(false);
		registry.getOptions().setForceQuoteNames(true);
		return registry.createSqlRequired(table, SqlType.CREATE).stream().map(o -> o.getSqlText()).toList();
	}

	private static void statement(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	private static long update(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			return statement.executeUpdate(sql);
		}
	}

	private static String token() {
		return UUID.randomUUID().toString().replace("-", "").toUpperCase(Locale.ROOT);
	}

	@Override
	public String toString() {
		return "SpannerMigrationModelExecutor[" + Objects.toString(validatedConnection) + "]";
	}
}
