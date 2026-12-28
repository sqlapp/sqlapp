/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.model;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.model.MySqlModelCatalog.ColumnInfo;
import dev.sqlapp.data.db.dialect.mysql.model.MySqlModelCatalog.Name;
import dev.sqlapp.data.db.dialect.mysql.model.MySqlModelCatalog.Output;
import dev.sqlapp.data.db.dialect.mysql.sql.MySqlCreateViewFactory;
import dev.sqlapp.data.db.dialect.mysql.sql.MySqlCreateTableFactory;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.View;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelColumn;
import dev.sqlapp.data.schemas.migration.MigrationModelUnitTestDefinition;
import dev.sqlapp.data.schemas.migration.MigrationTreeStep;
import dev.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult;
import dev.sqlapp.jdbc.transform.AbstractMigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelOutputColumns;
import dev.sqlapp.jdbc.transform.MigrationModelRebuildPlan;
import dev.sqlapp.jdbc.transform.MigrationModelTransactions;
import dev.sqlapp.jdbc.transform.MigrationModelPublicationException;
import dev.sqlapp.jdbc.sql.SqlParser;

/**
 * MySQL-compatible staging SQL shared by explicitly supported engine providers.
 */
public abstract class AbstractMySqlFamilyMigrationModelExecutor extends AbstractMigrationModelExecutor {
	static final String STATE = "_sqlapp_transform_state";
	private static final String OWNER = "owner_id", FINGERPRINT = "fingerprint";
	private static final Set<DataType> TYPES = EnumSet.of(DataType.TINYINT, DataType.SMALLINT, DataType.MEDIUMINT,
			DataType.INT, DataType.BIGINT, DataType.UTINYINT, DataType.USMALLINT, DataType.UMEDIUMINT, DataType.UINT,
			DataType.UBIGINT, DataType.DECIMAL, DataType.NUMERIC, DataType.REAL, DataType.DOUBLE, DataType.BOOLEAN,
			DataType.CHAR, DataType.VARCHAR, DataType.NCHAR, DataType.NVARCHAR, DataType.BINARY, DataType.VARBINARY,
			DataType.DATE, DataType.TIME, DataType.TIMESTAMP);
	private Connection validatedConnection;
	private String database;
	private boolean fold;
	private final Set<MigrationModel> validatedModels = new HashSet<>();
	private final List<MigrationModel> selectedModels = new ArrayList<>();
	private Map<Name, Output> outputs = new LinkedHashMap<>();
	private final Map<String, String> fingerprints = new HashMap<>();
	private final Map<MigrationModel, String> knownRebuilds = new LinkedHashMap<>();
	private final Map<MigrationModel, String> notes = new HashMap<>();
	private final Set<MigrationModel> built = new HashSet<>();
	private boolean rebuildAllowed;
	private boolean runActive;
	private Connection runConnection;
	private final List<String> heldLocks = new ArrayList<>();
	private final Map<String, List<MySqlModelTreeSteps.StepTable>> stepTables = new LinkedHashMap<>();
	private final Map<String, Long> savedLockTimeouts = new LinkedHashMap<>();

	private record Stage(Table table, Map<String, String> types, List<ColumnInfo> columns) {
	}

	private record Rebuild(List<MySqlModelRebuild.Node> dropped, MigrationModelRebuildPlan summary) {
	}

	private final class ModelWarning extends SQLException {
		private static final long serialVersionUID = 1L;

		ModelWarning(java.sql.SQLWarning warning) {
			super(dialect.getProductName() + " model statement produced warnings (SQLSTATE " + warning.getSQLState()
					+ ", error code " + warning.getErrorCode()
					+ "); review types and convert values explicitly in the SELECT");
		}
	}

	protected AbstractMySqlFamilyMigrationModelExecutor(Dialect dialect) {
		super(dialect);
	}

	protected abstract String outputCollation();

	protected abstract String ownershipNamespace();

	/**
	 * Whether this product opts in to {@code beginRun}/{@code endRun} lock-timeout
	 * management, {@code GET_LOCK} run coordination and explicit {@code AUTO}/{@code DELETE}
	 * replacement settings. Derived products stay opted out until verified.
	 */
	protected boolean supportsExecutionControl() {
		return false;
	}

	/** Session timeout variables supported by this product, in save/restore order. */
	protected List<String> executionLockTimeoutVariables() {
		return List.of("innodb_lock_wait_timeout", "lock_wait_timeout");
	}

	/** Validates the product-specific range before issuing SQL or changing session state. */
	protected int executionLockTimeoutSeconds(Duration timeout) {
		return lockTimeoutSeconds(timeout);
	}

	/** Converts the lock timeout seconds to the unit expected by {@code variable}. */
	protected long executionLockTimeoutValue(String variable, int timeoutSeconds) {
		return timeoutSeconds;
	}

	/** Checks prerequisites for run coordination before changing session state. */
	protected void validateExecutionControlConnection(Connection connection) throws SQLException {
	}

	private void setExecutionLockTimeouts(Connection connection, Map<String, Long> values) throws SQLException {
		if (!values.isEmpty())
			execute(connection, "SET " + values.entrySet().stream()
					.map(entry -> "SESSION " + entry.getKey() + "=" + entry.getValue())
					.collect(Collectors.joining(",")), Map.of());
	}

	/**
	 * Whether this product opts in to {@code rebuildStructure} and {@code reviewModels}.
	 * Requires {@link #supportsExecutionControl()}. Derived products stay opted out
	 * until verified.
	 */
	protected boolean supportsStructuralRebuild() {
		return false;
	}

	/** Creates a fresh, product-specific dependency and loss inventory. */
	protected MySqlModelRebuild newRebuildCatalog() {
		return new MySqlModelRebuild();
	}

	protected abstract MigrationModelPublicationException publicationFailure(
			MigrationModelPublicationException.Outcome outcome, String target, Throwable cause);

	protected String columnDefaultExpression() {
		return "COLUMN_DEFAULT";
	}

	/**
	 * {@code INFORMATION_SCHEMA.VIEWS.SECURITY_TYPE} values a managed view may
	 * report. Managed views are created with {@code SQL SECURITY INVOKER}; an
	 * engine that does not record the clause overrides this.
	 */
	protected Set<String> managedViewSecurityTypes() {
		return Set.of("INVOKER");
	}

	/** CHECK_OPTION values recorded for views created without WITH CHECK OPTION. */
	protected Set<String> managedViewCheckOptions() {
		return Set.of("NONE");
	}

	/** Whether describing an existing view is safe on this engine. */
	protected boolean canDescribeView(String definition) {
		return true;
	}

	/**
	 * Storage engine named in stage and output DDL, or {@code null} to omit the
	 * clause for an engine that warns on it but still reports InnoDB.
	 */
	protected String tableEngine() {
		return "InnoDB";
	}

	/**
	 * Whether {@code SHOW FULL COLUMNS} of a view agrees with
	 * {@code INFORMATION_SCHEMA.COLUMNS}. When it does not, the columns of a staged
	 * view are read from {@code INFORMATION_SCHEMA.COLUMNS}, the source of the
	 * existing output.
	 */
	protected boolean showColumnsDescribesViews() {
		return true;
	}

	/** Creates the raw stage, including its row ordinal, before typed validation. */
	protected void createRawStage(Connection connection, String schema, String name, String ordinal,
			String selectSql, Map<String, Object> parameters) throws SQLException {
		execute(connection, "CREATE TEMPORARY TABLE " + qualified(schema, name) + " (" + identifier(ordinal)
				+ " BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY)"
				+ (tableEngine() == null ? "" : " ENGINE=" + tableEngine()) + " AS\n" + selectSql, parameters);
	}

	protected String connectionSettingsHint() {
		return "configure JDBC connectionTimeZone=UTC and forceConnectionTimeZoneToSession=true";
	}

	protected void validateSessionModes(Set<String> modes) {
	}

	/**
	 * Engine checks before preflight and each use of an already validated model.
	 */
	protected void validatePublicationConnection(Connection connection) throws SQLException {
	}

	protected String castBackType(String type) {
		return mysqlCastType(type);
	}

	protected MySqlCreateTableFactory tableFactory() {
		return new MySqlCreateTableFactory() {
			@Override
			protected MySqlSqlBuilder newSqlBuilder(Dialect dialect) {
				return new MySqlModelSqlBuilder(dialect);
			}
		};
	}

	@Override
	public boolean supportsTransactions() {
		return false;
	}

	@Override
	public String describeFailure(SQLException failure) {
		return failure instanceof MigrationModelPublicationException || failure instanceof ModelWarning
				|| failure instanceof SQLTimeoutException
				? failure.getMessage()
				: super.describeFailure(failure);
	}

	static int lockTimeoutSeconds(Duration timeout) {
		if (timeout == null)
			return 3;
		if (timeout.getNano() != 0 || timeout.getSeconds() < 1 || timeout.getSeconds() > 31_536_000L)
			throw new IllegalArgumentException(
					"MySQL lockTimeout must be whole seconds between 1 and 31536000: " + timeout);
		return (int) timeout.getSeconds();
	}

	static String lockName(String namespace, String database, String table) {
		return "sqlapp_tf_" + digest(namespace + "\u0000" + database + "\u0000" + table).substring(0, 54);
	}

	private void checkSettings(MigrationModelExecutionSettings settings) {
		Objects.requireNonNull(settings, "settings");
		if (!supportsExecutionControl()) {
			if (!settings.isDefault())
				throw new IllegalArgumentException(
						"This model engine does not support the replacement mode, lock timeout or structural rebuild settings: "
								+ settings);
			return;
		}
		if (settings.replacement() == MigrationModelExecutionSettings.Replacement.TRUNCATE)
			throw new IllegalArgumentException(dialect.getProductName()
					+ " Transform replaces rows with DELETE inside the per-model transaction because TRUNCATE commits implicitly; set replacement to AUTO or DELETE");
		if (settings.rebuildStructure() && !supportsStructuralRebuild())
			throw new IllegalArgumentException(
					"Structural rebuilds (rebuildStructure) are not supported on " + dialect.getProductName() + " yet");
		executionLockTimeoutSeconds(settings.lockTimeout());
	}

	@Override
	public List<String> reviewModels(Connection connection, List<MigrationModel> models,
			MigrationModelExecutionSettings settings) throws SQLException {
		checkSettings(settings);
		if (!supportsExecutionControl()) {
			validateModels(connection, models);
			return List.of();
		}
		boolean previousRebuild = rebuildAllowed;
		var previousBuilt = Set.copyOf(built);
		built.clear();
		rebuildAllowed = settings.rebuildStructure();
		try {
			validateModels(connection, models);
			if (knownRebuilds.isEmpty())
				return List.of();
			var targets = knownRebuilds.keySet().stream().map(this::name).toList();
			var snapshot = newRebuildCatalog().read(connection, targets, fold);
			var lines = new ArrayList<String>();
			for (var entry : knownRebuilds.entrySet()) {
				var plan = rebuildPlan(snapshot, entry.getKey());
				plan.summary().requireAllowed();
				lines.add(plan.summary().describe(entry.getValue()));
			}
			return List.copyOf(lines);
		} finally {
			rebuildAllowed = previousRebuild;
			built.clear();
			built.addAll(previousBuilt);
		}
	}

	@Override
	public void beginRun(Connection connection, List<MigrationModel> models, MigrationModelExecutionSettings settings)
			throws SQLException {
		beginRun(connection, models, List.of(), settings);
	}

	@Override
	public void beginRun(Connection connection, List<MigrationModel> models, List<MigrationTreeStep> steps,
			MigrationModelExecutionSettings settings) throws SQLException {
		if (!steps.isEmpty() && !supportsTreeSteps())
			throw new IllegalArgumentException("This model engine does not run tree steps (delivery 2) yet");
		checkSettings(settings);
		if (!supportsExecutionControl()) {
			super.beginRun(connection, models, steps, settings);
			return;
		}
		runActive = false;
		runConnection = null;
		heldLocks.clear();
		stepTables.clear();
		savedLockTimeouts.clear();
		notes.clear();
		built.clear();
		rebuildAllowed = settings.rebuildStructure();
		validateModels(connection, models);
		if (models.isEmpty() && !steps.isEmpty())
			validateSession(connection);
		if (models.isEmpty() && steps.isEmpty()) {
			runActive = true;
			runConnection = connection;
			return;
		}
		var checkedSteps = checkSteps(connection, steps, models);
		int timeoutSeconds = executionLockTimeoutSeconds(settings.lockTimeout());
		var locks = new TreeSet<String>();
		for (var model : models) {
			Name key = name(model);
			locks.add(lockName(ownershipNamespace(), key.database(), key.table()));
		}
		for (var tables : checkedSteps.values())
			for (var table : tables)
				locks.add(lockName(ownershipNamespace(), table.key().database(), table.key().table()));
		try {
			validateExecutionControlConnection(connection);
			List<String> variables = executionLockTimeoutVariables();
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery(
							"SELECT " + variables.stream().map(variable -> "@@session." + variable)
									.collect(Collectors.joining(",")))) {
				if (!rows.next())
					throw new SQLException("Could not read " + dialect.getProductName() + " Transform lock timeouts");
				for (int i = 0; i < variables.size(); i++) {
					long value = rows.getLong(i + 1);
					if (rows.wasNull())
						throw new SQLException("Missing Transform lock timeout: " + variables.get(i));
					savedLockTimeouts.put(variables.get(i), value);
				}
			}
			Map<String, Long> configured = new LinkedHashMap<>();
			variables.forEach(variable -> configured.put(variable, executionLockTimeoutValue(variable, timeoutSeconds)));
			setExecutionLockTimeouts(connection, configured);
			for (String lock : locks) {
				try (var statement = connection.prepareStatement("SELECT GET_LOCK(?,?)")) {
					statement.setString(1, lock);
					statement.setInt(2, timeoutSeconds);
					try (var rows = statement.executeQuery()) {
						rows.next();
						int acquired = rows.getInt(1);
						if (rows.wasNull())
							throw new SQLException(dialect.getProductName() + " Transform lock acquisition failed");
						if (acquired != 1)
							throw new SQLTimeoutException(dialect.getProductName()
									+ " Transform lock could not be acquired within " + timeoutSeconds + "s");
						heldLocks.add(lock);
					}
				}
			}
			// Recheck catalog, rebuild plans and step tables under the acquired locks against concurrent DDL.
			if (!models.isEmpty()) {
				validateModels(connection, models);
				if (!knownRebuilds.isEmpty()) {
					var snapshot = newRebuildCatalog().read(connection,
							knownRebuilds.keySet().stream().map(this::name).toList(), fold);
					for (var model : knownRebuilds.keySet())
						rebuildPlan(snapshot, model).summary().requireAllowed();
				}
			}
			if (!steps.isEmpty())
				stepTables.putAll(checkSteps(connection, steps, models));
			runActive = true;
			runConnection = connection;
		} catch (SQLException | RuntimeException failure) {
			try {
				endRun(connection);
			} catch (SQLException | RuntimeException cleanup) {
				failure.addSuppressed(cleanup);
			}
			throw failure;
		}
	}

	private Map<String, List<MySqlModelTreeSteps.StepTable>> checkSteps(Connection connection,
			List<MigrationTreeStep> steps, List<MigrationModel> models) throws SQLException {
		Map<String, List<MySqlModelTreeSteps.StepTable>> result = new LinkedHashMap<>();
		for (var step : steps) {
			List<String> problems = new ArrayList<>();
			var tables = MySqlModelTreeSteps.resolve(connection, step, database, fold, this::qualified, problems);
			for (var table : tables)
				for (var model : models)
					if (name(model).equals(table.key()))
						problems.add(table.relation() + " is the output of model " + model.name()
								+ "; a table has one writer");
			if (step.replacement() == MigrationTreeStep.Replacement.REPLACE && problems.isEmpty())
				tables = MySqlModelTreeSteps.replacementOrder(connection, tables, fold, this::qualified, problems);
			if (!problems.isEmpty())
				throw new IllegalArgumentException("Tree step " + step.name() + " cannot run; nothing was changed:"
						+ problems.stream().map(p -> System.lineSeparator() + "  " + p)
								.collect(Collectors.joining()));
			result.put(step.name(), tables);
		}
		return result;
	}

	@Override
	public JdbcTreeDataExecutionResult buildTreeStep(Connection connection, MigrationTreeStep step, TreeStepWork work)
			throws SQLException {
		if (!supportsTreeSteps())
			throw new UnsupportedOperationException("This model engine does not run tree steps (delivery 2) yet");
		if (!runActive || runConnection != connection || !connection.getAutoCommit())
			throw new IllegalStateException(
					"Call beginRun on an auto-commit connection before building " + dialect.getProductName()
							+ " tree steps");
		var tables = stepTables.get(step.name());
		if (tables == null)
			throw new IllegalStateException("Tree step " + step.name() + " was not checked by beginRun");
		List<MySqlModelTreeSteps.StepTable> order = List.of();
		if (step.replacement() == MigrationTreeStep.Replacement.REPLACE) {
			List<String> problems = new ArrayList<>();
			order = MySqlModelTreeSteps.replacementOrder(connection, tables, fold, this::qualified, problems);
			if (!problems.isEmpty())
				throw new IllegalArgumentException("Tree step " + step.name()
						+ " cannot replace its tables any more; nothing in this step was changed:"
						+ problems.stream().map(p -> System.lineSeparator() + "  " + p)
								.collect(Collectors.joining()));
		}
		final List<MySqlModelTreeSteps.StepTable> deleteOrder = order;
		final JdbcTreeDataExecutionResult[] result = new JdbcTreeDataExecutionResult[1];
		MigrationModelTransactions.publish(connection, () -> {
			if (step.replacement() == MigrationTreeStep.Replacement.REPLACE)
				for (var table : deleteOrder)
					execute(connection, "DELETE FROM " + table.relation(), Map.of());
			result[0] = work.run();
		}, (outcome, cause) -> publicationFailure(MigrationModelPublicationException.Outcome.valueOf(outcome.name()),
				"step " + step.name(), cause));
		return result[0];
	}

	@Override
	public void endRun(Connection connection) throws SQLException {
		if (!supportsExecutionControl())
			return;
		Throwable failure = null;
		try {
			for (int i = heldLocks.size() - 1; i >= 0; i--) {
				try (var statement = connection.prepareStatement("SELECT RELEASE_LOCK(?)")) {
					statement.setString(1, heldLocks.get(i));
					statement.executeQuery().close();
				} catch (SQLException | RuntimeException release) {
					if (failure == null)
						failure = release;
					else
						failure.addSuppressed(release);
				}
			}
			if (!savedLockTimeouts.isEmpty()) {
				try {
					setExecutionLockTimeouts(connection, savedLockTimeouts);
				} catch (SQLException | RuntimeException restore) {
					if (failure == null)
						failure = restore;
					else
						failure.addSuppressed(restore);
				}
			}
		} finally {
			heldLocks.clear();
			stepTables.clear();
			savedLockTimeouts.clear();
			runActive = false;
			runConnection = null;
			rebuildAllowed = false;
			built.clear();
		}
		if (failure instanceof SQLException sql)
			throw sql;
		if (failure instanceof RuntimeException runtime)
			throw runtime;
	}

	@Override
	public String buildNote(MigrationModel model) {
		return notes.get(model);
	}

	@Override
	public String identifier(String name) {
		if (name.codePointCount(0, name.length()) > 64)
			throw new IllegalArgumentException(dialect.getProductName() + " model identifiers must fit 64 characters");
		return dialect.quoteIdentifier(name);
	}

	@Override
	public String relation(MigrationModel model) {
		return qualified(model.schemaName() == null ? database : model.schemaName(), model.name());
	}

	@Override
	public String fixtureRelation(MigrationModelUnitTestDefinition.Fixture fixture) {
		return unionFixtureRelation(fixture);
	}

	@Override
	protected String literal(Object value) {
		if (value instanceof byte[] bytes)
			return "X'" + HexFormat.of().formatHex(bytes) + "'";
		if (value instanceof String || value instanceof Character)
			return "CONVERT(X'" + HexFormat.of().formatHex(value.toString().getBytes(StandardCharsets.UTF_8))
					+ "' USING utf8mb4)";
		return super.literal(value);
	}

	@Override
	public void validateModels(Connection connection, List<MigrationModel> models) throws SQLException {
		validateStorage(models);
		validatedConnection = null;
		validatedModels.clear();
		selectedModels.clear();
		outputs.clear();
		fingerprints.clear();
		knownRebuilds.clear();
		if (!connection.getAutoCommit())
			throw new IllegalArgumentException(
					dialect.getProductName() + " models require auto-commit; DDL cannot be rolled back");
		database = connection.getCatalog();
		if (database == null || database.isBlank())
			throw new IllegalArgumentException(
					dialect.getProductName() + " models require a default database in the JDBC connection");
		if (database.indexOf('`') >= 0)
			throw new IllegalArgumentException(
					dialect.getProductName() + " model database names containing backticks are unsupported");
		for (var model : models) {
			identifier(model.name());
			if (model.schemaName() != null)
				identifier(model.schemaName());
			if (STATE.equalsIgnoreCase(model.name()))
				throw new IllegalArgumentException(
						"Reserved " + dialect.getProductName() + " Transform relation: " + STATE);
			if (model.materialization() == MigrationModel.Materialization.VIEW && !model.parameters().isEmpty())
				throw new IllegalArgumentException(dialect.getProductName()
						+ " VIEW models currently require parameter-free SQL: " + model.name());
			for (var column : model.columns()) {
				if (!TYPES.contains(column.dataType()))
					throw new IllegalArgumentException(
							"Unsupported " + dialect.getProductName() + " model type: " + column.typeText());
				if (column.dataType().isBinary() && column.length() == null)
					throw new IllegalArgumentException(dialect.getProductName()
							+ " binary model columns require an explicit length: " + column.name());
				long length = column.length() == null ? 0 : column.length();
				if ((column.dataType().isCharacter()
						&& length > (column.dataType() == DataType.CHAR || column.dataType() == DataType.NCHAR ? 255
								: 16383))
						|| (column.dataType() == DataType.BINARY && length > 255)
						|| (column.dataType() == DataType.VARBINARY && length > 65535))
					throw new IllegalArgumentException("Declared " + dialect.getProductName()
							+ " model column exceeds native scalar length limits: " + column.name());
				if ((column.dataType() == DataType.DECIMAL || column.dataType() == DataType.NUMERIC)
						&& (length == 0 || length > 65 || column.scale() != null && column.scale() > 30))
					throw new IllegalArgumentException(dialect.getProductName()
							+ " decimal model columns require precision 1..65 and scale 0..30: " + column.name());
				if ((column.dataType() == DataType.TIME || column.dataType() == DataType.TIMESTAMP) && length > 6)
					throw new IllegalArgumentException(
							dialect.getProductName() + " temporal model precision must be 0..6: " + column.name());
				if ((column.dataType() == DataType.REAL || column.dataType() == DataType.DOUBLE)
						&& model.primaryKey().stream().anyMatch(key -> key.equalsIgnoreCase(column.name())))
					throw new IllegalArgumentException(dialect.getProductName()
							+ " model primary keys require non-floating types: " + column.name());
			}
		}
		if (models.isEmpty())
			return;
		validateSession(connection);
		List<Name> names = new ArrayList<>();
		for (var model : models) {
			names.add(name(model));
			if (model.materialization() != MigrationModel.Materialization.VIEW || rebuildAllowed)
				names.add(new Name(name(model).database(), STATE));
		}
		names = names.stream().distinct().toList();
		outputs = MySqlModelCatalog.read(connection, names, fold, columnDefaultExpression(),
				managedViewSecurityTypes(), managedViewCheckOptions(), this::canDescribeView);
		for (var model : models) {
			Output output = outputs.get(name(model));
			if (output == null)
				continue;
			boolean view = model.materialization() == MigrationModel.Materialization.VIEW;
			boolean existingView = "VIEW".equals(output.type);
			boolean existingTable = "BASE TABLE".equals(output.type);
			boolean owned = existingView ? ownedView(model, output.definition)
					: existingTable && ownedTable(model, output.comment);
			if (!owned)
				throw unmanaged(model, output, false);
			if (view != existingView) {
				if (!rebuildAllowed || output.rebuildUnsafe)
					throw unmanaged(model, output, true);
				knownRebuilds.put(model, (existingView ? "VIEW" : "TABLE") + " -> " + (view ? "VIEW" : "TABLE"));
				continue;
			}
			if (view) {
				if (output.unsafe)
					throw unmanaged(model, output, true);
				continue;
			}
			if (rebuildAllowed) {
				if (output.rebuildUnsafe)
					throw unmanaged(model, output, true);
				if (model.hasDeclaredColumns()) {
					if (declaredSchemaChanged(model, output))
						knownRebuilds.put(model, "columns or primary key changed");
					else if (output.unsafe)
						throw unmanaged(model, output, true);
				}
			} else if (output.unsafe) {
				throw unmanaged(model, output, true);
			}
		}
		List<String> queries = new ArrayList<>();
		for (var state : names.stream().filter(n -> STATE.equals(n.table())).toList()) {
			Output output = outputs.get(state);
			if (output == null)
				continue;
			if (!"BASE TABLE".equals(output.type) || output.unsafe || !stateMarker(state).equals(output.comment)
					|| !output.primaryKey.equals(List.of(OWNER)) || !output.columns.equals(stateColumns()))
				throw new IllegalArgumentException(dialect.getProductName()
						+ " Transform lineage table is unmanaged or changed: " + qualified(state.database(), STATE));
			queries.add("SELECT " + identifier(OWNER) + "," + identifier(FINGERPRINT) + " FROM "
					+ qualified(state.database(), STATE));
		}
		if (!queries.isEmpty())
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery(String.join(" UNION ALL ", queries))) {
				while (rows.next())
					fingerprints.put(rows.getString(1), rows.getString(2));
			}
		validatedConnection = connection;
		validatedModels.addAll(models);
		selectedModels.addAll(models);
	}

	private void validateSession(Connection connection) throws SQLException {
		validatePublicationConnection(connection);
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"SELECT @@session.sql_mode,@@session.innodb_strict_mode,@@lower_case_table_names,@@session.time_zone,@@character_set_connection")) {
			rows.next();
			Set<String> modes = Set.of(rows.getString(1).toUpperCase(Locale.ROOT).split(","));
			if ((!modes.contains("STRICT_ALL_TABLES") && !modes.contains("STRICT_TRANS_TABLES"))
					|| !modes.contains("NO_ZERO_DATE") || !modes.contains("NO_ZERO_IN_DATE")
					|| !modes.contains("ERROR_FOR_DIVISION_BY_ZERO") || !modes.contains("NO_ENGINE_SUBSTITUTION")
					|| !rows.getBoolean(2))
				throw new IllegalArgumentException(dialect.getProductName()
						+ " models require strict SQL mode, NO_ZERO_DATE, NO_ZERO_IN_DATE, ERROR_FOR_DIVISION_BY_ZERO, NO_ENGINE_SUBSTITUTION and innodb_strict_mode");
			validateSessionModes(modes);
			fold = rows.getInt(3) != 0;
			if (!"+00:00".equals(rows.getString(4)) || !"utf8mb4".equalsIgnoreCase(rows.getString(5)))
				throw new IllegalArgumentException(dialect.getProductName()
						+ " models require session time_zone='+00:00' and character_set_connection=utf8mb4; "
						+ connectionSettingsHint());
		}
	}

	private IllegalArgumentException unmanaged(MigrationModel model, Output output, boolean owned) {
		return new IllegalArgumentException(dialect.getProductName()
				+ " output is unmanaged, changed, non-InnoDB or has unsupported constraints/indexes, defaults, generated/invisible columns, triggers, partitions or referencing FKs: "
				+ relation(model) + " (catalog type=" + output.type + ", unsafe metadata=" + output.unsafe
				+ ", ownership matches=" + owned + ")");
	}

	private boolean declaredSchemaChanged(MigrationModel model, Output existing) {
		List<ColumnInfo> expected = new ArrayList<>();
		for (var column : model.columns()) {
			boolean pk = model.primaryKey().stream().anyMatch(key -> key.equalsIgnoreCase(column.name()));
			expected.add(declaredColumnInfo(column, pk));
		}
		List<String> expectedPk = model.primaryKey().stream().map(key -> key.toLowerCase(Locale.ROOT)).toList();
		return !Set.copyOf(existing.columns).equals(Set.copyOf(expected)) || !existing.primaryKey.equals(expectedPk);
	}

	private ColumnInfo declaredColumnInfo(MigrationModelColumn column, boolean primaryKey) {
		DataType type = column.dataType();
		Long length = column.length();
		Integer scale = column.scale();
		String collation = type.isCharacter() ? outputCollation() : null;
		String sqlType = switch (type) {
		case TINYINT, BOOLEAN -> "tinyint";
		case SMALLINT -> "smallint";
		case MEDIUMINT -> "mediumint";
		case INT -> "int";
		case BIGINT -> "bigint";
		case UTINYINT -> "tinyint unsigned";
		case USMALLINT -> "smallint unsigned";
		case UMEDIUMINT -> "mediumint unsigned";
		case UINT -> "int unsigned";
		case UBIGINT -> "bigint unsigned";
		case REAL -> "float";
		case DOUBLE -> "double";
		case DECIMAL, NUMERIC -> "decimal(" + length + "," + (scale == null ? 0 : scale) + ")";
		case CHAR, NCHAR -> "char(" + (length == null ? 1 : length) + ")";
		case VARCHAR, NVARCHAR -> "varchar(" + (length == null ? 255 : length) + ")";
		case BINARY -> "binary(" + length + ")";
		case VARBINARY -> "varbinary(" + length + ")";
		case DATE -> "date";
		case TIME -> length == null || length == 0 ? "time" : "time(" + length + ")";
		case TIMESTAMP -> length == null || length == 0 ? "datetime" : "datetime(" + length + ")";
		default -> throw new IllegalArgumentException(
				"Unsupported " + dialect.getProductName() + " model type: " + column.typeText());
		};
		return new ColumnInfo(column.name(), sqlType, collation, !primaryKey && !column.notNull());
	}

	private Rebuild rebuildPlan(MySqlModelRebuild snapshot, MigrationModel model) {
		Name targetKey = name(model);
		var dropped = snapshot.dependentsFirst(targetKey);
		var refusals = new ArrayList<String>();
		var losses = new ArrayList<String>();
		var views = new ArrayList<String>();
		for (var node : dropped) {
			String rel = qualified(node.database(), node.table());
			var fks = snapshot.incomingForeignKeys(node.key());
			if (!fks.isEmpty())
				refusals.add(rel + " is referenced by foreign key(s): " + String.join(", ", fks));
			if (!node.key().equals(targetKey)) {
				MigrationModel dependent = selectedModels.stream().filter(m -> name(m).equals(node.key())).findFirst()
						.orElse(null);
				if (!node.isView() || dependent == null
						|| dependent.materialization() != MigrationModel.Materialization.VIEW)
					refusals.add(rel
							+ " depends on it but is not a selected managed VIEW; select every managed dependent view");
				else if (built.contains(dependent) || selectedModels.indexOf(dependent) <= selectedModels.indexOf(model))
					refusals.add(rel + " must be built after " + relation(model) + "; declare its model reference");
				else {
					Output depOut = outputs.get(node.key());
					if (depOut == null || depOut.rebuildUnsafe || !"VIEW".equals(depOut.type)
							|| !ownedView(dependent, depOut.definition))
						refusals.add(rel + " is unmanaged or has unsupported view metadata");
				}
				views.add(rel);
			}
			for (String loss : snapshot.losses(node.key()))
				losses.add(rel + ": " + loss);
		}
		return new Rebuild(dropped, new MigrationModelRebuildPlan(relation(model), views, losses, refusals));
	}

	private void rebuild(Connection connection, MigrationModel model, String reason) throws SQLException {
		if (!rebuildAllowed || built.contains(model))
			throw new IllegalStateException(
					dialect.getProductName() + " rebuild is not allowed at this point: " + model.name());
		var snapshot = newRebuildCatalog().read(connection, List.of(name(model)), fold);
		var plan = rebuildPlan(snapshot, model);
		plan.summary().requireAllowed();
		boolean droppedAny = false;
		try {
			for (var node : plan.dropped()) {
				droppedAny = true;
				execute(connection,
						"DROP " + (node.isView() ? "VIEW " : "TABLE ") + qualified(node.database(), node.table()),
						Map.of());
				outputs.remove(node.key());
				knownRebuilds.entrySet().removeIf(entry -> name(entry.getKey()).equals(node.key()));
			}
		} catch (SQLException | RuntimeException failure) {
			if (droppedAny && !(failure instanceof MigrationModelPublicationException))
				throw publicationFailure(MigrationModelPublicationException.Outcome.COMMIT_UNCERTAIN, relation(model),
						failure);
			throw failure;
		}
		notes.put(model, plan.summary().describe(reason).replaceFirst("^rebuild ", "rebuilt "));
	}

	private void deleteOrphanLineage(Connection connection, String database, String owner) throws SQLException {
		if (owner == null || !outputs.containsKey(new Name(database, STATE)))
			return;
		try (var statement = connection.prepareStatement(
				"DELETE FROM " + qualified(database, STATE) + " WHERE " + identifier(OWNER) + "=?")) {
			statement.setString(1, owner);
			statement.executeUpdate();
		}
		fingerprints.remove(owner);
	}

	private void ensureValidated(Connection connection, MigrationModel model) throws SQLException {
		if (validatedConnection != connection || !connection.getAutoCommit()
				|| !Objects.equals(database, connection.getCatalog()) || !validatedModels.contains(model))
			validateModels(connection, List.of(model));
		else
			validatePublicationConnection(connection);
	}

	@Override
	public IncrementalState incrementalState(Connection connection, MigrationModel model) throws SQLException {
		ensureValidated(connection, model);
		Output output = outputs.get(name(model));
		return output == null ? new IncrementalState(false, null)
				: new IncrementalState(true, fingerprints.get(output.comment));
	}

	@Override
	public void materialize(Connection connection, MigrationModel model, String selectSql) throws SQLException {
		if (model.isIncremental())
			throw new IllegalArgumentException("Use materializeIncremental with a lineage fingerprint");
		ensureValidated(connection, model);
		validatedModels.remove(model);
		if (model.materialization() == MigrationModel.Materialization.VIEW)
			buildView(connection, model, selectSql);
		else
			buildTable(connection, model, selectSql, false, null);
	}

	@Override
	public void materializeIncremental(Connection connection, MigrationModel model, String selectSql,
			boolean incremental, String fingerprint) throws SQLException {
		if (!model.isIncremental())
			throw new IllegalArgumentException("Incremental publication requires an INCREMENTAL model");
		if (fingerprint == null || fingerprint.isBlank() || fingerprint.length() > 256)
			throw new IllegalArgumentException(
					dialect.getProductName() + " lineage fingerprint must contain 1..256 characters");
		ensureValidated(connection, model);
		if (incremental && !fingerprint.equals(incrementalState(connection, model).fingerprint()))
			throw new IllegalArgumentException(dialect.getProductName()
					+ " incremental lineage is missing or changed; review and use fullRefresh: " + model.name());
		validatedModels.remove(model);
		buildTable(connection, model, selectSql, incremental, fingerprint);
	}

	private void buildView(Connection connection, MigrationModel model, String selectSql) throws SQLException {
		String stageName = stageName(), stage = qualified(name(model).database(), stageName);
		String marker = prefix("view", name(model)) + UUID.randomUUID();
		String query = "SELECT _sqlapp_view.* FROM (\n" + selectSql + "\n) AS _sqlapp_view WHERE '" + marker + "'='"
				+ marker + "'";
		boolean created = false;
		boolean rebuilt = false;
		Throwable failure = null;
		try {
			try {
				createView(connection, stageName, name(model).database(), query, false);
				created = true;
			} catch (ModelWarning warning) {
				created = true;
				throw warning;
			}
			Output existing = outputs.get(name(model));
			boolean kindChanged = existing != null && !"VIEW".equals(existing.type);
			boolean columnsChanged = existing != null && "VIEW".equals(existing.type)
					&& !Set.copyOf(existing.columns)
							.equals(Set.copyOf(showColumnsDescribesViews() ? readStage(connection, stage, null).columns()
									: catalogColumns(connection, name(model).database(), stageName)));
			String oldOwner = null;
			if (kindChanged || columnsChanged) {
				if (!rebuildAllowed)
					throw new IllegalArgumentException("Existing " + dialect.getProductName()
							+ " VIEW columns changed; preserve or move the view aside: " + relation(model));
				if (kindChanged && "BASE TABLE".equals(existing.type))
					oldOwner = existing.comment;
				rebuild(connection, model, kindChanged ? "TABLE -> VIEW" : "view columns changed");
				rebuilt = true;
				existing = null;
			}
			try {
				createView(connection, model.name(), name(model).database(), query, existing != null);
				if (oldOwner != null)
					deleteOrphanLineage(connection, name(model).database(), oldOwner);
				built.add(model);
			} catch (SQLException publication) {
				throw publicationFailure(MigrationModelPublicationException.Outcome.COMMIT_UNCERTAIN, relation(model),
						publication);
			}
		} catch (SQLException | RuntimeException e) {
			if (rebuilt && !(e instanceof MigrationModelPublicationException)) {
				var uncertain = publicationFailure(MigrationModelPublicationException.Outcome.COMMIT_UNCERTAIN,
						relation(model), e);
				failure = uncertain;
				throw uncertain;
			}
			failure = e;
			throw e;
		} finally {
			if (created)
				try {
					execute(connection, "DROP VIEW " + stage, Map.of());
				} catch (SQLException cleanup) {
					if (failure != null)
						failure.addSuppressed(cleanup);
					else
						throw publicationFailure(MigrationModelPublicationException.Outcome.PUBLISHED_CLEANUP_FAILED,
								relation(model), cleanup);
				}
		}
	}

	private List<ColumnInfo> catalogColumns(Connection connection, String database, String name) throws SQLException {
		List<ColumnInfo> columns = new ArrayList<>();
		try (var statement = connection.prepareStatement(
				"SELECT COLUMN_NAME,COLUMN_TYPE,COLLATION_NAME,IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS"
						+ " WHERE TABLE_SCHEMA=? AND TABLE_NAME=? ORDER BY ORDINAL_POSITION")) {
			statement.setString(1, database);
			statement.setString(2, name);
			try (var rows = statement.executeQuery()) {
				while (rows.next())
					columns.add(new ColumnInfo(rows.getString(1), rows.getString(2), rows.getString(3),
							"YES".equals(rows.getString(4))));
			}
		}
		return columns;
	}

	private void createView(Connection connection, String name, String database, String query, boolean replace)
			throws SQLException {
		View view = new View(name);
		view.setSchemaName(database);
		view.setStatement(query);
		view.setDialect(dialect);
		view.getSpecifics().put(MySqlCreateViewFactory.SECURITY_TYPE, "INVOKER");
		var registry = dialect.createSqlFactoryRegistry();
		var factory = new MySqlCreateViewFactory() {
			@Override
			protected MySqlSqlBuilder newSqlBuilder(Dialect dialect) {
				return new MySqlModelSqlBuilder(dialect);
			}
		};
		factory.setDialect(dialect);
		factory.setSqlFactoryRegistry(registry);
		for (var operation : factory.createSql(view)) {
			String sql = operation.getSqlText();
			// The factory has no CREATE OR REPLACE option.
			if (replace)
				sql = "CREATE OR REPLACE " + sql.substring("CREATE ".length());
			execute(connection, sql, Map.of());
		}
	}

	private void buildTable(Connection connection, MigrationModel model, String selectSql, boolean incremental,
			String fingerprint) throws SQLException {
		List<String> stages = new ArrayList<>();
		Throwable failure = null;
		boolean published = false;
		try {
			String ordinal = "_sqlapp_row_" + UUID.randomUUID().toString().replace("-", "");
			String rawName = stageName(), raw = qualified(database, rawName);
			Map<String, Object> parameters = new HashMap<>(model.parameters());
			if (model.isIncremental())
				parameters.put(MigrationModel.INCREMENTAL_PARAMETER, incremental);
			try {
				createRawStage(connection, database, rawName, ordinal, selectSql, parameters);
			} catch (ModelWarning warning) {
				stages.add(raw);
				throw warning;
			}
			stages.add(raw);
			Stage source = readStage(connection, raw, ordinal);
			MigrationModelOutputColumns.validate(model,
					source.table().getColumns().stream().map(Column::getName).toList(), false);
			Table desired = table(model.name(), name(model).database());
			if (model.hasDeclaredColumns())
				MigrationModelOutputColumns.populate(model, desired);
			else
				for (var column : source.table().getColumns())
					desired.getColumns().add(column.clone().setIdentity(false));
			for (var column : desired.getColumns()) {
				if (!MigrationModel.NAME_PATTERN.matcher(column.getName()).matches())
					throw new IllegalArgumentException(dialect.getProductName()
							+ " table models require simple output column aliases: " + column.getName());
				if (!TYPES.contains(column.getDataType()))
					throw new IllegalArgumentException("Unsupported inferred " + dialect.getProductName()
							+ " model type; cast it explicitly in the SELECT: " + column.getName());
				if (column.getDataType().isCharacter())
					column.setCharacterSet("utf8mb4").setCollation(outputCollation());
			}
			if (!model.primaryKey().isEmpty()) {
				desired.setPrimaryKey(
						model.primaryKey().stream().map(key -> find(desired, key)).toArray(Column[]::new));
				// Both engines always store this name; MariaDB warns for an ignored custom
				// name.
				desired.getConstraints().getPrimaryKeyConstraint().setName("PRIMARY");
			}
			String typedName = stageName(), typed = qualified(database, typedName);
			Table typedTable = desired.clone().setName(typedName).setSchemaName(database);
			typedTable.getColumns().add(new Column(ordinal).setDataType(DataType.BIGINT).setNullable(false));
			if (typedTable.getConstraints().getPrimaryKeyConstraint() != null)
				typedTable.getConstraints().getPrimaryKeyConstraint().setName("PRIMARY");
			createTable(connection, typedTable, true);
			stages.add(typed);
			String columns = columns(desired, null);
			String projection = desired.getColumns().stream()
					.map(column -> identifier(find(source.table(), column.getName()).getName()))
					.collect(Collectors.joining(","));
			execute(connection, "INSERT INTO " + typed + " (" + columns + "," + identifier(ordinal) + ") SELECT "
					+ projection + "," + identifier(ordinal) + " FROM " + raw, Map.of());
			validateRows(connection, model, desired, source, raw, typed, ordinal);
			Stage actual = readStage(connection, typed, ordinal);
			Output existing = outputs.get(name(model));
			boolean kindChanged = existing != null && !"BASE TABLE".equals(existing.type);
			List<String> expectedPk = model.primaryKey().stream()
					.map(key -> find(desired, key).getName().toLowerCase(Locale.ROOT)).toList();
			boolean schemaChanged = existing != null && "BASE TABLE".equals(existing.type)
					&& (!Set.copyOf(existing.columns).equals(Set.copyOf(actual.columns()))
							|| !existing.primaryKey.equals(expectedPk));
			boolean rebuilt = false;
			String oldOwner = null;
			if (kindChanged || schemaChanged) {
				if (incremental)
					throw new IllegalArgumentException("Existing " + dialect.getProductName()
							+ " incremental model columns or primary key changed; review and use fullRefresh with rebuildStructure: "
							+ relation(model));
				if (!rebuildAllowed)
					throw new IllegalArgumentException("Existing " + dialect.getProductName()
							+ " model columns or primary key changed; fullRefresh does not alter schema. Preserve or move the output aside: "
							+ relation(model));
				if ("BASE TABLE".equals(existing.type))
					oldOwner = existing.comment;
				rebuild(connection, model, kindChanged ? "VIEW -> TABLE" : "columns or primary key changed");
				rebuilt = true;
				existing = null;
			} else if (existing != null && existing.unsafe) {
				throw unmanaged(model, existing, true);
			}
			try {
				if (fingerprint != null)
					ensureState(connection, name(model).database());
				String owner = existing == null ? prefix("table", name(model)) + UUID.randomUUID() : existing.comment;
				if (existing == null)
					createTable(connection, desired.setRemarks(owner), false);
				publish(connection, model, desired, typed, owner, oldOwner, incremental, fingerprint);
				published = true;
				built.add(model);
			} catch (SQLException | RuntimeException publication) {
				if (rebuilt && !(publication instanceof MigrationModelPublicationException))
					throw publicationFailure(MigrationModelPublicationException.Outcome.COMMIT_UNCERTAIN,
							relation(model), publication);
				throw publication;
			}
		} catch (SQLException | RuntimeException e) {
			failure = e;
			throw e;
		} finally {
			boolean safe = false;
			try {
				safe = connection.getAutoCommit();
			} catch (SQLException inspection) {
				if (failure != null)
					failure.addSuppressed(inspection);
				else
					failure = publicationFailure(MigrationModelPublicationException.Outcome.PUBLISHED_CLEANUP_FAILED,
							relation(model), inspection);
			}
			if (safe)
				for (int i = stages.size() - 1; i >= 0; i--)
					try {
						execute(connection, "DROP TEMPORARY TABLE " + stages.get(i), Map.of());
					} catch (SQLException cleanup) {
						if (failure != null)
							failure.addSuppressed(cleanup);
						else
							failure = publicationFailure(
									MigrationModelPublicationException.Outcome.PUBLISHED_CLEANUP_FAILED,
									relation(model), cleanup);
					}
			if (published && failure instanceof SQLException sql)
				throw sql;
		}
	}

	private void publish(Connection connection, MigrationModel model, Table table, String stage, String owner,
			String oldOwner, boolean incremental, String fingerprint) throws SQLException {
		String target = relation(model), columns = columns(table, null);
		MigrationModelTransactions.publish(connection, () -> {
			if (incremental) {
				String on = model.primaryKey().stream().map(key -> "d." + identifier(find(table, key).getName()) + "=s."
						+ identifier(find(table, key).getName())).collect(Collectors.joining(" AND "));
				List<Column> updates = table.getColumns().stream()
						.filter(c -> model.primaryKey().stream().noneMatch(k -> k.equalsIgnoreCase(c.getName())))
						.toList();
				if (!updates.isEmpty())
					execute(connection,
							"UPDATE " + target + " AS d JOIN " + stage + " AS s ON " + on + " SET "
									+ updates.stream()
											.map(c -> "d." + identifier(c.getName()) + "=s." + identifier(c.getName()))
											.collect(Collectors.joining(",")),
							Map.of());
				execute(connection,
						"INSERT INTO " + target + " (" + columns + ") SELECT " + columns(table, "s") + " FROM " + stage
								+ " AS s LEFT JOIN " + target + " AS d ON " + on + " WHERE d."
								+ identifier(find(table, model.primaryKey().getFirst()).getName()) + " IS NULL",
						Map.of());
			} else {
				execute(connection, "DELETE FROM " + target, Map.of());
				execute(connection, "INSERT INTO " + target + " (" + columns + ") SELECT " + columns + " FROM " + stage,
						Map.of());
			}
			String state = qualified(name(model).database(), STATE);
			if (outputs.containsKey(new Name(name(model).database(), STATE))) {
				if (oldOwner != null && !oldOwner.equals(owner))
					try (var statement = connection
							.prepareStatement("DELETE FROM " + state + " WHERE " + identifier(OWNER) + "=?")) {
						statement.setString(1, oldOwner);
						statement.executeUpdate();
					}
				try (var statement = connection
						.prepareStatement("DELETE FROM " + state + " WHERE " + identifier(OWNER) + "=?")) {
					statement.setString(1, owner);
					statement.executeUpdate();
				}
				if (fingerprint != null)
					try (var statement = connection.prepareStatement("INSERT INTO " + state + " (" + identifier(OWNER)
							+ "," + identifier(FINGERPRINT) + ") VALUES (?,?)")) {
						statement.setString(1, owner);
						statement.setString(2, fingerprint);
						statement.executeUpdate();
					}
			}
		}, (outcome, cause) -> publicationFailure(MigrationModelPublicationException.Outcome.valueOf(outcome.name()),
				target, cause));
		if (oldOwner != null && !oldOwner.equals(owner))
			fingerprints.remove(oldOwner);
		if (fingerprint == null)
			fingerprints.remove(owner);
		else
			fingerprints.put(owner, fingerprint);
	}

	private void validateRows(Connection connection, MigrationModel model, Table desired, Stage source, String raw,
			String typed, String ordinal) throws SQLException {
		List<String> conditions = new ArrayList<>();
		for (var column : desired.getColumns()) {
			String original = find(source.table(), column.getName()).getName(),
					nativeType = source.types().get(original);
			String left = "r." + identifier(original), right = "t." + identifier(column.getName());
			String back = "CAST(" + right + " AS " + castBackType(nativeType) + ")";
			if (character(nativeType)) {
				left = "CAST(CONVERT(" + left + " USING utf8mb4) AS BINARY)";
				back = "CAST(" + back + " AS BINARY)";
			}
			conditions.add("NOT(" + left + " <=> " + back + ")");
			if (column.getDataType().isBinary())
				conditions.add("NOT(OCTET_LENGTH(r." + identifier(original) + ") <=> OCTET_LENGTH(" + right + "))");
			if (column.getDataType() == DataType.BOOLEAN)
				conditions.add(right + " NOT IN (0,1)");
		}
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"SELECT COUNT(*) FROM " + raw + " AS r JOIN " + typed + " AS t ON r." + identifier(ordinal)
								+ "=t." + identifier(ordinal) + " WHERE " + String.join(" OR ", conditions))) {
			rows.next();
			if (rows.getLong(1) != 0)
				throw new IllegalArgumentException("Model " + model.name()
						+ " has values changed by implicit conversion; convert values explicitly in the SELECT");
			if (statement.getWarnings() != null)
				throw new IllegalArgumentException(dialect.getProductName()
						+ " model conversion validation produced warnings; convert values explicitly in the SELECT");
		}
	}

	protected static String mysqlCastType(String type) {
		String lower = type.toLowerCase(Locale.ROOT);
		if (lower.matches("(tinyint|smallint|mediumint|int|bigint)(\\(\\d+\\))?( unsigned)?"))
			return lower.endsWith("unsigned") ? "UNSIGNED" : "SIGNED";
		if (lower.matches("(decimal|numeric)\\(\\d+,\\d+\\)( unsigned)?"))
			return lower.replace(" unsigned", "");
		if (lower.startsWith("double"))
			return "DOUBLE";
		if (lower.startsWith("float"))
			return "FLOAT";
		if (character(lower))
			return "CHAR CHARACTER SET utf8mb4";
		if (lower.matches("(varbinary|binary)\\(\\d+\\)") || lower.matches("(tiny|medium|long)?blob"))
			return "BINARY";
		if (lower.equals("date"))
			return "DATE";
		if (lower.matches("(datetime|timestamp)(\\([0-6]\\))?"))
			return lower.replace("timestamp", "datetime");
		if (lower.matches("time(\\([0-6]\\))?"))
			return lower;
		throw new IllegalArgumentException(
				"Unsupported MySQL-compatible SELECT type; cast it explicitly in the model SQL: " + type);
	}

	private static boolean character(String type) {
		return type.matches("(var)?char\\(\\d+\\)") || type.matches("(tiny|medium|long)?text");
	}

	private Stage readStage(Connection connection, String relation, String ordinal) throws SQLException {
		Map<String, String> types = new LinkedHashMap<>();
		List<ColumnInfo> columns = new ArrayList<>();
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SHOW FULL COLUMNS FROM " + relation)) {
			while (rows.next()) {
				String field = rows.getString("Field");
				if (field.equals(ordinal))
					continue;
				if (types.keySet().stream().anyMatch(key -> key.equalsIgnoreCase(field)))
					throw new IllegalArgumentException(
							"Ambiguous " + dialect.getProductName() + " SELECT column labels: " + field);
				types.put(field, rows.getString("Type"));
				columns.add(new ColumnInfo(field, rows.getString("Type"), rows.getString("Collation"),
						"YES".equals(rows.getString("Null"))));
			}
		}
		Table table = new Table();
		table.setDialect(dialect);
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"SELECT " + types.keySet().stream().map(this::identifier).collect(Collectors.joining(","))
								+ " FROM " + relation + " WHERE 1=0")) {
			dev.sqlapp.util.DbUtils.setColumnMetadata(dialect, rows, table);
			for (var column : table.getColumns()) {
				String type = types.get(column.getName());
				if (type.startsWith("tinyint"))
					column.setDataType(type.contains("unsigned") ? DataType.UTINYINT : DataType.TINYINT)
							.setDataTypeName(null).setLength(null).setScale(null);
				if (type.startsWith("float"))
					column.setDataType(DataType.REAL).setDataTypeName(null).setLength(null).setScale(null);
				if (column.getDataType() == DataType.TIMESTAMP || column.getDataType() == DataType.TIME) {
					var precision = Pattern.compile("\\(([0-6])\\)").matcher(type);
					column.setLength(precision.find() ? Long.valueOf(precision.group(1)) : 0L).setScale(null);
				}
			}
		}
		return new Stage(table, types, columns);
	}

	private Table table(String name, String database) {
		Table table = new Table(name).setSchemaName(database);
		table.setDialect(dialect);
		table.setCharacterSet("utf8mb4").setCollation(outputCollation());
		if (tableEngine() != null)
			table.getSpecifics().put("ENGINE", tableEngine());
		return table;
	}

	protected void createTable(Connection connection, Table table, boolean temporary) throws SQLException {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setCreateIfNotExists(false);
		var factory = tableFactory();
		factory.setDialect(dialect);
		factory.setSqlFactoryRegistry(registry);
		for (var operation : factory.createSql(table)) {
			String sql = operation.getSqlText();
			if (temporary) {
				if (!sql.startsWith("CREATE TABLE "))
					throw new IllegalArgumentException(
							"Unexpected " + dialect.getProductName() + " temporary-table DDL");
				sql = "CREATE TEMPORARY TABLE " + sql.substring("CREATE TABLE ".length());
			}
			try {
				execute(connection, sql, Map.of());
			} catch (ModelWarning warning) {
				if (temporary)
					try {
						execute(connection, "DROP TEMPORARY TABLE " + qualified(table.getSchemaName(), table.getName()),
								Map.of());
					} catch (SQLException cleanup) {
						warning.addSuppressed(cleanup);
					}
				throw warning;
			}
		}
	}

	private void ensureState(Connection connection, String database) throws SQLException {
		Name state = new Name(database, STATE);
		if (outputs.containsKey(state))
			return;
		Table table = table(STATE, database).setRemarks(stateMarker(state));
		table.getColumns().add(new Column(OWNER).setDataType(DataType.VARCHAR).setLength(192L).setNullable(false)
				.setCharacterSet("ascii").setCollation("ascii_bin"));
		table.getColumns().add(new Column(FINGERPRINT).setDataType(DataType.VARCHAR).setLength(256L).setNullable(false)
				.setCharacterSet("utf8mb4").setCollation(outputCollation()));
		table.setPrimaryKey("PRIMARY", table.getColumns().get(OWNER));
		createTable(connection, table, false);
		outputs.put(state, new Output("BASE TABLE", stateMarker(state), null));
	}

	private List<ColumnInfo> stateColumns() {
		return List.of(new ColumnInfo(OWNER, "varchar(192)", "ascii_bin", false),
				new ColumnInfo(FINGERPRINT, "varchar(256)", outputCollation(), false));
	}

	private static Column find(Table table, String name) {
		return table.getColumns().stream().filter(c -> c.getName().equalsIgnoreCase(name)).findFirst().orElseThrow();
	}

	private String columns(Table table, String alias) {
		return table.getColumns().stream().map(c -> (alias == null ? "" : alias + ".") + identifier(c.getName()))
				.collect(Collectors.joining(","));
	}

	private Name name(MigrationModel model) {
		return new Name(model.schemaName() == null ? database : model.schemaName(), model.name()).normalized(fold);
	}

	private String prefix(String kind, Name name) {
		return ownershipNamespace() + "-" + kind + ":1:" + digest(name.database() + "\u0000" + name.table()) + ":";
	}

	private String stateMarker(Name state) {
		return prefix("state", state).substring(0, prefix("state", state).length() - 1);
	}

	private boolean ownedTable(MigrationModel model, String comment) {
		String prefix = prefix("table", name(model));
		if (comment == null || !comment.startsWith(prefix))
			return false;
		try {
			return UUID.fromString(comment.substring(prefix.length())).toString()
					.equals(comment.substring(prefix.length()));
		} catch (IllegalArgumentException invalid) {
			return false;
		}
	}

	private boolean ownedView(MigrationModel model, String definition) {
		if (definition == null)
			return false;
		var matcher = Pattern.compile(Pattern.quote(prefix("view", name(model))) + "[0-9a-f-]{36}").matcher(definition);
		String marker = null;
		int count = 0;
		while (matcher.find()) {
			if (marker != null && !marker.equals(matcher.group()))
				return false;
			marker = matcher.group();
			count++;
		}
		if (count != 2)
			return false;
		String suffix = marker.substring(prefix("view", name(model)).length());
		try {
			return UUID.fromString(suffix).toString().equals(suffix);
		} catch (IllegalArgumentException invalid) {
			return false;
		}
	}

	private static String digest(String value) {
		try {
			return HexFormat.of().formatHex(
					java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
		} catch (java.security.NoSuchAlgorithmException impossible) {
			throw new IllegalStateException(impossible);
		}
	}

	private static String stageName() {
		return "_sqlapp_model_" + UUID.randomUUID().toString().replace("-", "");
	}

	@Override
	protected void execute(Connection connection, String sql, Map<String, Object> parameters) throws SQLException {
		ParametersContext context = new ParametersContext();
		context.putAll(parameters);
		try (var evaluated = SqlParser.getInstance().parse(dialect, sql).eval(context)) {
			prepareParameters(evaluated);
			try (var statement = evaluated.createStatement(connection)) {
				evaluated.setBind(statement);
				statement.execute();
				var warning = statement.getWarnings();
				if (warning != null)
					throw new ModelWarning(warning);
			}
		} catch (java.io.IOException failure) {
			throw new SQLException("Could not close model parameters", failure);
		}
	}
}
