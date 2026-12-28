/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.migration.schema;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.AtomicMoveNotSupportedException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

import dev.sqlapp.data.db.command.AbstractSqlCommand;
import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.command.properties.DefaultNoTransactionFileFilter;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.SchemaReader;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.diagnostics.DisposableSchemaScope;
import dev.sqlapp.data.schemas.diagnostics.DdlRehearsalOptions.RehearsalStatement;
import dev.sqlapp.data.schemas.diagnostics.DdlRehearsalResult.StatementResult;
import dev.sqlapp.data.schemas.diagnostics.DdlRehearsalResult.StatementOutcome;
import lombok.Getter;
import lombok.Setter;

/** Replays current migration files on an explicitly supplied disposable database. */
@Getter
@Setter
public class ReplayMigrationsCommand extends AbstractSqlCommand {

	public static final String HISTORY_TABLE = "__sqlapp_replay_history";
	private boolean replayEnabled;
	private boolean keepObjects;
	private File sqlDirectory;
	private File setupSqlDirectory;
	private File finalizeSqlDirectory;
	private boolean recursive;
	private boolean repeatableMigrations;
	private boolean rejectNonTransactional;
	private Integer lockTimeoutSeconds;
	private Predicate<File> noTransactionFileFilter = new DefaultNoTransactionFileFilter();
	private List<String> includeSchemas = List.of();
	private String target = "schema";
	private File outputFile;
	private File baselineSchemaFile;
	private Long baselineVersion;
	private String baselineHistoryTableName = "changelog";

	public record Result(List<String> schemas, List<String> warnings, String cleanupFailure,
			boolean objectsKept, MigrationExecutionReport migration) {
		public Result {
			schemas = List.copyOf(schemas);
			warnings = List.copyOf(warnings);
		}
	}

	@Setter(lombok.AccessLevel.NONE)
	private Result result;
	@Setter(lombok.AccessLevel.NONE)
	private List<Long> baselineAppliedVersions = List.of();

	@Override
	protected void doRun() {
		result = null;
		baselineAppliedVersions = List.of();
		validateConfiguration();
		final ReplayBaseline baseline;
		try {
			baseline = baselineSchemaFile == null ? null : new ReplayBaseline(baselineSchemaFile, baselineHistoryTableName);
		} catch (Exception e) {
			throw new CommandException("Invalid baselineSchemaFile: " + e.getMessage(), e);
		}
		executeNoTranAndClose(getDataSource(), connection -> replay(connection, baseline));
	}

	private void validateConfiguration() {
		if (!replayEnabled) throw new CommandException("Set replayEnabled = true for an empty, disposable database.");
		if (getDataSource() == null) throw new CommandException("Configure the replay dataSource explicitly; migration's connection is never inherited.");
		if (sqlDirectory == null || !sqlDirectory.isDirectory()) throw new CommandException("sqlDirectory must name an existing directory.");
		for (File directory : new File[] { setupSqlDirectory, finalizeSqlDirectory }) {
			if (directory != null && !directory.isDirectory()) throw new CommandException("SQL directory does not exist: " + directory);
		}
		if (outputFile == null) throw new CommandException("Set outputFile for the before Schema XML.");
		if (!"catalog".equals(target) && !"schema".equals(target)) throw new CommandException("target must be catalog or schema.");
		if (includeSchemas == null || includeSchemas.stream().anyMatch(s -> s == null || s.isBlank())) throw new CommandException("includeSchemas must contain explicit schema names.");
		if ((baselineSchemaFile == null) != (baselineVersion == null)) throw new CommandException("Set baselineSchemaFile and baselineVersion together.");
		if (baselineSchemaFile != null && !baselineSchemaFile.isFile()) throw new CommandException("baselineSchemaFile must name an existing Schema XML file.");
	}

	private void replay(Connection connection, ReplayBaseline baseline) throws Exception {
		connection.setAutoCommit(true);
		final Dialect dialect = getDialect(connection);
		final String catalogName = dialect.getCatalogReader().getCurrentCatalogName(connection);
		final String current = dialect.getCatalogReader().getSchemaReader().getCurrentSchemaName(connection);
		if (current == null || current.isBlank()) throw new CommandException("The replay connection has no current schema; configure one for replay history.");
		if (baseline != null) baseline.validate(connection, catalogName);
		final Set<String> selected = new LinkedHashSet<>(includeSchemas.isEmpty()
				? baseline == null ? List.of(current) : baseline.schemas() : includeSchemas);
		if (baseline != null && !selected.containsAll(baseline.schemas())) throw new CommandException("includeSchemas must include every baseline schema: " + baseline.schemas());
		if ("schema".equals(target) && selected.size() != 1) throw new CommandException("Multiple output schemas require target = catalog.");
		final Set<String> checked = new LinkedHashSet<>(selected);
		checked.add(current);
		final DisposableSchemaScope scope = new DisposableSchemaScope(connection, dialect, catalogName);
		final Set<String> initial = schemaNames(connection, dialect);
		// Validation is outside the cleanup region: existing objects must never be dropped on refusal.
		scope.checkEmpty(checked);
		final List<String> warnings = new ArrayList<>();
		if (baseline != null) {
			warnings.addAll(baseline.warnings());
			baseline.warnings().forEach(this::warn);
		}
		final DbVersionFileHandler discovery = new DbVersionFileHandler();
		discovery.setUpSqlDirectory(sqlDirectory);
		discovery.setRecursive(recursive);
		discovery.setEncoding(getEncoding());
		discovery.setSqlSplitter(dialect.createSqlSplitter());
		final var files = discovery.read();
		if (baseline != null && !files.isEmpty() && baselineVersion > files.getLast().getVersionNumber()) {
			warnings.add("baselineVersion " + baselineVersion + " exceeds the highest available SQL version " + files.getLast().getVersionNumber() + ". Check the declared baseline boundary.");
			warn(warnings.getLast());
		}
		if (baseline == null && files.isEmpty() && (!repeatableMigrations || RepeatableMigrationFile.read(sqlDirectory,
				recursive, getEncoding(), dialect.createSqlSplitter()).isEmpty())) {
			warnings.add("sqlDirectory contains neither versioned SQL nor an enabled repeatable; the before schema may be empty.");
			warn(warnings.getLast());
		}
		final MigrationCommand migration = createMigrationCommand();
		configureMigration(migration);
		final List<String> created = new ArrayList<>();
		Path temporary = null;
		try {
			if (baseline != null) {
				baseline.create(connection, dialect, catalogName, initial);
				final MigrationInsertCommand mark = new MigrationInsertCommand();
				configureMigration(mark);
				mark.setRepeatableMigrations(false);
				mark.setLastChangeToApply(baselineVersion);
				mark.run();
				baselineAppliedVersions = List.copyOf(mark.getExecutionReport().committedVersions());
			}
			migration.run();
			discoverCreated(connection, dialect, initial, created);
			selected.addAll(created);
			if ("schema".equals(target) && selected.size() != 1) throw new CommandException("Replay produced multiple schemas; use target = catalog.");
			final Catalog catalog = new Catalog(catalogName);
			final var product = dialect.getRecordedProductVersionInfo(new dev.sqlapp.data.schemas.ProductVersionInfo()
					.setName(connection.getMetaData().getDatabaseProductName())
					.setMajorVersion(connection.getMetaData().getDatabaseMajorVersion())
					.setMinorVersion(connection.getMetaData().getDatabaseMinorVersion()));
			catalog.setProductName(product.getName());
			catalog.setProductMajorVersion(product.getMajorVersion());
			catalog.setProductMinorVersion(product.getMinorVersion());
			// Follow the same reader order as exportSchemaXml, not the order of
			// selection or schema creation. Catalog schema diffs are order-sensitive.
			final Set<String> ordered = schemaNames(connection, dialect);
			for (String name : selected) {
				if (!ordered.contains(name)) throw new CommandException("Selected schema does not exist after replay: " + name);
			}
			for (String name : ordered) {
				if (!selected.contains(name)) continue;
				final Schema schema = readSchema(scope, name);
				if (schema == null) throw new CommandException("Selected schema could not be read after replay: " + name);
				if (name.equals(current)) {
					schema.getTables().remove(HISTORY_TABLE);
					schema.getTables().remove(HISTORY_TABLE + "_repeatable");
				}
				catalog.getSchemas().add(schema);
			}
			final DbCommonObject<?> model;
			if ("schema".equals(target)) {
				if (catalog.getSchemas().size() != 1) throw new CommandException("The selected output schema does not exist.");
				model = catalog.getSchemas().getFirst();
			} else model = catalog;
			final Path destination = outputFile.toPath().toAbsolutePath();
			Files.createDirectories(destination.getParent());
			temporary = Files.createTempFile(destination.getParent(), ".sqlapp-replay-", ".xml");
			model.writeXml(temporary.toFile());
			publish(temporary, destination);
		} finally {
			String cleanupFailure = null;
			try {
				discoverCreated(connection, dialect, initial, created);
			} catch (Exception e) {
				cleanupFailure = "Could not discover created schemas: " + e.getMessage();
			}
			if (!keepObjects) {
				final Set<String> cleanupSchemas = new LinkedHashSet<>(checked);
				cleanupSchemas.addAll(created);
				final String failure = cleanUp(scope, cleanupSchemas, created, connection);
				if (failure != null) cleanupFailure = cleanupFailure == null ? failure : cleanupFailure + "; " + failure;
			}
			if (cleanupFailure != null) {
				warnings.add("Replay cleanup warning: " + cleanupFailure);
				warn(warnings.getLast());
			}
			selected.addAll(created);
			if (temporary != null) {
				try {
					Files.deleteIfExists(temporary);
				} catch (java.io.IOException e) {
					warnings.add("Could not remove replay temporary XML: " + e.getMessage());
					warn(warnings.getLast());
				}
			}
			result = new Result(new ArrayList<>(selected), warnings, cleanupFailure, keepObjects, migration.getExecutionReport());
		}
	}

	protected MigrationCommand createMigrationCommand() { return new MigrationCommand(); }

	private void configureMigration(MigrationCommand migration) {
		migration.setDataSource(getDataSource());
		migration.setCloseDataSource(false);
		migration.setSqlDirectory(sqlDirectory);
		migration.setSetupSqlDirectory(setupSqlDirectory);
		migration.setFinalizeSqlDirectory(finalizeSqlDirectory);
		migration.setSchemaChangeLogTableName(HISTORY_TABLE);
		migration.setRecursive(recursive);
		migration.setEncoding(getEncoding());
		migration.setRepeatableMigrations(repeatableMigrations);
		migration.setRejectNonTransactional(rejectNonTransactional);
		migration.setLockTimeoutSeconds(lockTimeoutSeconds);
		migration.setNoTransactionFileFilter(noTransactionFileFilter);
		migration.setFileDirectory(getFileDirectory());
		migration.setPlaceholders(isPlaceholders());
		migration.setPlaceholderPrefix(getPlaceholderPrefix());
		migration.setPlaceholderSuffix(getPlaceholderSuffix());
		migration.getContext().putAll(getContext());
		migration.setOut(getOut());
		migration.setErr(getErr());
		migration.setConsoleOutputLevel(getConsoleOutputLevel());
	}

	protected Schema readSchema(DisposableSchemaScope scope, String name) throws SQLException { return scope.read(name); }

	private Set<String> schemaNames(Connection connection, Dialect dialect) throws SQLException {
		final SchemaReader reader = dialect.getCatalogReader().getSchemaReader();
		reader.setCatalogName(dialect.getCatalogReader().getCurrentCatalogName(connection));
		final Set<String> names = new LinkedHashSet<>();
		for (Schema schema : reader.getAll(connection)) {
			if (!reader.isSystemSchema(schema.getName())) names.add(schema.getName());
		}
		return names;
	}

	private void discoverCreated(Connection connection, Dialect dialect, Set<String> initial, List<String> created) throws SQLException {
		for (String name : schemaNames(connection, dialect)) if (!initial.contains(name) && !created.contains(name)) created.add(name);
	}

	protected String cleanUp(DisposableSchemaScope scope, Set<String> schemas, List<String> created, Connection connection) {
		return scope.cleanUp(schemas, created, (statements, results) -> runCleanup(connection, statements, results));
	}

	private boolean runCleanup(Connection connection, List<RehearsalStatement> statements, List<StatementResult> results) {
		int index = 1;
		for (RehearsalStatement sql : statements) {
			try (Statement statement = connection.createStatement()) {
				statement.execute(sql.sql());
			} catch (SQLException e) {
				results.add(new StatementResult(index, sql.source(), sql.sql(), StatementOutcome.FAILED, e.getSQLState(), e.getMessage(), null));
				return false;
			}
			index++;
		}
		return true;
	}

	private void publish(Path temporary, Path destination) throws java.io.IOException {
		try {
			Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		} catch (AtomicMoveNotSupportedException e) {
			Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
		}
	}
}
