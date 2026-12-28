/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.databricks.model;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelColumn;
import dev.sqlapp.data.schemas.migration.MigrationModelUnitTestDefinition;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;
import dev.sqlapp.jdbc.sql.SqlParser;
import dev.sqlapp.jdbc.transform.AbstractMigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelOutputColumns;
import dev.sqlapp.jdbc.transform.MigrationModelPublicationException.Outcome;
import dev.sqlapp.jdbc.transform.MigrationModelQuery;

/**
 * Databricks (Unity Catalog, Delta Lake) model builds.
 * <p>
 * Databricks has no transactions across statements for ordinary Delta tables,
 * so the executor needs an auto-commit connection and publishes each model with
 * one statement, which Delta commits atomically: {@code CREATE TABLE ... AS
 * SELECT} for a new table without declared columns, {@code INSERT OVERWRITE}
 * for an existing table, {@code MERGE} for an incremental delta and
 * {@code CREATE [OR REPLACE] VIEW} for a view. A new table with declared
 * columns is created first and dropped again when its first build fails. A
 * later failure leaves earlier models published.
 * <p>
 * Delta rounds decimals and truncates fractions when it stores a value in a
 * narrower column. The write therefore converts every declared column itself
 * and stops with {@code raise_error} when converting back does not give the
 * original value. Primary keys are informational in Unity Catalog, so duplicate
 * keys stop the write too. NULLs in NOT NULL columns are refused by Delta.
 * <p>
 * Ownership and incremental lineage are kept in the comment of the output:
 * {@value #MARKER}{@code <kind>[:<lineage>]}. A relation without it is refused.
 * The lineage of an incremental table is cleared before a full refresh and set
 * after the rows are published, so a failure in between leaves a table that the
 * next incremental run refuses.
 */
public final class DatabricksMigrationModelExecutor extends AbstractMigrationModelExecutor {
	/** The comment prefix of an output that sqlapp manages. */
	public static final String MARKER = "sqlapp-transform:1:";
	private static final Pattern LINEAGE = Pattern.compile("[A-Za-z0-9_\\-:]{1,128}");
	private static final String GUARD = "sqlapp-guard:", DUPLICATE = "sqlapp-duplicate-key";
	private static final String COUNT = "__sqlapp_key_count";
	private static final Pattern RAISED = Pattern
			.compile("\\[USER_RAISED_EXCEPTION\\]\\s*(" + GUARD + "\\d+|" + DUPLICATE + ")");
	private static final Set<DataType> TYPES = EnumSet.of(DataType.BOOLEAN, DataType.TINYINT, DataType.SMALLINT,
			DataType.INT, DataType.BIGINT, DataType.REAL, DataType.FLOAT, DataType.DOUBLE, DataType.DECIMAL,
			DataType.NUMERIC, DataType.VARCHAR, DataType.NVARCHAR, DataType.CLOB, DataType.NCLOB, DataType.VARBINARY,
			DataType.BINARY, DataType.BLOB, DataType.DATE, DataType.TIMESTAMP, DataType.TIMESTAMP_WITH_TIMEZONE);
	/** Types whose values compare reliably with {@code =} after a round trip. */
	private static final Set<String> COMPARABLE = Set.of("boolean", "tinyint", "smallint", "int", "bigint", "float",
			"double", "decimal", "string", "binary", "date", "timestamp", "timestamp_ntz");

	/** An existing relation of a model. */
	record Output(String name, String type, String format, String comment, Map<String, StoredColumn> columns) {
		boolean view() {
			return "VIEW".equals(type);
		}

		String kind() {
			return comment == null || !comment.startsWith(MARKER) ? null
					: comment.substring(MARKER.length()).split(":", 2)[0];
		}

		String lineage() {
			if (comment == null || !comment.startsWith(MARKER))
				return null;
			String[] parts = comment.substring(MARKER.length()).split(":", 2);
			return parts.length < 2 ? null : parts[1];
		}
	}

	record StoredColumn(String name, String type, boolean nullable, boolean computed) {
	}

	/** A result column of the model query. */
	record Source(String label, String type) {
	}

	/**
	 * An output column: its name, its stored type and the expression that writes
	 * it.
	 */
	record Target(String name, String type, boolean notNull, String expression) {
	}

	private final Map<String, Output> outputs = new HashMap<>();
	private final Set<MigrationModel> validatedModels = new HashSet<>();
	private Connection validatedConnection;
	private String catalog, defaultSchema;

	public DatabricksMigrationModelExecutor(Dialect dialect) {
		super(dialect);
	}

	@Override
	public boolean supportsTransactions() {
		return false;
	}

	@Override
	public String describeFailure(SQLException failure) {
		return failure instanceof DatabricksModelPublicationException ? failure.getMessage()
				: super.describeFailure(failure);
	}

	/** Backquoted names; a backquote inside a name is doubled. */
	@Override
	public String identifier(String name) {
		String bare = dialect.unquote(Objects.requireNonNull(name, "name"));
		if (bare.isBlank())
			throw new IllegalArgumentException("Databricks model identifiers must not be blank: " + name);
		return "`" + bare.replace("`", "``") + "`";
	}

	@Override
	public String relation(MigrationModel model) {
		return model.schemaName() == null ? identifier(model.name())
				: identifier(model.schemaName()) + "." + identifier(model.name());
	}

	/**
	 * One VALUES row list per fixture would need column aliases; UNION ALL keeps
	 * the types of the literals.
	 */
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

	/** A Databricks string literal with backslash escapes. */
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

	private static String lower(String name) {
		return name.toLowerCase(Locale.ROOT);
	}

	private String schemaOf(MigrationModel model) {
		return lower(model.schemaName() == null ? defaultSchema : dialect.unquote(model.schemaName()));
	}

	private String key(MigrationModel model) {
		return schemaOf(model) + "." + lower(dialect.unquote(model.name()));
	}

	// ---------------------------------------------------------------- catalog

	@Override
	public void validateModels(Connection connection, List<MigrationModel> models) throws SQLException {
		validateStorage(models);
		validatedModels.clear();
		validatedConnection = null;
		if (!connection.getAutoCommit())
			throw new IllegalArgumentException("Databricks has no transactions across statements for Delta tables,"
					+ " so its Transform needs an auto-commit connection and publishes each model with one statement");
		for (var model : models) {
			relation(model);
			if (model.materialization() == MigrationModel.Materialization.VIEW && !model.parameters().isEmpty())
				throw new IllegalArgumentException(
						"Databricks VIEW models require parameter-free SQL: " + model.name());
			for (var column : model.columns()) {
				identifier(column.name());
				validateType(model, column);
				if (lower(column.name()).equals(COUNT))
					throw new IllegalArgumentException(COUNT + " is reserved for sqlapp Transform: " + model.name());
			}
		}
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT current_catalog(), current_schema()")) {
			rows.next();
			catalog = rows.getString(1);
			defaultSchema = rows.getString(2);
		}
		Set<String> keys = new HashSet<>();
		for (var model : models)
			if (!keys.add(key(model)))
				throw new IllegalArgumentException("Databricks names are case-insensitive; model " + model.name()
						+ " and another model build the same output");
		outputs.clear();
		outputs.putAll(read(connection, models));
		List<String> problems = new ArrayList<>();
		for (var model : models) {
			String problem = problem(model, outputs.get(key(model)));
			if (problem != null)
				problems.add(problem);
		}
		if (!problems.isEmpty())
			throw new IllegalArgumentException("Databricks Transform cannot build these models; nothing was changed:"
					+ problems.stream().map(p -> System.lineSeparator() + "  " + p).collect(Collectors.joining()));
		validatedModels.addAll(models);
		validatedConnection = connection;
	}

	/** Reads the existing outputs with two catalog queries. */
	private Map<String, Output> read(Connection connection, List<MigrationModel> models) throws SQLException {
		Map<String, Output> result = new LinkedHashMap<>();
		if (models.isEmpty())
			return result;
		Set<String> schemas = new LinkedHashSet<>(), names = new LinkedHashSet<>();
		for (var model : models) {
			schemas.add(schemaOf(model));
			names.add(lower(dialect.unquote(model.name())));
		}
		String filter = " WHERE table_catalog = " + string(catalog) + " AND table_schema IN ("
				+ schemas.stream().map(DatabricksMigrationModelExecutor::string).collect(Collectors.joining(", "))
				+ ") AND table_name IN ("
				+ names.stream().map(DatabricksMigrationModelExecutor::string).collect(Collectors.joining(", ")) + ")";
		String information = identifier(catalog) + ".information_schema.";
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT table_schema, table_name, table_type, data_source_format,"
						+ " comment FROM " + information + "tables" + filter)) {
			while (rows.next())
				result.put(rows.getString(1) + "." + rows.getString(2), new Output(rows.getString(2), rows.getString(3),
						rows.getString(4), rows.getString(5), new LinkedHashMap<>()));
		}
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT table_schema, table_name, column_name, full_data_type,"
						+ " is_nullable, is_identity, is_generated FROM " + information + "columns" + filter
						+ " ORDER BY table_schema, table_name, ordinal_position")) {
			while (rows.next()) {
				var output = result.get(rows.getString(1) + "." + rows.getString(2));
				if (output != null)
					output.columns().put(lower(rows.getString(3)),
							new StoredColumn(rows.getString(3), lower(rows.getString(4)),
									"YES".equals(rows.getString(5)),
									"YES".equals(rows.getString(6)) || !"NO".equals(rows.getString(7))));
			}
		}
		return result;
	}

	/** Why an existing output must not be built, or null. */
	private String problem(MigrationModel model, Output output) {
		if (output == null)
			return null;
		String name = schemaOf(model) + "." + output.name();
		if (output.kind() == null)
			return name + " exists and is not managed by sqlapp (its comment does not start with " + MARKER
					+ "); move it aside or drop it";
		boolean view = model.materialization() == MigrationModel.Materialization.VIEW;
		if (output.view() != view || !output.kind().equals(output.view() ? "V" : "T"))
			return name + " is a " + (output.view() ? "view" : "table") + " and model " + model.name() + " builds a "
					+ (view ? "view" : "table")
					+ "; Databricks Transform does not rebuild outputs (rebuildStructure), so drop it first";
		if (view)
			return null;
		if (!"MANAGED".equals(output.type()) && !"EXTERNAL".equals(output.type()) || !"DELTA".equals(output.format()))
			return name + " is a " + output.type() + " " + output.format() + " table; Databricks Transform writes Delta"
					+ " tables only";
		if (output.columns().values().stream().anyMatch(StoredColumn::computed))
			return name + " has identity or generated columns, which Databricks Transform does not write";
		if (model.hasDeclaredColumns()) {
			List<String> desired = model.columns().stream()
					.map(c -> shape(c.name(), storedType(c), c.notNull() || isKey(model, c.name()))).toList();
			return structure(model, name, output, desired);
		}
		return null;
	}

	private static String shape(String name, String type, boolean notNull) {
		return lower(name) + ":" + type + ":" + (notNull ? "NOT NULL" : "NULL");
	}

	private static String structure(MigrationModel model, String name, Output output, List<String> desired) {
		var actual = output.columns().values().stream().map(c -> shape(c.name(), c.type(), !c.nullable())).toList();
		if (!new HashSet<>(actual).equals(new HashSet<>(desired)))
			return name + ": model " + model.name() + " changes the columns of the table from " + actual + " to "
					+ desired
					+ "; Databricks Transform does not rebuild tables (rebuildStructure), so nothing was changed";
		return null;
	}

	private static boolean isKey(MigrationModel model, String column) {
		return model.primaryKey().stream().anyMatch(column::equalsIgnoreCase);
	}

	// ---------------------------------------------------------------- run

	@Override
	public void beginRun(Connection connection, List<MigrationModel> models, MigrationModelExecutionSettings settings)
			throws SQLException {
		if (settings.rebuildStructure())
			throw new IllegalArgumentException(
					"Structural rebuilds (rebuildStructure) are not supported on Databricks yet");
		if (settings.replacement() != MigrationModelExecutionSettings.Replacement.AUTO)
			throw new IllegalArgumentException(
					"Databricks replaces the rows of a table with one INSERT OVERWRITE commit;"
							+ " use replacement AUTO");
		if (settings.lockTimeout() != null)
			throw new IllegalArgumentException(
					"Databricks has no lock wait setting: conflicting Delta commits fail." + " Remove lockTimeout");
		validateModels(connection, models);
	}

	private Output require(Connection connection, MigrationModel model) {
		if (validatedConnection != connection || !validatedModels.contains(model))
			throw new IllegalStateException("Call validateModels or beginRun before building Databricks models");
		return outputs.get(key(model));
	}

	@Override
	public IncrementalState incrementalState(Connection connection, MigrationModel model) throws SQLException {
		Output output = require(connection, model);
		return output == null ? new IncrementalState(false, null) : new IncrementalState(true, output.lineage());
	}

	@Override
	public void materialize(Connection connection, MigrationModel model, String selectSql) throws SQLException {
		Output output = require(connection, model);
		if (model.isIncremental())
			throw new IllegalArgumentException(
					"Use materializeIncremental with lineage for Databricks incremental models");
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
			throw new IllegalArgumentException("Expected a Databricks incremental model");
		if (fingerprint == null || !LINEAGE.matcher(fingerprint).matches())
			throw new IllegalArgumentException("Databricks lineage must be 1 to 128 letters, digits, '_', '-' or ':'");
		if (incremental && (output == null || !fingerprint.equals(output.lineage())))
			throw new IllegalArgumentException(
					"Databricks incremental lineage is missing or changed; use fullRefresh: " + model.name());
		validatedModels.remove(model);
		buildTable(connection, model, output, selectSql, incremental, fingerprint);
	}

	private String comment(String kind, String lineage) {
		return string(MARKER + kind + (lineage == null ? "" : ":" + lineage));
	}

	/**
	 * Databricks resolves view columns when the view is read, so a replacement that
	 * changes existing columns would break dependent views without an error. It is
	 * refused before any DDL.
	 */
	private void buildView(Connection connection, MigrationModel model, Output output, String selectSql)
			throws SQLException {
		String query;
		try (var evaluated = SqlParser.getInstance().parse(dialect, selectSql).eval(new ParametersContext())) {
			if (!evaluated.getBindParameters().isEmpty())
				throw new IllegalArgumentException(
						"Databricks VIEW models require parameter-free SQL: " + model.name());
			query = MigrationModelQuery.select(dialect, evaluated.getSql());
		} catch (IOException failure) {
			throw new SQLException("Could not close Databricks query parameters", failure);
		}
		String relation = relation(model);
		if (output != null) {
			List<String> before = output.columns().values().stream().map(c -> lower(c.name()) + ":" + c.type())
					.toList();
			List<String> after = sources(connection, query, null, model).stream()
					.map(s -> lower(s.label()) + ":" + s.type()).toList();
			if (after.size() < before.size() || !after.subList(0, before.size()).equals(before))
				throw new IllegalArgumentException(relation + ": view model " + model.name() + " changes the names,"
						+ " types or order of existing columns " + before + " to " + after
						+ "; Databricks Transform does not rebuild views yet, and nothing was changed");
		}
		publish(connection, relation, (output == null ? "CREATE VIEW " : "CREATE OR REPLACE VIEW ") + relation
				+ " COMMENT " + comment("V", null) + " AS\n" + query, null, model, List.of());
	}

	private void buildTable(Connection connection, MigrationModel model, Output output, String selectSql,
			boolean incremental, String fingerprint) throws SQLException {
		Map<String, Object> parameters = new HashMap<>(model.parameters());
		if (model.isIncremental())
			parameters.put(MigrationModel.INCREMENTAL_PARAMETER, incremental);
		var values = new ParametersContext();
		values.putAll(parameters);
		String relation = relation(model);
		try (var evaluated = SqlParser.getInstance().parse(dialect, selectSql).eval(values)) {
			var types = evaluated.getBindParameters().stream().flatMap(holder -> holder.stream())
					.map(parameter -> parameterType(parameter.getValue())).toList();
			String query = MigrationModelQuery.parameterCasts(MigrationModelQuery.select(dialect, evaluated.getSql()),
					types);
			List<Source> sources = sources(connection, query, evaluated, model);
			MigrationModelOutputColumns.validate(model, sources.stream().map(Source::label).toList(), false);
			List<Target> targets = targets(model, sources);
			String columns = targets.stream().map(t -> identifier(t.name())).collect(Collectors.joining(", "));
			String select = select(model, targets, query);
			if (output == null && !model.hasDeclaredColumns()) {
				publish(connection, relation,
						"CREATE TABLE " + relation + " COMMENT " + comment("T", null) + " AS\n" + select, evaluated,
						model, targets);
				return;
			}
			boolean created = false;
			if (output == null) {
				for (String sql : createTableSql(table(model, targets)))
					statement(connection, sql);
				created = true;
			} else if (!model.hasDeclaredColumns()) {
				// Undeclared columns keep the nullability CREATE TABLE AS SELECT gave them.
				var actual = output.columns().values().stream().map(c -> lower(c.name()) + ":" + c.type())
						.collect(Collectors.toSet());
				var desired = targets.stream().map(t -> lower(t.name()) + ":" + t.type()).collect(Collectors.toSet());
				if (!actual.equals(desired))
					throw new IllegalArgumentException(schemaOf(model) + "." + output.name() + ": model " + model.name()
							+ " changes the columns of the table from " + actual + " to " + desired
							+ "; Databricks Transform does not rebuild tables (rebuildStructure), so nothing was changed");
			}
			String lineage = output == null ? null : output.lineage();
			try {
				if (model.isIncremental() && !incremental && lineage != null && !lineage.equals(fingerprint))
					statement(connection, "COMMENT ON TABLE " + relation + " IS " + comment("T", null));
				String write = incremental ? merge(model, relation, targets, select)
						: (created ? "INSERT INTO " : "INSERT OVERWRITE ") + relation + " (" + columns + ")\n" + select;
				publish(connection, relation, write, evaluated, model, targets);
			} catch (DatabricksModelPublicationException uncertain) {
				throw uncertain;
			} catch (SQLException | RuntimeException failure) {
				if (created)
					try {
						statement(connection, "DROP TABLE " + relation);
					} catch (SQLException drop) {
						failure.addSuppressed(drop);
					}
				throw failure;
			}
			if (model.isIncremental() && !fingerprint.equals(lineage))
				try {
					statement(connection, "COMMENT ON TABLE " + relation + " IS " + comment("T", fingerprint));
				} catch (SQLException failure) {
					throw new DatabricksModelPublicationException(Outcome.PUBLISHED_CLEANUP_FAILED, relation, failure);
				}
		} catch (IOException failure) {
			throw new SQLException("Could not close Databricks query parameters", failure);
		}
	}

	/**
	 * The rows to write: every declared conversion is checked, and duplicate keys
	 * stop the statement before Delta commits.
	 */
	String select(MigrationModel model, List<Target> targets, String query) {
		String expressions = targets.stream().map(t -> t.expression() + " AS " + identifier(t.name()))
				.collect(Collectors.joining(", "));
		if (model.primaryKey().isEmpty())
			return "SELECT " + expressions + "\nFROM (\n" + query + "\n) q";
		String keys = model.primaryKey().stream().map(this::identifier).collect(Collectors.joining(", "));
		return "SELECT " + targets.stream().map(t -> "g." + identifier(t.name())).collect(Collectors.joining(", "))
				+ "\nFROM (SELECT k.*, COUNT(1) OVER (PARTITION BY " + keys + ") AS " + COUNT + " FROM (SELECT "
				+ expressions + "\nFROM (\n" + query + "\n) q) k) g\nWHERE CASE WHEN g." + COUNT
				+ " > 1 THEN raise_error('" + DUPLICATE + "') ELSE TRUE END";
	}

	String merge(MigrationModel model, String relation, List<Target> targets, String select) {
		String on = model.primaryKey().stream().map(k -> "t." + identifier(k) + " = s." + identifier(k))
				.collect(Collectors.joining(" AND "));
		var updates = targets.stream().filter(t -> !isKey(model, t.name()))
				.map(t -> identifier(t.name()) + " = s." + identifier(t.name())).toList();
		return "MERGE INTO " + relation + " t USING (\n" + select + "\n) s ON " + on
				+ (updates.isEmpty() ? "" : "\nWHEN MATCHED THEN UPDATE SET " + String.join(", ", updates))
				+ "\nWHEN NOT MATCHED THEN INSERT ("
				+ targets.stream().map(t -> identifier(t.name())).collect(Collectors.joining(", ")) + ") VALUES ("
				+ targets.stream().map(t -> "s." + identifier(t.name())).collect(Collectors.joining(", ")) + ")";
	}

	/**
	 * Runs one publishing statement; a failure without a server answer may have
	 * committed.
	 */
	private void publish(Connection connection, String relation, String sql, SqlParameterCollection evaluated,
			MigrationModel model, List<Target> targets) throws SQLException {
		try (var statement = connection.prepareStatement(sql)) {
			if (evaluated != null) {
				prepareParameters(evaluated);
				evaluated.setBind(statement);
			}
			statement.execute();
		} catch (SQLException failure) {
			RuntimeException translated = translate(model, targets, failure);
			if (translated != null)
				throw translated;
			if (uncertain(failure))
				throw new DatabricksModelPublicationException(Outcome.COMMIT_UNCERTAIN, relation, failure);
			throw failure;
		}
	}

	/**
	 * Errors without a server SQLSTATE, connection errors and timeouts leave the
	 * outcome unknown.
	 */
	static boolean uncertain(SQLException failure) {
		String state = failure.getSQLState();
		return failure instanceof SQLTimeoutException || state == null || state.startsWith("08")
				|| state.startsWith("HY");
	}

	/** Engine refusals rephrased without row values, or null. */
	RuntimeException translate(MigrationModel model, List<Target> targets, SQLException failure) {
		// The message repeats the failed statement, which contains every raise_error
		// literal.
		String message = String.valueOf(failure.getMessage());
		var raised = RAISED.matcher(message);
		String error = raised.find() ? raised.group(1) : "";
		if (error.startsWith(GUARD)) {
			int index = Integer.parseInt(error.substring(GUARD.length()));
			String column = index < targets.size() ? targets.get(index).name() : "?";
			return new IllegalArgumentException("Model " + model.name() + ": a value of column " + column
					+ " would change in the conversion to its declared type; convert it explicitly in the model"
					+ " SELECT. Nothing was changed", failure);
		}
		if (error.equals(DUPLICATE) || message.contains("DELTA_MULTIPLE_SOURCE_ROW_MATCHING_TARGET_ROW"))
			return new IllegalArgumentException("Model " + model.name() + " returns duplicate primary key values "
					+ model.primaryKey() + "; nothing was changed", failure);
		if (message.contains("DELTA_NOT_NULL_CONSTRAINT_VIOLATED"))
			return new IllegalArgumentException("Model " + model.name() + " returns NULL for a NOT NULL or key column"
					+ between(message, "for column: ", ".") + "; nothing was changed", failure);
		if (message.contains("CAST_OVERFLOW") || message.contains("NUMERIC_VALUE_OUT_OF_RANGE")
				|| message.contains("CAST_INVALID_INPUT") || message.contains("DELTA_EXCEED_CHAR_VARCHAR_LIMIT"))
			return new IllegalArgumentException(
					"Model " + model.name() + " returns a value that its declared column"
							+ " type cannot hold; convert it explicitly in the model SELECT. Nothing was changed",
					failure);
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
				targets.add(new Target(column.name(), storedType(column),
						column.notNull() || isKey(model, column.name()), guard(targets.size(), column, source)));
			}
			return targets;
		}
		for (var source : sources)
			targets.add(new Target(source.label(), source.type(), false, "q." + identifier(source.label())));
		return targets;
	}

	/**
	 * The expression that writes a declared column: the source value when the types
	 * match, otherwise a cast that is accepted only when casting back gives the
	 * same value; text and binary lengths are checked too.
	 */
	String guard(int index, MigrationModelColumn column, Source source) {
		String x = "q." + identifier(source.label());
		String target = storedType(column), from = source.type();
		String value = x;
		List<String> checks = new ArrayList<>();
		if (!from.equals(target)) {
			if (!COMPARABLE.contains(base(from)))
				throw new IllegalArgumentException("Column " + source.label() + " has type " + from
						+ " and is declared " + target + "; convert it explicitly in the model SELECT");
			value = "CAST(" + x + " AS " + target + ")";
			checks.add("CAST(" + value + " AS " + from + ") = " + x);
		}
		if (column.length() != null && ("string".equals(target) || "binary".equals(target)))
			checks.add("length(" + value + ") <= " + column.length());
		if (checks.isEmpty())
			return value;
		return "IF(" + x + " IS NULL OR ((" + String.join(") AND (", checks) + ")), " + value + ", raise_error('"
				+ GUARD + index + "'))";
	}

	private static String base(String type) {
		int paren = type.indexOf('(');
		return (paren < 0 ? type : type.substring(0, paren)).strip();
	}

	/** The Delta column type of a declared column, as the catalog reports it. */
	static String storedType(MigrationModelColumn column) {
		return switch (column.dataType()) {
		case BOOLEAN -> "boolean";
		case TINYINT -> "tinyint";
		case SMALLINT -> "smallint";
		case INT -> "int";
		case BIGINT -> "bigint";
		case REAL -> "float";
		case FLOAT, DOUBLE -> "double";
		case DECIMAL, NUMERIC -> "decimal(" + (column.length() == null ? 10 : column.length()) + ","
				+ (column.scale() == null ? 0 : column.scale()) + ")";
		case VARCHAR, NVARCHAR, CLOB, NCLOB -> "string";
		case VARBINARY, BINARY, BLOB -> "binary";
		case DATE -> "date";
		case TIMESTAMP -> "timestamp_ntz";
		case TIMESTAMP_WITH_TIMEZONE -> "timestamp";
		default -> throw new IllegalArgumentException(
				"Unsupported Databricks Transform type " + column.dataType() + ": " + column.name());
		};
	}

	private static void validateType(MigrationModel model, MigrationModelColumn column) {
		if (!TYPES.contains(column.dataType()))
			throw new IllegalArgumentException("Unsupported Databricks Transform type " + column.dataType()
					+ " of column " + column.name() + " in model " + model.name());
		if (column.dataType() == DataType.DECIMAL || column.dataType() == DataType.NUMERIC) {
			long precision = column.length() == null ? 10 : column.length();
			int scale = column.scale() == null ? 0 : column.scale();
			if (precision < 1 || precision > 38 || scale < 0 || scale > precision)
				throw new IllegalArgumentException("Databricks DECIMAL holds 1 to 38 digits; column " + column.name()
						+ " is declared (" + precision + "," + scale + ")");
		}
	}

	/** The Schema table of a new output with declared columns. */
	Table table(MigrationModel model, List<Target> targets) {
		Table table = new Table(dialect.unquote(model.name()));
		if (model.schemaName() != null)
			table.setSchemaName(dialect.unquote(model.schemaName()));
		table.setDialect(dialect);
		table.setRemarks(MARKER + "T");
		for (var column : model.columns()) {
			var stored = targets.stream().filter(t -> t.name().equalsIgnoreCase(column.name())).findFirst()
					.orElseThrow();
			var created = new Column(column.name()).setNotNull(stored.notNull());
			switch (stored.type()) {
			case "boolean" -> created.setDataType(DataType.BOOLEAN);
			case "tinyint" -> created.setDataType(DataType.TINYINT);
			case "smallint" -> created.setDataType(DataType.SMALLINT);
			case "int" -> created.setDataType(DataType.INT);
			case "bigint" -> created.setDataType(DataType.BIGINT);
			case "float" -> created.setDataType(DataType.REAL);
			case "double" -> created.setDataType(DataType.DOUBLE);
			case "string" -> created.setDataType(DataType.VARCHAR);
			case "binary" -> created.setDataType(DataType.VARBINARY);
			case "date" -> created.setDataType(DataType.DATE);
			case "timestamp_ntz" -> created.setDataType(DataType.TIMESTAMP);
			case "timestamp" -> created.setDataType(DataType.TIMESTAMP_WITH_TIMEZONE);
			default -> created.setDataType(DataType.DECIMAL).setLength(column.length() == null ? 10L : column.length())
					.setScale(column.scale() == null ? 0 : column.scale());
			}
			table.getColumns().add(created);
		}
		return table;
	}

	List<String> createTableSql(Table table) {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setCreateIfNotExists(false);
		registry.getOptions().setDecorateSchemaName(table.getSchemaName() != null);
		return registry.createSqlRequired(table, SqlType.CREATE).stream().map(o -> o.getSqlText()).toList();
	}

	/** Names and types of the query result, from DESCRIBE QUERY. */
	private List<Source> sources(Connection connection, String query, SqlParameterCollection evaluated,
			MigrationModel model) throws SQLException {
		List<Source> sources = new ArrayList<>();
		try (var statement = connection.prepareStatement("DESCRIBE QUERY " + query)) {
			if (evaluated != null) {
				prepareParameters(evaluated);
				evaluated.setBind(statement);
			}
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					String label = rows.getString(1), type = lower(rows.getString(2));
					if (label == null || label.isBlank())
						throw new IllegalArgumentException("Column " + (sources.size() + 1) + " of model "
								+ model.name() + " has no name; give it an alias");
					if (sources.stream().anyMatch(s -> s.label().equalsIgnoreCase(label)))
						throw new IllegalArgumentException("Model " + model.name() + " returns column " + label
								+ " more than once; Databricks names are case-insensitive");
					sources.add(new Source(label, type));
				}
			}
		}
		return sources;
	}

	/** The Databricks type of a bound parameter, for its CAST. */
	static String parameterType(Object value) {
		if (value == null || value instanceof CharSequence || value instanceof Character)
			return "STRING";
		if (value instanceof byte[])
			return "BINARY";
		if (value instanceof Boolean)
			return "BOOLEAN";
		if (value instanceof Byte || value instanceof Short || value instanceof Integer)
			return "INT";
		if (value instanceof Long)
			return "BIGINT";
		if (value instanceof Float)
			return "FLOAT";
		if (value instanceof Double)
			return "DOUBLE";
		if (value instanceof java.math.BigDecimal decimal) {
			int scale = Math.max(0, decimal.scale());
			int precision = Math.max(Math.max(decimal.precision() - decimal.scale(), 0) + scale, 1);
			if (precision > 38)
				throw new IllegalArgumentException("Databricks DECIMAL parameters hold at most 38 digits");
			return "DECIMAL(" + precision + "," + scale + ")";
		}
		if (value instanceof java.sql.Timestamp || value instanceof java.time.LocalDateTime)
			return "TIMESTAMP_NTZ";
		if (value instanceof java.time.Instant || value instanceof java.time.OffsetDateTime)
			return "TIMESTAMP";
		if (value instanceof java.sql.Date || value instanceof java.time.LocalDate)
			return "DATE";
		throw new IllegalArgumentException(
				"Unsupported Databricks model parameter type: " + value.getClass().getSimpleName());
	}

	private static void statement(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	@Override
	public String toString() {
		return "DatabricksMigrationModelExecutor[" + catalog + "." + defaultSchema + "]";
	}
}
