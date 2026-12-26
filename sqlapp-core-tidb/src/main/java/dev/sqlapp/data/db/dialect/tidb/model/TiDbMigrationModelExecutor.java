/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.model.AbstractMySqlFamilyMigrationModelExecutor;
import dev.sqlapp.data.db.dialect.mysql.model.MySqlModelRebuild;
import dev.sqlapp.data.db.dialect.mysql.sql.MySqlCreateTableFactory;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.dialect.tidb.sql.TiDbCreateTableFactory;
import dev.sqlapp.data.db.dialect.tidb.util.TiDbSqlBuilder;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationTreeStep;
import dev.sqlapp.jdbc.sql.SqlParser;
import dev.sqlapp.jdbc.transform.MigrationModelPublicationException;
import dev.sqlapp.jdbc.transform.MigrationModelStages;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelViewReferences;
import dev.sqlapp.jdbc.transform.MigrationModelViewReferences.Definition;

/** TiDB staging with explicit Schema DDL instead of unsupported CREATE TABLE AS SELECT. */
public final class TiDbMigrationModelExecutor extends AbstractMySqlFamilyMigrationModelExecutor {
	private List<Definition> watchedViews = List.of();
	private final List<String> viewWarnings = new ArrayList<>();
	private boolean rebuildRun;
	public TiDbMigrationModelExecutor(Dialect dialect) { super(dialect); }
	@Override
	protected boolean supportsStructuralRebuild() { return true; }
	@Override
	protected MySqlModelRebuild newRebuildCatalog() { return new TiDbModelRebuildCatalog(dialect); }

	@Override
	public List<String> reviewModels(Connection connection, List<MigrationModel> models,
			MigrationModelExecutionSettings settings) throws SQLException {
		var lines = new ArrayList<>(super.reviewModels(connection, models, settings));
		if (settings.rebuildStructure()) {
			var views = candidateViews(connection, models);
			if (!views.isEmpty()) lines.add("TiDB retains existing views and checks their availability at run end: "
					+ views.stream().map(v -> qualified(v.schema(), v.name())).toList());
		}
		return List.copyOf(lines);
	}

	@Override
	public void beginRun(Connection connection, List<MigrationModel> models, List<MigrationTreeStep> steps,
			MigrationModelExecutionSettings settings) throws SQLException {
		super.beginRun(connection, models, steps, settings);
		try {
			watchedViews = List.of();
			viewWarnings.clear();
			rebuildRun = settings.rebuildStructure();
			if (rebuildRun) {
				var valid = new ArrayList<Definition>();
				for (var view : candidateViews(connection, models)) {
					String name = qualified(view.schema(), view.name());
					if (!TiDbModelSql.isPure(view.sql())) {
						viewWarnings.add(name + " was not checked because its definition may evaluate stateful expressions");
						continue;
					}
					try {
						explainView(connection, view);
						valid.add(view);
					} catch (SQLException invalid) {
						if (invalid.getErrorCode() != 1146 && invalid.getErrorCode() != 1356 && invalid.getErrorCode() != 1054)
							throw invalid;
						viewWarnings.add(name + " was already unavailable before the rebuild (SQLSTATE " + invalid.getSQLState() + ")");
					}
				}
				watchedViews = List.copyOf(valid);
			}
		} catch (SQLException | RuntimeException failure) {
			try { super.endRun(connection); }
			catch (SQLException | RuntimeException cleanup) { failure.addSuppressed(cleanup); }
			rebuildRun = false;
			throw failure;
		}
	}

	private List<Definition> candidateViews(Connection connection, List<MigrationModel> models) throws SQLException {
		String defaultSchema = connection.getCatalog();
		var views = new ArrayList<Definition>();
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(
				"SELECT TABLE_SCHEMA,TABLE_NAME,VIEW_DEFINITION FROM information_schema.VIEWS"
				+ " WHERE TABLE_SCHEMA NOT IN ('mysql','information_schema','performance_schema','sys')"
				+ " ORDER BY TABLE_SCHEMA,TABLE_NAME")) {
			while (rows.next()) views.add(new Definition(rows.getString(1), rows.getString(2), rows.getString(3)));
		}
		var result = new java.util.LinkedHashSet<Definition>();
		for (var model : models) {
			String schema = model.schemaName() == null ? defaultSchema : model.schemaName();
			result.addAll(MigrationModelViewReferences.dependents(new Definition(schema, model.name(), null), views,
					null, name -> name.toLowerCase(java.util.Locale.ROOT)));
		}
		result.removeIf(view -> models.stream().anyMatch(model -> model.name().equalsIgnoreCase(view.name())
				&& (model.schemaName() == null ? defaultSchema : model.schemaName()).equalsIgnoreCase(view.schema())));
		return List.copyOf(result);
	}

	private void explainView(Connection connection, Definition view) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("EXPLAIN SELECT * FROM " + qualified(view.schema(), view.name()))) {
			while (rows.next()) { /* Compile the view without executing its SELECT. */ }
		}
	}

	@Override
	public String buildNote(MigrationModel model) {
		String note = super.buildNote(model);
		if (!rebuildRun) return note;
		String views = "existing dependent views are retained and checked at run end"
				+ (viewWarnings.isEmpty() ? "" : "; " + String.join("; ", viewWarnings));
		return note == null ? views : note + "; " + views;
	}

	@Override
	public void endRun(Connection connection) throws SQLException {
		Throwable failure = null;
		try {
			if (rebuildRun) for (var view : watchedViews) {
				try { explainView(connection, view); }
				catch (SQLException invalid) {
					throw publicationFailure(MigrationModelPublicationException.Outcome.COMMIT_UNCERTAIN,
							"retained view " + qualified(view.schema(), view.name()) + "; earlier DDL and models may already be committed", invalid);
				}
			}
		} catch (SQLException | RuntimeException validation) { failure = validation; }
		try { super.endRun(connection); }
		catch (SQLException | RuntimeException cleanup) {
			if (failure == null) failure = cleanup;
			else failure.addSuppressed(cleanup);
		} finally {
			rebuildRun = false;
			watchedViews = List.of();
			viewWarnings.clear();
		}
		if (failure instanceof SQLException sql) throw sql;
		if (failure instanceof RuntimeException runtime) throw runtime;
	}
	@Override
	protected boolean supportsExecutionControl() { return true; }
	@Override
	public boolean supportsTreeSteps() { return true; }
	@Override
	protected java.util.List<String> executionLockTimeoutVariables() {
		return java.util.List.of("innodb_lock_wait_timeout");
	}
	@Override
	protected int executionLockTimeoutSeconds(java.time.Duration timeout) {
		if (timeout == null) return 3;
		if (timeout.getNano() != 0 || timeout.getSeconds() < 1 || timeout.getSeconds() > 3600)
			throw new IllegalArgumentException("TiDB lockTimeout must be whole seconds between 1 and 3600: " + timeout);
		return (int) timeout.getSeconds();
	}
	@Override
	protected void validateExecutionControlConnection(Connection connection) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT @@session.tidb_txn_mode")) {
			if (!rows.next() || !"pessimistic".equalsIgnoreCase(rows.getString(1)))
				throw new IllegalArgumentException("TiDB Transform run coordination requires session tidb_txn_mode=pessimistic");
		}
	}
	@Override
	protected String outputCollation() { return "utf8mb4_0900_bin"; }
	@Override
	protected String ownershipNamespace() { return "sqlapp-tidb"; }
	@Override
	protected java.util.Set<String> managedViewCheckOptions() { return java.util.Set.of("NONE", "CASCADED"); }
	@Override
	protected boolean showColumnsDescribesViews() { return false; }
	@Override
	protected boolean canDescribeView(String definition) { return TiDbModelSql.isPure(definition); }
	private void requirePure(String sql) {
		if (!TiDbModelSql.isPure(sql)) throw new IllegalArgumentException(
				"TiDB Transform requires side-effect-free SELECT expressions; metadata derivation can evaluate functions. "
				+ "Locks, sequence mutations, session assignments, sleeps and benchmark functions are not supported.");
	}
	@Override
	public void validateModels(Connection connection, java.util.List<dev.sqlapp.data.schemas.migration.MigrationModel> models) throws SQLException {
		for (var model : models) requirePure(model.sql());
		super.validateModels(connection, models);
	}
	@Override
	public void materialize(Connection connection, dev.sqlapp.data.schemas.migration.MigrationModel model, String sql) throws SQLException {
		requirePure(sql);
		super.materialize(connection, model, sql);
	}
	@Override
	public void materializeIncremental(Connection connection, dev.sqlapp.data.schemas.migration.MigrationModel model,
			String sql, boolean incremental, String fingerprint) throws SQLException {
		requirePure(sql);
		super.materializeIncremental(connection, model, sql, incremental, fingerprint);
	}
	@Override
	protected MigrationModelPublicationException publicationFailure(MigrationModelPublicationException.Outcome outcome,
			String target, Throwable cause) {
		return new TiDbModelPublicationException(outcome, target, cause);
	}

	@Override
	protected MySqlCreateTableFactory tableFactory() {
		return new TiDbCreateTableFactory() {
			@Override
			protected MySqlSqlBuilder newSqlBuilder(Dialect dialect) {
				return new TiDbSqlBuilder(dialect) {
					@Override
					protected MySqlSqlBuilder appendQuoteName(String name) {
						appendElement(dialect.quoteIdentifier(name));
						return this;
					}
					@Override
					public MySqlSqlBuilder appendQuoteName(String prefix, String name) {
						appendElement((prefix == null ? "" : prefix) + dialect.quoteIdentifier(name));
						return this;
					}
					@Override
					protected MySqlSqlBuilder appendQuoteColumnName(String prefix, String name) {
						return appendQuoteName(prefix, name);
					}
				};
			}
		};
	}

	@Override
	protected void createRawStage(Connection connection, String schema, String name, String ordinal,
			String selectSql, Map<String, Object> parameters) throws SQLException {
		ParametersContext context = new ParametersContext();
		context.putAll(parameters);
		Table table;
		try (var evaluated = SqlParser.getInstance().parse(dialect,
				"SELECT * FROM (" + selectSql + ") AS _sqlapp_describe WHERE 1=0").eval(context)) {
			prepareParameters(evaluated);
			try (var statement = evaluated.createStatement(connection)) {
				evaluated.setBind(statement);
				try (var rows = statement.executeQuery()) {
					table = MigrationModelStages.describe(dialect, rows.getMetaData());
					for (int i = 1; i <= rows.getMetaData().getColumnCount(); i++) {
						Column column = table.getColumns().get(i - 1);
						String nativeType = rows.getMetaData().getColumnTypeName(i);
						// Connector/J reports scale zero for these TiDB expressions;
						// precision includes the text width and fractional separator.
						if ("DATETIME".equalsIgnoreCase(nativeType) || "TIMESTAMP".equalsIgnoreCase(nativeType)) {
							int width = rows.getMetaData().getPrecision(i);
							column.setLength(width > 19 ? (long) width - 20 : 0L).setScale(null);
						} else if ("TIME".equalsIgnoreCase(nativeType)) {
							int width = rows.getMetaData().getPrecision(i);
							column.setLength(width > 10 ? (long) width - 11 : 0L).setScale(null);
						}
					}
				}
			}
		} catch (java.io.IOException failure) {
			throw new SQLException("Could not close TiDB model parameters", failure);
		}
		table.setName(name).setSchemaName(schema).setCharacterSet("utf8mb4").setCollation(outputCollation());
		for (Column column : table.getColumns()) {
			column.setIdentity(false);
			if (column.getDataType() == DataType.NULL) {
				column.setDataType(DataType.VARCHAR).setLength(1L).setNullable(true);
			}
		}
		String columns = table.getColumns().stream().map(c -> identifier(c.getName())).collect(Collectors.joining(","));
		Column row = new Column(ordinal).setDataType(DataType.BIGINT).setIdentity(true).setNullable(false);
		table.getColumns().add(row);
		table.setPrimaryKey(row);
		createTable(connection, table, true);
		try {
			execute(connection, "INSERT INTO " + qualified(schema, name) + " (" + columns + ") " + selectSql, parameters);
		} catch (SQLException | RuntimeException failure) {
			try { execute(connection, "DROP TEMPORARY TABLE " + qualified(schema, name), Map.of()); }
			catch (SQLException cleanup) { failure.addSuppressed(cleanup); }
			throw failure;
		}
	}
}
