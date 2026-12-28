/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package dev.sqlapp.data.db.dialect.hirdb.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.hirdb.util.HiRDBSqlBuilder;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.jdbc.transform.AbstractMigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelOutputColumns;
import dev.sqlapp.jdbc.transform.MigrationModelStages;
import dev.sqlapp.jdbc.transform.MigrationModelTransactions;
import dev.sqlapp.jdbc.transform.MigrationModelPublicationException;

/**
 * HiRDB V10 models. Each table's rows and incremental lineage publish in one
 * DML transaction. View replacement uses guarded DDL with restoration of the
 * previous definition on failure. A later failure does not undo earlier models.
 * Callers must coordinate concurrent runs and other writers of the outputs.
 */
public final class HiRDBMigrationModelExecutor extends AbstractMigrationModelExecutor {
	private static final Set<DataType> TYPES = EnumSet.of(DataType.SMALLINT, DataType.INT, DataType.BIGINT,
			DataType.DECIMAL, DataType.NUMERIC, DataType.REAL, DataType.DOUBLE, DataType.CHAR, DataType.VARCHAR,
			DataType.NCHAR, DataType.NVARCHAR, DataType.DATE, DataType.TIME, DataType.TIMESTAMP);
	private static final String MARKER_PREFIX = "sqlapp-hirdb-transform:1:";
	static final String STATE = "SQLAPP_TRANSFORM_STATE";
	private static final String STATE_MARKER = "sqlapp-hirdb-transform-state:1";
	private static final String OWNER = "OWNER_ID", FINGERPRINT = "FINGERPRINT";
	private Connection validatedConnection;
	private String currentSchema;
	private final Map<String, Output> outputs = new HashMap<>();
	private final Map<String, List<Column>> outputColumns = new HashMap<>();
	private final Set<String> primaryKeyColumns = new HashSet<>();
	private final Set<String> generatedColumns = new HashSet<>();
	private final Set<MigrationModel> validatedModels = new HashSet<>();
	private final Map<String, String> fingerprints = new HashMap<>();
	private HiRDBModelViews views;
	private boolean stateExists;

	private record Output(String type, String comment, int columns, int triggers, int parents, int children,
			int partitions, String withoutRollback, String fixed, String insertOnly) {
	}

	/**
	 * Creates the HiRDB-specific model executor.
	 *
	 * @param dialect the HiRDB dialect
	 */
	public HiRDBMigrationModelExecutor(final Dialect dialect) {
		super(dialect);
	}

	@Override
	public boolean supportsTransactions() {
		return false;
	}

	@Override
	public String describeFailure(SQLException failure) {
		return failure instanceof PublicationFailure || failure instanceof HiRDBModelViews.Failure
				? failure.getMessage() : super.describeFailure(failure);
	}

	private static final class PublicationFailure extends MigrationModelPublicationException {
		private static final long serialVersionUID = 1L;
		private final String stage;

		PublicationFailure(Outcome outcome, String target, String stage, Throwable cause) {
			super("HiRDB", outcome, target, cause);
			this.stage = stage;
		}

		@Override
		public String getMessage() {
			return super.getMessage() + "; stage: " + stage;
		}
	}

	@Override
	public String relation(final MigrationModel model) {
		return qualified(model.schemaName() == null ? currentSchema : model.schemaName(), model.name());
	}

	@Override
	public void validateModels(final Connection connection, final List<MigrationModel> models) throws SQLException {
		validatedConnection = null;
		validatedModels.clear();
		fingerprints.clear();
		stateExists = false;
		views = null;
		validateStorage(models);
		if (!connection.getAutoCommit())
			throw new IllegalArgumentException("HiRDB Transform requires an auto-commit connection");
		if (connection.isReadOnly())
			throw new IllegalArgumentException("HiRDB Transform requires a writable connection");
		if (connection.getMetaData().getDatabaseMajorVersion() != 10)
			throw new IllegalArgumentException(
					"HiRDB Transform currently requires HiRDB 10; dialect metadata support is separate");
		var explicitSchemas = models.stream().map(MigrationModel::schemaName).filter(java.util.Objects::nonNull)
				.map(dialect::unquote).distinct().toList();
		if (explicitSchemas.size() > 1)
			throw new IllegalArgumentException("HiRDB Transform currently supports one output schema per run");
		currentSchema = explicitSchemas.isEmpty() ? connection.getMetaData().getUserName() : explicitSchemas.getFirst();
		if (currentSchema == null || currentSchema.isBlank())
			throw new IllegalArgumentException("HiRDB Transform requires a current schema");
		outputs.clear();
		outputColumns.clear();
		primaryKeyColumns.clear();
		generatedColumns.clear();
		validatedModels.clear();
		for (MigrationModel model : models) {
			if (STATE.equalsIgnoreCase(model.name()))
				throw new IllegalArgumentException("Reserved HiRDB Transform relation: " + STATE);
			if (model.materialization() == MigrationModel.Materialization.VIEW && !model.parameters().isEmpty())
				throw new IllegalArgumentException("HiRDB VIEW models require parameter-free SQL: " + model.name());
			if (model.schemaName() != null && !model.schemaName().equalsIgnoreCase(currentSchema))
				throw new IllegalArgumentException(
						"HiRDB Transform outputs must use the current schema: " + model.name());
			for (var column : model.columns()) {
				if (!TYPES.contains(column.dataType()))
					throw new IllegalArgumentException("Unsupported HiRDB Transform column type: " + column.typeText());
				type(new Column(column.name()).setDataType(column.dataType()).setLength(column.length())
						.setScale(column.scale()));
			}
		}
		if (!models.isEmpty())
			readOutputs(connection, models);
		for (MigrationModel model : models) {
			Output output = outputs.get(key(schema(model), dialect.unquote(model.name())));
			if (output == null)
				continue;
			boolean view = model.materialization() == MigrationModel.Materialization.VIEW;
			if ((view ? !Set.of("VIEW", "READ ONLY VIEW").contains(output.type()) : !"BASE TABLE".equals(output.type()))
					|| !owned(model, output.comment()))
				throw new IllegalArgumentException(
						"Existing HiRDB model output is not managed by sqlapp: " + relation(model));
			if (!view)
				validateStorage(output, relation(model));
			if (model.hasDeclaredColumns() && output.columns() != model.columns().size())
				throw new IllegalArgumentException(
						"HiRDB model output column count changed; structural rebuild is unsupported: "
								+ relation(model));
		}
		Output state = outputs.get(key(currentSchema, STATE));
		if (state != null) {
			if (!"BASE TABLE".equals(state.type()) || !STATE_MARKER.equals(state.comment()))
				throw new IllegalArgumentException("HiRDB Transform lineage table is unmanaged: " + stateRelation());
			validateStorage(state, stateRelation());
			validateOutputColumns(stateModel(), stateTable());
			stateExists = true;
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT " + identifier(OWNER) + "," + identifier(FINGERPRINT)
						+ " FROM " + stateRelation())) {
				while (rows.next())
					fingerprints.put(rows.getString(1), rows.getString(2));
			}
		}
		if (models.stream().anyMatch(m -> m.materialization() == MigrationModel.Materialization.VIEW))
			views = HiRDBModelViews.read(connection, dialect, currentSchema);
		validatedConnection = connection;
		validatedModels.addAll(models);
	}

	private void readOutputs(final Connection connection, final List<MigrationModel> models) throws SQLException {
		var names = java.util.stream.Stream.concat(models.stream().map(m -> dialect.unquote(m.name())),
				java.util.stream.Stream.of(STATE)).distinct().toList();
		String sql = "SELECT TABLE_SCHEMA,TABLE_NAME,TABLE_TYPE,TABLE_COMMENT,N_COLS,N_TRIGGER,N_PARENTS,N_CHILDREN,"
				+ "N_DIV_DIMENSION,WITHOUT_ROLLBACK,FIX_TABLE,INSERT_ONLY "
				+ "FROM MASTER.SQL_TABLES WHERE TABLE_SCHEMA=? AND TABLE_NAME IN ("
				+ String.join(",", java.util.Collections.nCopies(names.size(), "?")) + ")";
		try (var statement = connection.prepareStatement(sql)) {
			statement.setString(1, currentSchema);
			for (int i = 0; i < names.size(); i++)
				statement.setString(i + 2, names.get(i));
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					String schema = rows.getString(1), name = rows.getString(2);
					String type = rows.getString(3);
					String withoutRollback = rows.getString(10);
					outputs.put(key(schema, name),
							new Output(type == null ? null : type.trim(), rows.getString(4), rows.getInt(5),
									rows.getInt(6), rows.getInt(7), rows.getInt(8), rows.getInt(9),
									withoutRollback == null ? null : withoutRollback.trim(), rows.getString(11),
									rows.getString(12)));
				}
			}
		}
		var requested = names.stream()
				.map(name -> name.toUpperCase(java.util.Locale.ROOT)).collect(Collectors.toSet());
		try (var rs = connection.getMetaData().getColumns(null, currentSchema, null, null)) {
			while (rs.next()) {
				String table = rs.getString("TABLE_NAME");
				if (!requested.contains(table.toUpperCase(java.util.Locale.ROOT)))
					continue;
				String schema = rs.getString("TABLE_SCHEM");
				Column column = new Column(rs.getString("COLUMN_NAME"));
				long size = rs.getLong("COLUMN_SIZE");
				Integer scale = rs.getObject("DECIMAL_DIGITS") == null ? null : rs.getInt("DECIMAL_DIGITS");
				dialect.setDbType(rs.getInt("DATA_TYPE"), rs.getString("TYPE_NAME"), size <= 0 ? null : size, scale,
						column);
				column.setNullable(rs.getInt("NULLABLE") != java.sql.DatabaseMetaData.columnNoNulls);
				if ("YES".equalsIgnoreCase(rs.getString("IS_AUTOINCREMENT")))
					column.getSpecifics().put("hirdb.transformGenerated", "Y");
				outputColumns.computeIfAbsent(key(schema, table), k -> new ArrayList<>()).add(column);
			}
		}
		String primaryKeysSql = "SELECT TABLE_NAME,COLUMN_NAME,PRIMARY_KEY,SYSTEM_GENERATED FROM MASTER.SQL_COLUMNS WHERE TABLE_SCHEMA=? "
				+ "AND TABLE_NAME IN (" + String.join(",", java.util.Collections.nCopies(names.size(), "?"))
				+ ") AND (PRIMARY_KEY='Y' OR SYSTEM_GENERATED='Y')";
		try (var statement = connection.prepareStatement(primaryKeysSql)) {
			statement.setString(1, currentSchema);
			for (int i = 0; i < names.size(); i++)
				statement.setString(i + 2, names.get(i));
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					String columnKey = key(currentSchema, rows.getString(1)) + "\u0000"
							+ rows.getString(2).toUpperCase(java.util.Locale.ROOT);
					if ("Y".equals(rows.getString(3)))
						primaryKeyColumns.add(columnKey);
					if ("Y".equals(rows.getString(4)))
						generatedColumns.add(columnKey);
				}
			}
		}
	}

	@Override
	public void beginRun(final Connection connection, final List<MigrationModel> models,
			final MigrationModelExecutionSettings settings) throws SQLException {
		validatedConnection = null;
		validatedModels.clear();
		if (!connection.getAutoCommit())
			throw new IllegalArgumentException(
					"HiRDB Transform requires auto-commit; it publishes one model at a time");
		if (settings.replacement() == MigrationModelExecutionSettings.Replacement.TRUNCATE
				|| settings.lockTimeout() != null || settings.rebuildStructure())
			throw new IllegalArgumentException(
					"HiRDB Transform supports AUTO/DELETE replacement only; lock timeout and structural rebuild are unsupported");
		validateModels(connection, models);
		if (!stateExists && models.stream().anyMatch(MigrationModel::isIncremental)) {
			createTable(connection, stateTable());
			stateExists = true;
		}
	}

	@Override
	public void materialize(final Connection connection, final MigrationModel model, final String selectSql)
			throws SQLException {
		if (model.isIncremental())
			throw new IllegalArgumentException("Use materializeIncremental with a lineage fingerprint: " + model.name());
		ensureValidated(connection, model);
		if (model.materialization() == MigrationModel.Materialization.VIEW) {
			views.build(connection, model, selectSql, marker(model), this::identifier);
		} else
			buildTable(connection, model, selectSql, false, null);
	}

	private void ensureValidated(Connection connection, MigrationModel model) throws SQLException {
		if (validatedConnection != connection || !validatedModels.contains(model) || !connection.getAutoCommit())
			throw new IllegalStateException(
					"Call HiRDB beginRun with an auto-commit connection before building models");
	}

	@Override
	public IncrementalState incrementalState(Connection connection, MigrationModel model) throws SQLException {
		ensureValidated(connection, model);
		Output output = outputs.get(key(schema(model), model.name()));
		return new IncrementalState(output != null, output == null ? null : fingerprints.get(output.comment()));
	}

	@Override
	public void materializeIncremental(Connection connection, MigrationModel model, String selectSql,
			boolean incremental, String fingerprint) throws SQLException {
		if (!model.isIncremental())
			throw new IllegalArgumentException("Incremental materialization requires an INCREMENTAL model");
		if (fingerprint == null || !fingerprint.matches("[A-Za-z0-9_:-]{1,256}"))
			throw new IllegalArgumentException("HiRDB lineage fingerprint requires 1 to 256 ASCII letters, digits, _, : or -");
		ensureValidated(connection, model);
		if (!stateExists)
			throw new IllegalStateException("Call beginRun for incremental models before building them");
		if (incremental && !fingerprint.equals(incrementalState(connection, model).fingerprint()))
			throw new IllegalArgumentException("HiRDB incremental lineage is missing or changed; review and use fullRefresh: " + model.name());
		buildTable(connection, model, selectSql, incremental, fingerprint);
	}

	private void buildTable(final Connection connection, final MigrationModel model, final String selectSql,
			final boolean incremental, final String fingerprint)
			throws SQLException {
		// HiRDB identifiers are limited to 30 characters.
		String stageName = "SQLAPP_M_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
		String stage = qualified(currentSchema, stageName);
		final Table source;
		var parameters = new dev.sqlapp.data.parameter.ParametersContext();
		parameters.putAll(model.parameters());
		if (model.isIncremental())
			parameters.put(MigrationModel.INCREMENTAL_PARAMETER, incremental);
		try (var evaluated = dev.sqlapp.jdbc.sql.SqlParser.getInstance().parse(dialect, selectSql).eval(parameters)) {
			try (var query = evaluated.createStatement(connection)) {
				source = MigrationModelStages.describe(dialect, query.getMetaData());
			}
		} catch (java.io.IOException e) {
			throw new SQLException("Could not close HiRDB model query", e);
		}
		MigrationModelOutputColumns.validate(model, source.getColumns().stream().map(Column::getName).toList(), false);
		Table desired = new Table(dialect.unquote(model.name())).setSchemaName(schema(model));
		desired.setDialect(dialect);
		if (model.hasDeclaredColumns())
			MigrationModelOutputColumns.populate(model, desired);
		else
			for (Column column : source.getColumns())
				desired.getColumns().add(column.clone());
		for (Column column : desired.getColumns())
			if (!TYPES.contains(column.getDataType()))
				throw new IllegalArgumentException("Unsupported inferred HiRDB model type: " + column.getDataType());
		Output existing = outputs.get(key(schema(model), dialect.unquote(model.name())));
		String owner = existing == null ? marker(model) + ":" + UUID.randomUUID().toString().replace("-", "")
				: existing.comment();
		if (existing != null && existing.columns() != desired.getColumns().size())
			throw new IllegalArgumentException(
					"HiRDB model output column count changed; structural rebuild is unsupported: " + relation(model));
		if (existing != null)
			validateOutputColumns(model, desired);
		if (!model.primaryKey().isEmpty())
			desired.setPrimaryKey(model
					.primaryKey().stream().map(name -> desired.getColumns().stream()
							.filter(column -> column.getName().equalsIgnoreCase(name)).findFirst().orElseThrow())
					.toArray(Column[]::new));
		Table raw = source.clone().setName(stageName).setSchemaName(currentSchema)
				.setTableType(Table.TableType.Temporary);
		raw.getSpecifics().put("hirdb.TMP_COMMIT_ROWS", "D");
		for (Column column : raw.getColumns()) {
			column.setNullable(true).setIdentity(false).setDefaultValue(null);
			if (column.getDataType() == DataType.NULL)
				column.setDataType(DataType.VARCHAR).setLength(1L);
		}
		createTable(connection, raw);
		try {
			final boolean targetExists = existing != null;
			if (existing == null) {
				desired.setRemarks(owner);
				createTable(connection, desired);
			}
			String columns = desired.getColumns().stream().map(c -> identifier(c.getName()))
					.collect(Collectors.joining(","));
			String sourceColumns = source.getColumns().stream().map(c -> identifier(c.getName()))
					.collect(Collectors.joining(","));
			var bindings = new HashMap<String, Object>(model.parameters());
			if (model.isIncremental())
				bindings.put(MigrationModel.INCREMENTAL_PARAMETER, incremental);
			MigrationModelTransactions.publish(connection, () -> {
				execute(connection, "INSERT INTO " + stage + " (" + sourceColumns + ") " + selectSql,
						bindings);
				if (model.hasDeclaredColumns())
					MigrationModelStages.validateConversions(connection, model, source, desired, stage, TYPES,
							this::identifier,
							(back, name) -> "(CAST(" + back + " AS MVARCHAR(32000))<>CAST(" + name
									+ " AS MVARCHAR(32000)) OR LENGTH(" + back + ")<>LENGTH(" + name + "))",
							new MigrationModelStages.SqlExpressions(
									(column, expression) -> "CAST(" + expression + " AS " + type(column) + ")",
									(left, right) -> "(" + left + "<>" + right + " OR (" + left + " IS NULL AND "
											+ right + " IS NOT NULL) OR (" + left + " IS NOT NULL AND " + right
											+ " IS NULL))",
									expression -> "OCTET_LENGTH(" + expression + ")",
									expression -> "CAST(" + expression + " AS VARCHAR(32000))",
									(column, expression) -> "LENGTH(" + expression + ")>" + column.getLength()));
				if (targetExists) {
					// HiRDB has no MERGE. Delete matching keys and insert the complete
					// stage in this same transaction, retaining rows absent from the stage.
					String matching = incremental ? " WHERE EXISTS (SELECT 1 FROM " + stage + " S WHERE "
							+ model.primaryKey().stream().map(name -> identifier(model.name()) + "." + identifier(name)
									+ "=S." + identifier(name)).collect(Collectors.joining(" AND ")) + ")" : "";
					insert(connection, "DELETE FROM " + relation(model) + matching);
				}
				String values = desired.getColumns().stream()
						.map(column -> "CAST(" + identifier(column.getName()) + " AS " + type(column) + ")")
						.collect(Collectors.joining(","));
				insert(connection,
						"INSERT INTO " + relation(model) + " (" + columns + ") SELECT " + values + " FROM " + stage);
				if (stateExists)
					saveFingerprint(connection, owner, fingerprint);
			}, (outcome, cause) -> new PublicationFailure(MigrationModelPublicationException.Outcome.valueOf(outcome.name()),
					relation(model), stage, cause));
			outputs.put(key(schema(model), model.name()), new Output("BASE TABLE", owner, desired.getColumns().size(),
					0, 0, 0, 0, "N", "N", "N"));
			outputColumns.put(key(schema(model), model.name()), desired.getColumns().stream().map(Column::clone).toList());
			for (String name : model.primaryKey())
				primaryKeyColumns.add(key(schema(model), model.name()) + "\u0000" + name.toUpperCase(java.util.Locale.ROOT));
			if (fingerprint == null)
				fingerprints.remove(owner);
			else
				fingerprints.put(owner, fingerprint);
		} catch (SQLException | RuntimeException failure) {
			try {
				if (connection.getAutoCommit())
					dropStage(connection, stage);
			} catch (SQLException cleanup) {
				failure.addSuppressed(cleanup);
			}
			throw failure;
		}
		if (connection.getAutoCommit())
			try {
				dropStage(connection, stage);
			} catch (SQLException cleanup) {
				throw new PublicationFailure(MigrationModelPublicationException.Outcome.PUBLISHED_CLEANUP_FAILED,
						relation(model), stage, cleanup);
			}
	}

	private void createTable(final Connection connection, final Table table) throws SQLException {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setCreateIfNotExists(false);
		registry.getOptions().setForceQuoteNames(true);
		for (var operation : registry.createSqlRequired(table, SqlType.CREATE))
			insert(connection, operation.getSqlText());
	}

	private void saveFingerprint(Connection connection, String owner, String fingerprint) throws SQLException {
		try (var statement = connection.prepareStatement("DELETE FROM " + stateRelation() + " WHERE " + identifier(OWNER) + "=?")) {
			statement.setString(1, owner);
			statement.executeUpdate();
		}
		if (fingerprint != null)
			try (var statement = connection.prepareStatement("INSERT INTO " + stateRelation() + " (" + identifier(OWNER)
					+ "," + identifier(FINGERPRINT) + ") VALUES (?,?)")) {
				statement.setString(1, owner);
				statement.setString(2, fingerprint);
				statement.executeUpdate();
			}
	}

	private String stateRelation() {
		return qualified(currentSchema, STATE);
	}

	private MigrationModel stateModel() {
		return new MigrationModel(STATE, currentSchema, "SELECT 1", MigrationModel.Materialization.TABLE, Map.of(),
				List.of(new dev.sqlapp.data.schemas.migration.MigrationModelColumn(OWNER, DataType.VARCHAR, 128L, null, true),
						new dev.sqlapp.data.schemas.migration.MigrationModelColumn(FINGERPRINT, DataType.VARCHAR, 256L, null, true)),
				List.of(OWNER));
	}

	private Table stateTable() {
		var table = new Table(STATE).setSchemaName(currentSchema).setRemarks(STATE_MARKER);
		table.setDialect(dialect);
		MigrationModelOutputColumns.populate(stateModel(), table);
		table.setPrimaryKey(table.getColumns().get(OWNER));
		return table;
	}

	private static void validateStorage(Output output, String relation) {
		if (output.triggers() > 0 || output.children() > 0 || output.parents() > 0 || output.partitions() > 0
				|| "Y".equals(output.fixed()) || "Y".equals(output.insertOnly())
				|| output.withoutRollback() != null && !"N".equals(output.withoutRollback()))
			throw new IllegalArgumentException("HiRDB model output has unsupported triggers, foreign keys, partitioning or physical storage: " + relation);
	}

	@Override
	public void endRun(Connection connection) {
		validatedConnection = null;
		validatedModels.clear();
	}

	private void validateOutputColumns(final MigrationModel model, final Table desired) {
		String key = key(schema(model), dialect.unquote(model.name()));
		List<Column> actual = outputColumns.get(key);
		if (actual == null || actual.size() != desired.getColumns().size())
			throw new IllegalArgumentException(
					"HiRDB model output columns changed; structural rebuild is unsupported: " + relation(model));
		for (int i = 0; i < desired.getColumns().size(); i++) {
			Column expected = desired.getColumns().get(i), found = actual.get(i);
			if (!expected.getName().equalsIgnoreCase(found.getName()) || found.getDataType() != expected.getDataType()
					|| expected.getLength() != null
							&& !java.util.Objects.equals(found.getLength(), expected.getLength())
					|| expected.getScale() != null && !java.util.Objects.equals(found.getScale(), expected.getScale())
					|| found.isNotNull() != expected.isNotNull()
					|| found.getSpecifics().containsKey("hirdb.transformGenerated") || generatedColumns
							.contains(key + "\u0000" + expected.getName().toUpperCase(java.util.Locale.ROOT)))
				throw new IllegalArgumentException(
						"HiRDB model output column contract changed: " + relation(model) + "." + expected.getName());
			boolean expectedKey = model.primaryKey().stream()
					.anyMatch(name -> name.equalsIgnoreCase(expected.getName()));
			boolean actualKey = primaryKeyColumns
					.contains(key + "\u0000" + expected.getName().toUpperCase(java.util.Locale.ROOT));
			if (expectedKey != actualKey)
				throw new IllegalArgumentException("HiRDB model output primary key changed: " + relation(model));
		}
	}

	private void insert(final Connection connection, final String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	private void dropStage(final Connection connection, final String stage) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute("DROP TABLE " + stage);
		}
	}

	private String type(final Column column) {
		String sql = new HiRDBSqlBuilder(dialect)
				.typeDefinition(column.getDataType(), column.getDataTypeName(), column.getLength(), column.getScale())
				.toString().trim();
		if (sql.isBlank() || sql.contains("$"))
			throw new IllegalArgumentException("HiRDB model type requires explicit precision: " + column.getName());
		return sql;
	}

	private String schema(final MigrationModel model) {
		if (model.schemaName() == null)
			return currentSchema;
		String schema = dialect.unquote(model.schemaName());
		return schema.equalsIgnoreCase(currentSchema) ? currentSchema : schema;
	}

	private String marker(final MigrationModel model) {
		try {
			byte[] hash = MessageDigest.getInstance("SHA-256").digest(
					(schema(model) + "\u0000" + dialect.unquote(model.name())).getBytes(StandardCharsets.UTF_8));
			return MARKER_PREFIX + java.util.HexFormat.of().formatHex(hash);
		} catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException(impossible);
		}
	}

	private boolean owned(MigrationModel model, String comment) {
		String base = marker(model);
		return base.equals(comment) || comment != null && comment.startsWith(base + ":")
				&& comment.substring(base.length() + 1).matches("[a-f0-9]{32}");
	}

	private static String key(final String schema, final String name) {
		return schema.toUpperCase(java.util.Locale.ROOT) + "\u0000" + name.toUpperCase(java.util.Locale.ROOT);
	}
}
