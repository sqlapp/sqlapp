/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-command.
 *
 * sqlapp-command is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-command is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-command.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.command.generator;

import java.io.File;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;

import dev.sqlapp.data.db.command.AbstractTableCommand;
import dev.sqlapp.data.db.command.OutputFormatType;
import dev.sqlapp.data.db.command.generator.config.FileGeneratorConfig;
import dev.sqlapp.data.db.command.generator.config.QueryGeneratorConfig;
import dev.sqlapp.data.db.command.generator.config.TableGeneratorConfig;
import dev.sqlapp.data.db.command.generator.factory.TableGeneratorConfigFactory;
import dev.sqlapp.data.db.command.generator.util.CachedMvelEvaluatorUtils;
import dev.sqlapp.data.db.command.generator.util.GeneratorMvelUtils;
import dev.sqlapp.data.db.command.properties.DirectoryProperty;
import dev.sqlapp.data.db.command.properties.DmlBatchSizeProperty;
import dev.sqlapp.data.db.command.properties.FetchSizeProperty;
import dev.sqlapp.data.db.command.properties.FileFilterProperty;
import dev.sqlapp.data.db.command.properties.FilesProperty;
import dev.sqlapp.data.db.command.properties.ForeignKeyDefinitionDirectoryProperty;
import dev.sqlapp.data.db.command.properties.GeneratorConfigFactoryProperty;
import dev.sqlapp.data.db.command.properties.BatchesPerCommitProperty;
import dev.sqlapp.data.db.command.properties.TargetFileProperty;
import dev.sqlapp.data.db.command.properties.UseSchemaNameDirectoryProperty;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.util.SqlSplitter;
import dev.sqlapp.data.db.dialect.util.SqlSplitter.SplitResult;
import dev.sqlapp.data.db.metadata.SchemaReader;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaTypeHandler;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.Table.TableOrder;
import dev.sqlapp.data.schemas.VirtualForeignKeyLoader;
import dev.sqlapp.iterable.CombinedIterable;
import dev.sqlapp.iterable.IndexedConvertIterable;
import dev.sqlapp.jdbc.bulk.BulkInsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkInsertMethod;
import dev.sqlapp.jdbc.bulk.BulkInsertResolver;
import dev.sqlapp.jdbc.bulk.BulkOption;
import dev.sqlapp.jdbc.bulk.JdbcBatchBulkInsertExecutor;
import dev.sqlapp.jdbc.function.SQLConsumer;
import dev.sqlapp.jdbc.function.SQLRunnable;
import dev.sqlapp.jdbc.sql.CommitCountHolder;
import dev.sqlapp.jdbc.sql.BatchExecResult;
import dev.sqlapp.jdbc.sql.GeneratedKeyInfo;
import dev.sqlapp.jdbc.sql.JdbcBatchIterateHander;
import dev.sqlapp.jdbc.sql.JdbcHandler;
import dev.sqlapp.jdbc.sql.JdbcHandlerUtils;
import dev.sqlapp.jdbc.sql.ResultSetConcurrency;
import dev.sqlapp.jdbc.sql.ResultSetHoldability;
import dev.sqlapp.jdbc.sql.ResultSetType;
import dev.sqlapp.jdbc.sql.SqlConverter;
import dev.sqlapp.jdbc.sql.SqlEvaluationOptions;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;
import dev.sqlapp.jdbc.sql.node.SqlNode;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.DbUtils;
import dev.sqlapp.util.eval.mvel.CachedMvelEvaluator;
import dev.sqlapp.util.eval.mvel.MvelUtils;

import lombok.Getter;
import lombok.Setter;

/**
 * Generate Data and Insert Command
 */
@Getter
@Setter
public class GenerateDataInsertCommand extends AbstractTableCommand implements FilesProperty, DirectoryProperty,
		BatchesPerCommitProperty, FileFilterProperty, UseSchemaNameDirectoryProperty, GeneratorConfigFactoryProperty,
		ForeignKeyDefinitionDirectoryProperty, FetchSizeProperty, DmlBatchSizeProperty, TargetFileProperty {
	/** Optional Schema XML file for offline validation and preview without a database connection. */
	private File targetFile;
	/** input files */
	private List<File> files;
	/** input file directory */
	private File directory;
	/** useSchemaNameDirectory */
	private boolean useSchemaNameDirectory = false;
	/** fetchSize */
	private int fetchSize = 10000;
	/** file filter */
	private Predicate<File> fileFilter = f -> true;
	/**
	 * Number of JDBC batch executions (or single INSERTs when dmlBatchSize is 1)
	 * between commits within a table. Each table is committed when it completes.
	 */
	private long batchesPerCommit = Long.MAX_VALUE;
	/** 式評価 */
	private CachedMvelEvaluator evaluator = CachedMvelEvaluatorUtils.getCachedMvelEvaluator();
	/** TableDataGeneratorConfigFactory */
	private TableGeneratorConfigFactory generatorConfigFactory = new TableGeneratorConfigFactory();
	/** Virtual foreign Key definitions */
	private File foreignKeyDefinitionDirectory = null;
	private RowMonitor rowMonitor = new RowMonitor();
	/**
	 * How rows are written: JDBC_BATCH (default) uses JDBC batches with insertSql;
	 * AUTO uses the database's bulk insert (such as PostgreSQL COPY or MySQL LOAD
	 * DATA) when it can write the same rows and falls back to JDBC batches
	 * otherwise; NATIVE requires the bulk insert. A bulk insert writes a table in
	 * one pass, so batchesPerCommit does not apply to it.
	 */
	private BulkInsertMethod insertMethod = BulkInsertMethod.JDBC_BATCH;

	public void setInsertMethod(BulkInsertMethod insertMethod) {
		this.insertMethod = insertMethod == null ? BulkInsertMethod.JDBC_BATCH : insertMethod;
	}

	public void setInsertMethod(String insertMethod) {
		if (CommonUtils.isBlank(insertMethod)) {
			setInsertMethod((BulkInsertMethod) null);
			return;
		}
		try {
			setInsertMethod(BulkInsertMethod.valueOf(insertMethod.trim().toUpperCase(java.util.Locale.ROOT)));
		} catch (IllegalArgumentException e) {
			throw new IllegalArgumentException(
					"Unknown insertMethod: " + insertMethod + ". Expected JDBC_BATCH, AUTO or NATIVE", e);
		}
	}

	/** Count source rows before inserting to report exact percentage progress. */
	private boolean countRowsBeforeInsert = true;
	/** Generate sample rows without executing INSERT or lifecycle SQL hooks. */
	private boolean preview = false;
	/** Maximum sample rows per table generator configuration. */
	private int previewLimit = 10;
	/** Optional JSON or YAML file receiving structured preview rows, diagnostics and notes. */
	private File previewReportFile;
	/** Fail preview execution when any schema diagnostic is detected. */
	private boolean failOnPreviewDiagnostics = false;
	/** Optional hard cap on generated rows per table (null means unlimited). */
	private Long maxRowsPerTable;
	/**
	 * When false, rejects configurations containing custom initializeSql,
	 * finalizeSql, or insertSql so only schema-generated INSERT runs.
	 */
	private boolean allowCustomSqlHooks = true;
	/**
	 * Optional directory restricting fileIterator/fileIteratorRecursive access to
	 * paths inside this directory.
	 */
	private File allowedDataDirectory;
	@Getter(lombok.AccessLevel.NONE)
	@Setter(lombok.AccessLevel.NONE)
	private final List<GeneratorPreviewRow> previewRows = CommonUtils.list();
	@Getter(lombok.AccessLevel.NONE)
	@Setter(lombok.AccessLevel.NONE)
	private final List<GeneratorPreviewDiagnostic> previewDiagnostics = CommonUtils.list();
	@Getter(lombok.AccessLevel.NONE)
	@Setter(lombok.AccessLevel.NONE)
	private final List<String> previewNotes = CommonUtils.list();

	public List<GeneratorPreviewDiagnostic> getPreviewDiagnostics() {
		return List.copyOf(previewDiagnostics);
	}

	public List<GeneratorPreviewRow> getPreviewRows() {
		return List.copyOf(previewRows);
	}

	public List<String> getPreviewNotes() {
		return List.copyOf(previewNotes);
	}

	public GeneratorPreviewReport getPreviewReport() {
		return GeneratorPreviewReport.from(targetFile != null, previewLimit, randomSeed, baseTime, previewNotes,
				previewRows, previewDiagnostics);
	}

	/** Progress of the load; a commit makes the rows of the current table permanent. */
	@Getter(lombok.AccessLevel.NONE)
	@Setter(lombok.AccessLevel.NONE)
	private final GeneratorLoadTracker loadTracker = new GeneratorLoadTracker();
	@Getter(lombok.AccessLevel.NONE)
	@Setter(lombok.AccessLevel.NONE)
	private boolean planning;

	/**
	 * What the last {@link #run()} wrote for each table, also when it failed. It can
	 * be read from another thread while the command runs.
	 */
	public GeneratorLoadResult getLoadResult() {
		return loadTracker.result();
	}

	/**
	 * Checks the configurations against the database and counts the rows that
	 * {@link #run()} would insert. Nothing is inserted and no SQL hook runs; the
	 * connection is read-only where the database supports it. The count is unknown
	 * ({@code null}) when startValueSql reads a table that the same load fills
	 * before.
	 */
	public GeneratorLoadResult plan() {
		planning = true;
		try {
			run();
		} finally {
			planning = false;
		}
		return getLoadResult();
	}

	private Long randomSeed;
	private LocalDateTime baseTime;
	/**
	 * Language tag, such as ja-JP, of the data that column generators produce in
	 * configurations without {@code locale}. Null uses the JVM default locale.
	 */
	private String dataLocale;
	/**
	 * Accepted values by generator name, such as {@code address.region}, for
	 * configurations without {@code filter}.
	 */
	private Map<String, List<String>> dataFilter;

	private Map<String, List<TableGeneratorConfig>> tableConfigs;

	public GenerateDataInsertCommand() {
		this.setDmlBatchSize(500);
	}

	private VirtualForeignKeyLoader createVirtualForeignKeyLoader() {
		VirtualForeignKeyLoader loader = new VirtualForeignKeyLoader();
		return loader;
	}

	@Override
	protected void doRun() {
		// Functions such as fileIterator(path, filterExpression) evaluate their
		// expressions with the thread's evaluator; use this command's evaluator.
		final CachedMvelEvaluator previousEvaluator = CachedMvelEvaluatorUtils.getCachedMvelEvaluator();
		if (this.evaluator != null) {
			CachedMvelEvaluatorUtils.setCachedMvelEvaluator(this.evaluator);
		}
		final java.nio.file.Path previousAllowedDir = GeneratorMvelUtils
				.setAllowedDataDirectory(this.allowedDataDirectory == null ? null : this.allowedDataDirectory.toPath());
		try {
			doRunInternal();
		} finally {
			GeneratorMvelUtils.setAllowedDataDirectory(previousAllowedDir);
			CachedMvelEvaluatorUtils.setCachedMvelEvaluator(previousEvaluator);
		}
	}

	private void doRunInternal() {
		previewRows.clear();
		previewDiagnostics.clear();
		previewNotes.clear();
		loadTracker.clear();
		validatePreviewOptions();
		if (this.evaluator == null) {
			this.evaluator = CachedMvelEvaluatorUtils.getCachedMvelEvaluator();
		} else {
			this.evaluator.addAllStaticMethodsImport(GeneratorMvelUtils.class);
		}
		final Map<String, List<TableGeneratorConfig>> tableConfigs;
		if (this.tableConfigs != null) {
			tableConfigs = this.tableConfigs;
		} else {
			try {
				tableConfigs = readConfig();
			} catch (EncryptedDocumentException | InvalidFormatException | IOException e) {
				throw new RuntimeException(e);
			}
			if (tableConfigs.isEmpty()) {
				if (directory != null) {
					info("File not found. configDirectory=" + directory.getAbsolutePath());
				}
				return;
			}
		}
		Throwable failure = null;
		try {
			if (targetFile != null) {
				runOfflinePreview(tableConfigs);
			} else {
				executeGenerator(connection -> {
					final Dialect dialect = this.getDialect(connection);
					final SchemaReader schemaReader = getSchemaReader(connection, dialect);
					final Map<String, Schema> schemaMap = this.getSchemas(connection, dialect, schemaReader, s -> true);
					final Catalog catalog = new Catalog();
					catalog.setDialect(dialect);
					final List<Table> tables = CommonUtils.list();
					schemaMap.forEach((k, v) -> {
						catalog.getSchemas().add(v);
						v.getTables().forEach(t -> {
							tables.add(t);
						});
					});
					VirtualForeignKeyLoader loader = createVirtualForeignKeyLoader();
					loader.load(catalog, getForeignKeyDefinitionDirectory());
					final List<Table> sorted = SchemaUtils.getNewSortedTableList(tables, TableOrder.CREATE);
					if (tables.isEmpty()) {
						throw new TableNotFoundException("includeSchemas=" + Arrays.toString(this.getIncludeSchemas())
								+ ", excludeSchemas=" + Arrays.toString(this.getExcludeSchemas()) + ", includeTables="
								+ Arrays.toString(this.getIncludeTables()) + ", excludeTables="
								+ Arrays.toString(this.getExcludeTables()));
					}
					final Map<Table, List<TableGeneratorConfig>> resolved = prepareResolvedConfigs(sorted,
							tableConfigs);
					if (planning) {
						planRows(connection, dialect, sorted, resolved);
						return;
					}
					if (!preview) {
						connection.setAutoCommit(false);
						loadTracker.start(sorted, resolved, connection.getMetaData().supportsTransactions()
								&& !connection.getAutoCommit());
					}
					for (final Table table : sorted) {
						for (TableGeneratorConfig config : resolved.getOrDefault(table, Collections.emptyList())) {
							info("");
							if (preview) {
								applyFromFileByRow(connection, dialect, table, config);
							} else {
								load(connection, dialect, table, config);
							}
						}
					}
				});
			}
		} catch (RuntimeException | Error e) {
			failure = e;
			throw e;
		} finally {
			if (preview && previewReportFile != null) {
				writePreviewReport(failure);
			}
		}
		if (preview && failOnPreviewDiagnostics && !previewDiagnostics.isEmpty()) {
			final GeneratorPreviewDiagnostic first = previewDiagnostics.get(0);
			throw new IllegalStateException("Generator preview detected " + previewDiagnostics.size()
					+ " schema diagnostic(s). First: table=" + first.row().schemaName() + "." + first.row().tableName()
					+ ", column=" + first.columnName() + ", code=" + first.code() + ", message=" + first.message());
		}
	}

	private void load(final Connection connection, final Dialect dialect, final Table table,
			final TableGeneratorConfig config) throws SQLException {
		insertedRowCounter = new InsertedRowCounter(true);
		loadTracker.running(config);
		try {
			applyFromFileByRow(connection, dialect, table, config);
		} catch (SQLException | RuntimeException | Error e) {
			loadTracker.failed(config, insertedRowCounter.isKnown(), e);
			throw e;
		}
		loadTracker.completed(config);
	}

	private void planRows(final Connection connection, final Dialect dialect, final List<Table> sorted,
			final Map<Table, List<TableGeneratorConfig>> resolved) throws SQLException {
		loadTracker.start(sorted, resolved, true);
		final List<String> filled = CommonUtils.list();
		for (final Table table : sorted) {
			for (TableGeneratorConfig config : resolved.getOrDefault(table, Collections.emptyList())) {
				if (baseTime != null) {
					config.setBaseTime(baseTime);
				}
				final String sql = config.getStartValueSql();
				if (filled.stream().noneMatch(name -> readsTable(sql, name))) {
					loadTracker.planned(config, Math.multiplyExact(config.iterateCount(), countStartRows(connection,
							dialect, getSqlConverter(), sql, startValueParameters(connection, dialect, sql))));
				}
			}
			if (resolved.containsKey(table)) {
				filled.add(table.getName());
			}
		}
	}

	private static boolean readsTable(final String sql, final String tableName) {
		return java.util.regex.Pattern
				.compile("(?<![\\p{L}\\p{N}_$#])" + java.util.regex.Pattern.quote(tableName) + "(?![\\p{L}\\p{N}_$#])",
						java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.UNICODE_CASE)
				.matcher(sql).find();
	}

	/** Commits the rows of the current table and records them as permanent. */
	private void commitRows(final Connection connection) {
		loadTracker.committing();
		commit(connection);
		loadTracker.committed(insertedRowCounter.isKnown() ? insertedRowCounter.getRows() : null);
	}

	private Map<Table, List<TableGeneratorConfig>> prepareResolvedConfigs(final List<Table> sorted,
			final Map<String, List<TableGeneratorConfig>> tableConfigs) {
		final Map<Table, List<TableGeneratorConfig>> resolved = resolveTableConfigs(sorted, tableConfigs);
		// Resolve and validate every selected configuration before executing generation
		// SQL.
		for (Table table : sorted) {
			if (resolved.containsKey(table)) {
				warn(TableGeneratorConfigFactory.getForeignKeyWarning(table));
			}
			for (TableGeneratorConfig config : resolved.getOrDefault(table, Collections.emptyList())) {
				config.setEvaluator(evaluator);
				validateCustomSqlHooks(table, config);
				config.check();
				config.validateExpressions();
				config.resolveGenerators(dataLocale, dataFilter);
				final List<String> unconfigured = config.getUnconfiguredRequiredColumns(table);
				if (!unconfigured.isEmpty()) {
					final String message = "Generator table=" + table.getSchemaName() + "." + table.getName()
							+ ", file=" + config.getFile() + ": NOT NULL columns " + unconfigured
							+ " have no default and no generator setting. INSERT fails unless columnMappingExpression or insertSql supplies them.";
					warn(message);
					if (preview) {
						previewNotes.add(message);
					}
				}
				config.initializeTableColumnData(table);
			}
		}
		return resolved;
	}

	private void runOfflinePreview(final Map<String, List<TableGeneratorConfig>> tableConfigs) {
		final List<Table> tables = readTablesFromFile(targetFile);
		if (tables.isEmpty()) {
			throw new TableNotFoundException("No selected table found in targetFile=" + targetFile.getAbsolutePath()
					+ ". includeSchemas=" + Arrays.toString(this.getIncludeSchemas()) + ", excludeSchemas="
					+ Arrays.toString(this.getExcludeSchemas()) + ", includeTables="
					+ Arrays.toString(this.getIncludeTables()) + ", excludeTables="
					+ Arrays.toString(this.getExcludeTables()));
		}
		final List<Table> sorted = SchemaUtils.getNewSortedTableList(tables, TableOrder.CREATE);
		final Map<Table, List<TableGeneratorConfig>> resolved = prepareResolvedConfigs(sorted, tableConfigs);
		for (final Table table : sorted) {
			for (TableGeneratorConfig config : resolved.getOrDefault(table, Collections.emptyList())) {
				info("");
				previewOffline(table, config);
			}
		}
	}

	private List<Table> readTablesFromFile(final File inputFile) {
		try {
			final DbCommonObject<?> obj = SchemaUtils.readXml(inputFile);
			if (getForeignKeyDefinitionDirectory() != null) {
				final VirtualForeignKeyLoader loader = createVirtualForeignKeyLoader();
				final SchemaTypeHandler handler = new SchemaTypeHandler();
				handler.setCatalogConsumer(catalog -> loader.load(catalog, getForeignKeyDefinitionDirectory()));
				handler.setSchemaConsumer(schema -> loader.load(schema, getForeignKeyDefinitionDirectory()));
				handler.setTablesConsumer(tables -> loader.loadTables(tables, getForeignKeyDefinitionDirectory()));
				handler.apply(obj);
			}
			return filterTables(SchemaUtils.toTables(obj));
		} catch (IOException e) {
			throw new RuntimeException(e);
		}
	}

	private void previewOffline(final Table table, final TableGeneratorConfig tableConfig) {
		tableConfig.setEvaluator(evaluator);
		if (randomSeed != null) {
			tableConfig.setRandomSeed(randomSeed);
		}
		if (baseTime != null) {
			tableConfig.setBaseTime(baseTime);
		}
		info(LOG_SEPARATOR_START, table.getName(), " Offline preview start.", LOG_SEPARATOR_END);
		tableConfig.initializeTableColumnData(table);
		final Set<String> usedGroups = tableConfig.getColumns().values().stream()
				.map(c -> c.getLookupGroup()).filter(g -> !CommonUtils.isEmpty(g)).collect(Collectors.toSet());
		final Set<String> skippedColumns = CommonUtils.set();
		for (QueryGeneratorConfig query : tableConfig.getQueries().values()) {
			query.setValues(null);
			query.setValueSelectionFunction(null);
			if (usedGroups.contains(query.getGenerationGroup())) {
				tableConfig.getColumns().values().stream()
						.filter(c -> CommonUtils.eq(query.getGenerationGroup(), c.getLookupGroup()))
						.forEach(c -> skippedColumns.add(c.getName()));
				final String note = "Offline preview table=" + table.getSchemaName() + "." + table.getName()
						+ ": skipped Query lookup group=" + query.getGenerationGroup()
						+ " (no database connection). Referenced columns are omitted from offline samples.";
				info(note);
				previewNotes.add(note);
			}
		}
		if (!CommonUtils.isBlank(tableConfig.getStartValueSql())) {
			final String note = "Offline preview table=" + table.getSchemaName() + "." + table.getName()
					+ ": skipped startValueSql (no database connection); generating from a single empty seed row.";
			info(note);
			previewNotes.add(note);
		}
		final Map<String, FileGeneratorConfig> fileCacheMap = CommonUtils.map();
		try {
			tableConfig.loadFileData((index, config) -> {
				execute(config.getLookupGroup() + " File", () -> {
					info(config.getDataSourceExpression());
					final String key = config.getConditionKey();
					final FileGeneratorConfig cache = fileCacheMap.get(key);
					if (cache != null) {
						config.copyData(cache);
						info(config.getValues().size() + " rows cache used.");
					} else {
						config.loadData();
						fileCacheMap.put(key, config);
						info(config.getValues().size() + " rows selected.");
					}
				});
			});
		} catch (SQLException e) {
			throw new RuntimeException(e);
		}
		tableConfig.setEvaluator(evaluator);
		tableConfig.validateLoadedData(false);
		final Long seed = tableConfig.getRandomSeed();
		final java.util.Random previousRandom = seed == null ? null
				: MvelUtils.setRandom(tableConfig.createSelectionRandom("expressions"));
		try {
			tableConfig.calculateInitialObjectValues();
			tableConfig.setSqlStartValue(Collections.emptyMap());
			long generated = 0;
			long iterateIndex = 0;
			final List<GeneratorPreviewRow> tableSamples = CommonUtils.list();
			java.util.Iterator<Map<String, Object>> iterator = null;
			Throwable failure = null;
			try {
				iterator = tableConfig.getDataSource().iterator();
				while (generated < previewLimit && iterator.hasNext()) {
					tableSamples.add(recordPreviewSample(table, tableConfig, iterator.next(), 0, iterateIndex,
							generated, skippedColumns));
					generated++;
					iterateIndex++;
				}
			} catch (RuntimeException | Error e) {
				failure = e;
				if (e instanceof RuntimeException runtime) {
					throw rowFailure(table, 0, iterateIndex, generated, runtime);
				}
				throw e;
			} finally {
				dev.sqlapp.util.iterator.IteratorCloseUtils.close(failure, iterator);
				recordUniqueKeyDiagnostics(table, tableSamples);
			}
			info("Offline preview completed. table=", table.getSchemaName(), ".", table.getName(), ", sampledRowCount=",
					generated, ", limit=", previewLimit);
		} finally {
			if (seed != null) {
				MvelUtils.setRandom(previousRandom);
			}
		}
	}

	private void writePreviewReport(final Throwable primaryFailure) {
		try {
			getPreviewReport().write(previewReportFile);
			info("Preview report written. file=", previewReportFile.getAbsolutePath());
		} catch (IOException | RuntimeException e) {
			if (primaryFailure != null) {
				primaryFailure.addSuppressed(e);
			} else {
				throw new RuntimeException("Failed to write preview report. file=" + previewReportFile.getAbsolutePath(),
						e);
			}
		}
	}

	private void validateCustomSqlHooks(final Table table, final TableGeneratorConfig config) {
		if (allowCustomSqlHooks) {
			return;
		}
		final List<String> disallowed = CommonUtils.list();
		if (!CommonUtils.isBlank(config.getInitializeSql())) {
			disallowed.add("initializeSql");
		}
		if (!CommonUtils.isBlank(config.getFinalizeSql())) {
			disallowed.add("finalizeSql");
		}
		if (!CommonUtils.isBlank(config.getInsertSql())) {
			disallowed.add("insertSql");
		}
		if (!disallowed.isEmpty()) {
			throw new IllegalArgumentException("Generator table=" + table.getSchemaName() + "." + table.getName()
					+ ", file=" + config.getFile() + ": custom SQL hooks " + disallowed
					+ " are not allowed when allowCustomSqlHooks=false.");
		}
	}

	private void validatePreviewOptions() {
		if (targetFile != null && !preview) {
			throw new IllegalArgumentException(
					"targetFile offline mode requires preview=true (cannot INSERT without a database connection).");
		}
		if (preview && previewLimit <= 0) {
			throw new IllegalArgumentException("previewLimit must be greater than zero");
		}
		if (maxRowsPerTable != null && maxRowsPerTable <= 0) {
			throw new IllegalArgumentException("maxRowsPerTable must be greater than zero");
		}
	}

	private void executeGenerator(dev.sqlapp.jdbc.function.ExceptionConsumer<Connection> action) {
		if (preview || planning) {
			executeNoTranAndClose(getDataSource(), connection -> {
				Boolean previousReadOnly = null;
				try {
					previousReadOnly = connection.isReadOnly();
					if (!previousReadOnly) {
						connection.setReadOnly(true);
					}
				} catch (SQLException e) {
					debug("Connection does not support setReadOnly(true) for preview: " + e.getMessage());
					previousReadOnly = null;
				}
				try {
					action.accept(connection);
				} finally {
					if (previousReadOnly != null && !previousReadOnly) {
						try {
							connection.setReadOnly(false);
						} catch (SQLException e) {
							debug("Failed to restore connection readOnly state after preview: " + e.getMessage());
						}
					}
				}
			});
		} else {
			execute(getDataSource(), action);
		}
	}

	/**
	 * Resolve against selected Schema tables without mutating caller-owned
	 * configurations.
	 */
	Map<Table, List<TableGeneratorConfig>> resolveTableConfigs(List<Table> tables,
			Map<String, List<TableGeneratorConfig>> configs) {
		final Map<Table, List<TableGeneratorConfig>> resolved = new java.util.IdentityHashMap<>();
		for (List<TableGeneratorConfig> list : configs.values()) {
			for (TableGeneratorConfig config : list) {
				if (CommonUtils.isBlank(config.getName())) {
					throw new TableNotFoundException("Generator table name is required. file=" + config.getFile());
				}
				String schemaName = config.getSchemaName();
				if (isUseSchemaNameDirectory()) {
					File parent = config.getFile() == null ? null : config.getParentDirectory();
					if (parent != null) {
						if (!CommonUtils.isBlank(schemaName)
								&& !CommonUtils.eqIgnoreCase(schemaName, parent.getName())) {
							throw new IllegalArgumentException(
									"Generator schemaName=" + schemaName + " conflicts with schema directory="
											+ parent.getName() + ". file=" + config.getFile());
						}
						if (CommonUtils.isBlank(schemaName)) {
							schemaName = parent.getName();
						}
					} else if (CommonUtils.isBlank(schemaName)) {
						throw new IllegalArgumentException(
								"Generator requires schemaName or a file in a schema directory. table="
										+ config.getName());
					}
				}
				final String schema = schemaName;
				List<Table> candidates = tables.stream()
						.filter(t -> CommonUtils.eqIgnoreCase(t.getName(), config.getName()))
						.filter(t -> CommonUtils.isBlank(schema) || CommonUtils.eqIgnoreCase(t.getSchemaName(), schema))
						.collect(Collectors.toList());
				// Preserve literal identifier case where the metadata supplies an exact match.
				List<Table> exact = candidates.stream().filter(t -> CommonUtils.eq(t.getName(), config.getName()))
						.filter(t -> CommonUtils.isBlank(schema) || CommonUtils.eq(t.getSchemaName(), schema))
						.collect(Collectors.toList());
				if (!exact.isEmpty()) {
					candidates = exact;
				}
				if (candidates.isEmpty()) {
					Table target = new Table(config.getName());
					target.setSchemaName(schema);
					if (!getMetadataReaderFilter().test(target, null) || (!CommonUtils.isBlank(schema)
							&& !getMetadataReaderFilter().test(new Schema(schema), null))) {
						continue;
					}
					throw new TableNotFoundException("Generator target not found among selected tables. schemaName="
							+ schema + ", tableName=" + config.getName() + ", file=" + config.getFile()
							+ ". Check schemaName and table/schema selection filters.");
				}
				if (candidates.size() > 1) {
					String identities = candidates.stream().map(t -> "[catalog=" + t.getCatalogName() + ", schema="
							+ t.getSchemaName() + ", table=" + t.getName() + "]").collect(Collectors.joining(", "));
					throw new MultiTableFoundException("Ambiguous generator target. tableName=" + config.getName()
							+ ", file=" + config.getFile() + ", candidates=" + identities
							+ ". Specify schemaName or use schema directories; restrict the catalog if necessary.");
				}
				resolved.computeIfAbsent(candidates.get(0), t -> CommonUtils.list()).add(config);
			}
		}
		return resolved;
	}

	protected void applyFromFileByRow(final Connection connection, final Dialect dialect, final Table table,
			final TableGeneratorConfig tableConfig) throws SQLException {
		validatePreviewOptions();
		tableConfig.setEvaluator(evaluator);
		if (randomSeed != null) {
			tableConfig.setRandomSeed(randomSeed);
		}
		if (baseTime != null) {
			tableConfig.setBaseTime(baseTime);
		}
		final long start = System.currentTimeMillis();
		final LocalDateTime startLocalTime = LocalDateTime.now();
		final int batchSize = this.getTableOptions().getDmlBatchSize().apply(table);
		final long rowAmplificationFactor = !preview && countRowsBeforeInsert ? tableConfig.iterateCount() : -1;
		info(LOG_SEPARATOR_START, table.getName(), preview ? " Preview start." : " Insert start.", " batchSize=[",
				batchSize, "]. start=[", startLocalTime, "].", LOG_SEPARATOR_END);
		if (!preview && !CommonUtils.isBlank(tableConfig.getStartCountSql())) {
			executeSql(connection, dialect, table, "Start Select count", tableConfig.getStartCountSql());
		}
		info(MESSAGE_SEPARATOR_START,
				"rowAmplificationFactor=[" + (rowAmplificationFactor < 0 ? "unknown" : rowAmplificationFactor) + "]",
				MESSAGE_SEPARATOR_END);
		tableConfig.initializeTableColumnData(table);
		Map<String, QueryGeneratorConfig> cacheMap = CommonUtils.map();
		tableConfig.loadData(connection, (index, config) -> {
			execute(config.getGenerationGroup() + " SQL", () -> {
				info(config.getSelectSql());
				String key = config.getConditionKey();
				final QueryGeneratorConfig cache = cacheMap.get(key);
				if (cache != null) {
					config.copyData(cache);
					info(config.getValues().size() + " rows cache used.");
				} else {
					config.loadData(connection, fetchSize);
					cacheMap.put(key, config);
					info(config.getValues().size() + " rows selected.");
				}
			});
		});
		Map<String, FileGeneratorConfig> fileCacheMap = CommonUtils.map();
		tableConfig.loadFileData((index, config) -> {
			execute(config.getLookupGroup() + " File", () -> {
				info(config.getDataSourceExpression());
				String key = config.getConditionKey();
				FileGeneratorConfig cache = fileCacheMap.get(key);
				if (cache != null) {
					config.copyData(cache);
					info(config.getValues().size() + " rows cache used.");
				} else {
					config.loadData();
					fileCacheMap.put(key, config);
					info(config.getValues().size() + " rows selected.");
				}
			});
		});
		tableConfig.setEvaluator(evaluator);
		tableConfig.validateLoadedData();
		// Seeded expression functions (nextInt, nextAlphaNumeric, nextUUID and so on)
		// make generated values reproducible. Counting and lookups above do not
		// consume this random source, so the values do not depend on them.
		final Long seed = tableConfig.getRandomSeed();
		final java.util.Random previousRandom = seed == null ? null
				: MvelUtils.setRandom(tableConfig.createSelectionRandom("expressions"));
		try {
			generateAndInsert(connection, dialect, table, tableConfig, start, startLocalTime, rowAmplificationFactor);
		} finally {
			if (seed != null) {
				MvelUtils.setRandom(previousRandom);
			}
		}
	}

	private void generateAndInsert(final Connection connection, final Dialect dialect, final Table table,
			final TableGeneratorConfig tableConfig, final long start, final LocalDateTime startLocalTime,
			final long rowAmplificationFactor) throws SQLException {
		tableConfig.calculateInitialObjectValues();
		if (preview) {
			preview(connection, dialect, table, tableConfig);
			return;
		}
		final SqlConverter sqlConverter = getSqlConverter();
		final List<SqlNode> insertSqlNodes;
		final String insertSql;
		if (CommonUtils.isBlank(tableConfig.getInsertSql())) {
			insertSql = this.getGeneratorConfigFactory().createInsertSql(table, dialect, this.getTableOptions(),
					SqlType.INSERT, true);
			insertSqlNodes = createSqlNode(dialect, sqlConverter, insertSql);
		} else {
			insertSql = tableConfig.getInsertSql().trim();
			insertSqlNodes = createSqlNode(dialect, sqlConverter, insertSql);
		}
		final Table startTable = new Table();
		long[] startValueCounter = new long[1];
		final SqlParameterCollection sqlParameterCollection = startValueParameters(connection, dialect,
				tableConfig.getStartValueSql());
		if (countRowsBeforeInsert) {
			execute(table.getName() + " Start Value SQL", () -> {
				info(tableConfig.getStartValueSql());
				startValueCounter[0] = countStartRows(connection, dialect, sqlConverter, tableConfig.getStartValueSql(),
						sqlParameterCollection);
			});
		}
		final long total = countRowsBeforeInsert ? Math.multiplyExact(rowAmplificationFactor, startValueCounter[0])
				: -1;
		if (maxRowsPerTable != null && total > maxRowsPerTable) {
			throw new IllegalStateException("Generator table=" + table.getSchemaName() + "." + table.getName()
					+ ": planned row count=" + total + " exceeds maxRowsPerTable=" + maxRowsPerTable + ".");
		}
		if (total >= 0) {
			loadTracker.planned(tableConfig, total);
		}
		if (!CommonUtils.isBlank(tableConfig.getInitializeSql())) {
			executeSql(connection, dialect, table, "Initialize SQL", tableConfig.getInitializeSql());
		}
		final long[] processedRows = new long[1];
		insertedRowCounter = new InsertedRowCounter(insertSqlNodes.size() == 1);
		final BulkInsertExecutor bulkInsertExecutor = resolveBulkInsertExecutor(dialect, table, tableConfig,
				insertSqlNodes);
		execute(table.getName() + " Insert SQL", () -> {
			try {
				info(insertSql);
				if (rowAmplificationFactor == 0) {
					return;
				}
				if (bulkInsertExecutor != null) {
					processedRows[0] = bulkInsertAll(connection, dialect, sqlParameterCollection, startTable, table,
							insertSqlNodes, total, tableConfig, bulkInsertExecutor);
				} else if (rowAmplificationFactor != 1) {
					processedRows[0] = insertAll(connection, dialect, sqlParameterCollection, startTable, table,
							rowAmplificationFactor, insertSqlNodes, total, tableConfig);
				} else {
					processedRows[0] = copyInsertAll(connection, dialect, sqlParameterCollection, startTable, table,
							rowAmplificationFactor, insertSqlNodes, total, tableConfig);
				}
			} catch (SQLException e) {
				throw e;
			} finally {
				table.setRowIteratorHandler(null);
			}
		});
		if (!CommonUtils.isBlank(tableConfig.getFinalizeSql())) {
			executeSql(connection, dialect, table, "Finalize SQL", tableConfig.getFinalizeSql());
			commit(connection);
		}
		if (!CommonUtils.isBlank(tableConfig.getFinishCountSql())) {
			executeSql(connection, dialect, table, "Select count", tableConfig.getFinishCountSql());
		}
		final long end = System.currentTimeMillis();
		final LocalDateTime endLocalTime = LocalDateTime.now();
		reportInsertedRows(table, processedRows[0], insertedRowCounter);
		info(LOG_SEPARATOR_START, table.getName(), " Insert completed. numberOfRows=[", processedRows[0], "]. start=[",
				startLocalTime, "]. end=[", endLocalTime, "]. [", (end - start), " ms]. rowsPerSecond=[",
				String.format(java.util.Locale.ROOT, "%.1f", processedRows[0] * 1000.0 / Math.max(1, end - start)),
				"].", LOG_SEPARATOR_END);
	}

	private SqlParameterCollection startValueParameters(final Connection connection, final Dialect dialect,
			final String startValueSql) throws SQLException {
		final ParametersContext context = new ParametersContext();
		final SqlParameterCollection parameters = getSqlConverter().parseSql(dialect, context, startValueSql)
				.eval(context, SqlEvaluationOptions.of(dialect));
		parameters.setFetchSize(fetchSize);
		parameters.setResultSetType(ResultSetType.TYPE_FORWARD_ONLY);
		parameters.setResultSetConcurrency(ResultSetConcurrency.CONCUR_READ_ONLY);
		// Vertica and Spanner cannot prepare a holdable cursor. It is only needed for
		// commits while the rows are read.
		parameters.setResultSetHoldability(
				dialect.supportsHoldCursorsOverCommit(connection) ? ResultSetHoldability.HOLD_CURSORS_OVER_COMMIT
						: ResultSetHoldability.CLOSE_CURSORS_AT_COMMIT);
		return parameters;
	}

	/**
	 * Counts the rows of startValueSql. {@code SELECT COUNT(*)} over the query
	 * avoids transferring the rows; when the database rejects it (for example ORDER
	 * BY in a derived table), the work is rolled back to a savepoint and the rows
	 * are counted by reading them.
	 */
	private long countStartRows(final Connection connection, final Dialect dialect, final SqlConverter sqlConverter,
			final String startValueSql, final SqlParameterCollection sqlParameterCollection) throws SQLException {
		final Long counted = countStartRowsBySql(connection, dialect, sqlConverter, startValueSql);
		if (counted != null) {
			return counted;
		}
		long count = 0;
		try (final PreparedStatement statement = JdbcHandlerUtils.getStatement(connection, sqlParameterCollection)) {
			dialect.setFetchSizeForStream(statement, fetchSize);
			try (final ResultSet resultSet = statement.executeQuery()) {
				while (resultSet.next()) {
					count++;
				}
			}
		}
		return count;
	}

	private Long countStartRowsBySql(final Connection connection, final Dialect dialect,
			final SqlConverter sqlConverter, final String startValueSql) throws SQLException {
		String sql = startValueSql.trim();
		while (sql.endsWith(";")) {
			sql = sql.substring(0, sql.length() - 1).trim();
		}
		// The line break keeps a trailing line comment from hiding the parenthesis.
		final String countSql = "SELECT COUNT(*) FROM (" + sql + "\n) sqlapp_start_rows";
		java.sql.Savepoint savepoint = null;
		if (!connection.getAutoCommit()) {
			try {
				savepoint = connection.setSavepoint();
			} catch (SQLException e) {
				// Without a savepoint a failed statement could abort the transaction.
				debug("Savepoints are not available; counting startValueSql rows by reading them. " + e.getMessage());
				return null;
			}
		}
		try {
			final ParametersContext context = new ParametersContext();
			final SqlParameterCollection parameters = sqlConverter.parseSql(dialect, context, countSql).eval(context);
			final long count;
			try (final PreparedStatement statement = JdbcHandlerUtils.getStatement(connection, parameters);
					final ResultSet resultSet = statement.executeQuery()) {
				if (!resultSet.next()) {
					return null;
				}
				count = resultSet.getLong(1);
			}
			if (savepoint != null) {
				releaseSavepointQuietly(connection, savepoint);
			}
			return count;
		} catch (SQLException | RuntimeException e) {
			if (savepoint != null) {
				connection.rollback(savepoint);
				releaseSavepointQuietly(connection, savepoint);
			}
			debug("COUNT(*) over startValueSql failed; counting rows by reading them. " + e.getMessage());
			return null;
		}
	}

	private static void releaseSavepointQuietly(final Connection connection, final java.sql.Savepoint savepoint) {
		try {
			connection.releaseSavepoint(savepoint);
		} catch (SQLException e) {
			// Some drivers release savepoints implicitly or do not support releasing.
		}
	}

	private long insertAll(Connection connection, final Dialect dialect,
			final SqlParameterCollection sqlParameterCollection, final Table startTable, final Table table,
			final long rowAmplificationFactor, final List<SqlNode> insertSqlNodes, final long totalRows,
			final TableGeneratorConfig tableConfig) throws SQLException {
		int batchSize = this.getTableOptions().getDmlBatchSize().apply(table);
		info("rowAmplificationFactor=" + (rowAmplificationFactor < 0 ? "unknown" : rowAmplificationFactor)
				+ ", batchSize=" + batchSize);
		final long[] generatedCount = new long[1];
		try (final PreparedStatement statement = JdbcHandlerUtils.getStatement(connection, sqlParameterCollection)) {
			setStartRowFetchSize(statement, dialect);
			final long[] readRowCount = new long[1];
			final long[] updatedRowCount = new long[1];
			List<Map<String, Object>> resultSetValueMapList = CommonUtils.list();
			// One counter for the whole table so that batchesPerCommit counts JDBC batches
			// across start-row chunks, as in copyInsertAll.
			final CommitCountHolder commitCountHandler = new CommitCountHolder(this.getBatchesPerCommit(),
					this::commitRows);
			try (final JdbcBatchIterateHander handler = createJdbcBatchIterateHander(connection, dialect, table,
					insertSqlNodes, totalRows, generatedCount, updatedRowCount, 1, o -> {
						@SuppressWarnings("unchecked")
						final Map<String, Object> vals = (Map<String, Object>) o;
						final ParametersContext context = new ParametersContext(table, vals);
						context.putAll(this.getContext());
						generatedCount[0]++;
						return context;
					}, conn -> {
						commitCountHandler.commit(conn);
					});) {
				try (final ResultSet resultSet = statement.executeQuery()) {
					DbUtils.readTableMetaData(resultSet, startTable);
					while (resultSet.next()) {
						final Map<String, Object> resultSetValueMap = CommonUtils.upperMap();
						for (int j = 0; j < startTable.getColumns().size(); j++) {
							final Object obj = resultSet.getObject(j + 1);
							final Column column = startTable.getColumns().get(j);
							resultSetValueMap.put(column.getName(), obj);
						}
						resultSetValueMapList.add(resultSetValueMap);
						if (resultSetValueMapList.size() >= batchSize) {
							List<Iterable<Map<String, Object>>> iterableList = CommonUtils.list();
							for (int j = 0; j < resultSetValueMapList.size(); j++) {
								final Map<String, Object> currentResultSetValueMap = resultSetValueMapList.get(j);
								final long startRowIndex = readRowCount[0] - resultSetValueMapList.size() + 1 + j;
								final IndexedConvertIterable<Map<String, Object>, Map<String, Object>> countConvertIterable = new IndexedConvertIterable<>(
										() -> {
											tableConfig.setSqlStartValue(currentResultSetValueMap);
											final Iterable<Map<String, Object>> dataSourceIterable = tableConfig
													.getDataSource();
											return dataSourceIterable;
										}, (i, map) -> {
											try {
												final GeneratedRow row = generateRow(tableConfig, map, startRowIndex,
														generatedCount[0]);
												final Map<String, Object> covertedColumnMapping = row.mapping();
												final Map<String, Object> generatedValue = row.values();
												getRowMonitor().handle(tableConfig, currentResultSetValueMap,
														readRowCount[0], i, generatedCount[0], updatedRowCount[0],
														covertedColumnMapping, generatedValue, startTable, table,
														insertSqlNodes);
												if (covertedColumnMapping != null) {
													generatedValue.putAll(covertedColumnMapping);
												}
												return generatedValue;
											} catch (RuntimeException e) {
												throw rowFailure(table, startRowIndex, i, generatedCount[0], e);
											}
										});
								iterableList.add(countConvertIterable);
							}
							final CombinedIterable<Map<String, Object>> combinedIterable = new CombinedIterable<Map<String, Object>>(
									iterableList);
							handler.execute(connection, combinedIterable);
							resultSetValueMapList.clear();
						}
						readRowCount[0]++;
					}
				}
				if (!CommonUtils.isEmpty(resultSetValueMapList)) {
					List<Iterable<Map<String, Object>>> iterableList = CommonUtils.list();
					for (int j = 0; j < resultSetValueMapList.size(); j++) {
						final Map<String, Object> currentResultSetValueMap = resultSetValueMapList.get(j);
						final long startRowIndex = readRowCount[0] - resultSetValueMapList.size() + j;
						final IndexedConvertIterable<Map<String, Object>, Map<String, Object>> countConvertIterable = new IndexedConvertIterable<>(
								() -> {
									tableConfig.setSqlStartValue(currentResultSetValueMap);
									final Iterable<Map<String, Object>> dataSourceIterable = tableConfig
											.getDataSource();
									return dataSourceIterable;
								}, (i, map) -> {
									try {
										final GeneratedRow row = generateRow(tableConfig, map, startRowIndex,
												generatedCount[0]);
										final Map<String, Object> covertedColumnMapping = row.mapping();
										final Map<String, Object> generatedValue = row.values();
										getRowMonitor().handle(tableConfig, currentResultSetValueMap, readRowCount[0],
												i, generatedCount[0], updatedRowCount[0], covertedColumnMapping,
												generatedValue, startTable, table, insertSqlNodes);
										if (covertedColumnMapping != null) {
											generatedValue.putAll(covertedColumnMapping);
										}
										return generatedValue;
									} catch (RuntimeException e) {
										throw rowFailure(table, startRowIndex, i, generatedCount[0], e);
									}
								});
						iterableList.add(countConvertIterable);
					}
					final CombinedIterable<Map<String, Object>> combinedIterable = new CombinedIterable<Map<String, Object>>(
							iterableList);
					handler.execute(connection, combinedIterable);
					resultSetValueMapList.clear();
				}
				commitCountHandler.finalCommit(connection);
			}
		} catch (SQLException e) {
			throw sqlFailure(table, generatedCount[0], e);
		}
		return generatedCount[0];
	}

	private long copyInsertAll(Connection connection, final Dialect dialect,
			final SqlParameterCollection sqlParameterCollection, final Table startTable, final Table table,
			final long rowAmplificationFactor, final List<SqlNode> insertSqlNodes, final long totalRows,
			final TableGeneratorConfig tableConfig) throws SQLException {
		final int batchSize = this.getTableOptions().getDmlBatchSize().apply(table);
		info("rowAmplificationFactor=" + (rowAmplificationFactor < 0 ? "unknown" : rowAmplificationFactor)
				+ ", batchSize=" + batchSize);
		final long[] generatedCount = new long[1];
		try (final PreparedStatement statement = JdbcHandlerUtils.getStatement(connection, sqlParameterCollection)) {
			setStartRowFetchSize(statement, dialect);
			long[] readRowCount = new long[1];
			final long[] updatedRowCount = new long[1];
			final List<Map<String, Object>> valueList = CommonUtils.list();
			final long batchesPerCommit = this.getBatchesPerCommit();
			final CommitCountHolder commitCountHandler = new CommitCountHolder(batchesPerCommit, this::commitRows);
			try (final ResultSet resultSet = statement.executeQuery();
					final JdbcBatchIterateHander handler = createJdbcBatchIterateHander(connection, dialect, table,
							insertSqlNodes, totalRows, generatedCount, updatedRowCount, Long.MAX_VALUE, o -> {
								@SuppressWarnings("unchecked")
								final Map<String, Object> vals = (Map<String, Object>) o;
								final ParametersContext context = new ParametersContext(table, vals);
								context.putAll(this.getContext());
								generatedCount[0]++;
								return context;
							}, conn -> {
							});) {
				DbUtils.readTableMetaData(resultSet, startTable);
				while (resultSet.next()) {
					final Map<String, Object> resultSetValueMap = CommonUtils.upperMap();
					for (int j = 0; j < startTable.getColumns().size(); j++) {
						final Object obj = resultSet.getObject(j + 1);
						final Column column = startTable.getColumns().get(j);
						resultSetValueMap.put(column.getName(), obj);
					}
					final Map<String, Object> generatedValue;
					java.util.Iterator<Map<String, Object>> iterator = null;
					Throwable failure = null;
					try {
						tableConfig.setSqlStartValue(resultSetValueMap);
						iterator = tableConfig.getDataSource().iterator();
						final Map<String, Object> map = CommonUtils.first(iterator);
						final GeneratedRow row = generateRow(tableConfig, map, readRowCount[0], readRowCount[0]);
						final Map<String, Object> covertedColumnMapping = row.mapping();
						generatedValue = row.values();
						getRowMonitor().handle(tableConfig, resultSetValueMap, readRowCount[0], 0, 0,
								updatedRowCount[0], covertedColumnMapping, generatedValue, startTable, table,
								insertSqlNodes);
						if (covertedColumnMapping != null) {
							generatedValue.putAll(covertedColumnMapping);
						}
					} catch (RuntimeException e) {
						failure = e;
						throw rowFailure(table, readRowCount[0], 0, generatedCount[0], e);
					} catch (Error e) {
						failure = e;
						throw e;
					} finally {
						dev.sqlapp.util.iterator.IteratorCloseUtils.close(failure, iterator);
					}
					valueList.add(generatedValue);
					if (valueList.size() >= batchSize) {
						handler.execute(connection, valueList);
						valueList.clear();
						commitCountHandler.commit(connection);
					}
					readRowCount[0]++;
				}
				if (!CommonUtils.isEmpty(valueList)) {
					handler.execute(connection, valueList);
					commitCountHandler.commit(connection);
					valueList.clear();
				}
				commitCountHandler.finalCommit(connection);
			}
		} catch (SQLException e) {
			throw sqlFailure(table, generatedCount[0], e);
		}
		return generatedCount[0];
	}

	private record GeneratedRow(Map<String, Object> mapping, Map<String, Object> values) {
	}

	private GeneratorPreviewRow recordPreviewSample(final Table table, final TableGeneratorConfig config,
			final Map<String, Object> input, final long startIndex, final long iterateIndex, final long generated,
			final Set<String> skippedColumns) {
		final GeneratedRow row = generateRow(config, input, startIndex, generated);
		if (row.mapping() != null) {
			row.values().putAll(row.mapping());
		}
		final Map<String, Object> columnValues = CommonUtils.linkedMap();
		for (Column column : table.getColumns()) {
			if (row.values().containsKey(column.getName())) {
				columnValues.put(column.getName(), row.values().get(column.getName()));
			}
		}
		final GeneratorPreviewRow sample = new GeneratorPreviewRow(table.getCatalogName(), table.getSchemaName(),
				table.getName(), config.getFile(), startIndex, iterateIndex, columnValues);
		previewRows.add(sample);
		for (GeneratorPreviewDiagnostic diagnostic : GeneratorPreviewValidator.validate(table, sample, skippedColumns)) {
			previewDiagnostics.add(diagnostic);
			info("Preview diagnostic table=", table.getSchemaName(), ".", table.getName(), ", startRowIndex=",
					startIndex, ", iterateIndex=", iterateIndex, ", column=", diagnostic.columnName(), ", code=",
					diagnostic.code(), ", message=", diagnostic.message());
		}
		info("Preview table=", table.getSchemaName(), ".", table.getName(), ", startRowIndex=", startIndex,
				", iterateIndex=", iterateIndex, ", values=", sample.values(), ", types=", sample.valueTypes());
		return sample;
	}

	private void recordUniqueKeyDiagnostics(final Table table, final List<GeneratorPreviewRow> tableSamples) {
		for (GeneratorPreviewDiagnostic diagnostic : GeneratorPreviewValidator.validateUniqueKeys(table, tableSamples)) {
			previewDiagnostics.add(diagnostic);
			info("Preview diagnostic table=", table.getSchemaName(), ".", table.getName(), ", startRowIndex=",
					diagnostic.row().startRowIndex(), ", iterateIndex=", diagnostic.row().iterateIndex(), ", column=",
					diagnostic.columnName(), ", code=", diagnostic.code(), ", message=", diagnostic.message());
		}
	}

	private GeneratedRow generateRow(TableGeneratorConfig config, Map<String, Object> input, long rowNumber,
			long generationIndex) {
		if (!preview && maxRowsPerTable != null && generationIndex >= maxRowsPerTable) {
			throw new IllegalStateException("Generator table=" + config.getSchemaName() + "." + config.getName()
					+ ": generated rows exceed maxRowsPerTable=" + maxRowsPerTable + ".");
		}
		final Map<String, Object> mapping = config.convertColumnMapping(input);
		return new GeneratedRow(mapping, config.generateValue(rowNumber, generationIndex));
	}

	private void preview(Connection connection, Dialect dialect, Table table, TableGeneratorConfig config)
			throws SQLException {
		final ParametersContext context = new ParametersContext();
		final SqlNode node = getSqlConverter().parseSql(dialect, context, config.getStartValueSql());
		final SqlParameterCollection parameters = node.eval(context, SqlEvaluationOptions.of(dialect));
		parameters.setFetchSize(fetchSize);
		parameters.setResultSetType(ResultSetType.TYPE_FORWARD_ONLY);
		parameters.setResultSetConcurrency(ResultSetConcurrency.CONCUR_READ_ONLY);
		long generated = 0;
		long startIndex = 0;
		final List<GeneratorPreviewRow> tableSamples = CommonUtils.list();
		try (final PreparedStatement statement = JdbcHandlerUtils.getStatement(connection, parameters)) {
			setStartRowFetchSize(statement, dialect);
			try (final ResultSet results = statement.executeQuery()) {
				final Table startTable = new Table();
				DbUtils.readTableMetaData(results, startTable);
				while (generated < previewLimit && results.next()) {
					final Map<String, Object> startValues = CommonUtils.upperMap();
					for (int j = 0; j < startTable.getColumns().size(); j++) {
						startValues.put(startTable.getColumns().get(j).getName(), results.getObject(j + 1));
					}
					config.setSqlStartValue(startValues);
					java.util.Iterator<Map<String, Object>> iterator = null;
					Throwable failure = null;
					long iterateIndex = 0;
					try {
						iterator = config.getDataSource().iterator();
						while (generated < previewLimit && iterator.hasNext()) {
							tableSamples.add(recordPreviewSample(table, config, iterator.next(), startIndex,
									iterateIndex, generated, Collections.emptySet()));
							generated++;
							iterateIndex++;
						}
					} catch (RuntimeException | Error e) {
						failure = e;
						if (e instanceof RuntimeException runtime) {
							throw rowFailure(table, startIndex, iterateIndex, generated, runtime);
						}
						throw e;
					} finally {
						dev.sqlapp.util.iterator.IteratorCloseUtils.close(failure, iterator);
					}
					startIndex++;
				}
			}
		} catch (SQLException e) {
			throw new SQLException("Generator preview table=" + table.getSchemaName() + "." + table.getName()
					+ ", sampledRowCount=" + generated + ". " + e.getMessage(), e.getSQLState(), e.getErrorCode(), e);
		} finally {
			recordUniqueKeyDiagnostics(table, tableSamples);
		}
		info("Preview completed. table=", table.getSchemaName(), ".", table.getName(), ", sampledRowCount=", generated,
				", limit=", previewLimit);
	}

	/**
	 * Decides whether rows are written with a vendor bulk insert (COPY, LOAD DATA
	 * and so on) instead of JDBC batches. Returns null for the JDBC batch path.
	 */
	private BulkInsertExecutor resolveBulkInsertExecutor(final Dialect dialect, final Table table,
			final TableGeneratorConfig tableConfig, final List<SqlNode> insertSqlNodes) {
		final BulkInsertMethod method = getInsertMethod();
		if (method == BulkInsertMethod.JDBC_BATCH || preview) {
			return null;
		}
		final String reason = getBulkInsertIneligibility(dialect, table, tableConfig, insertSqlNodes);
		if (reason != null) {
			if (method == BulkInsertMethod.NATIVE) {
				throw new IllegalArgumentException("Generator table=" + table.getSchemaName() + "." + table.getName()
						+ ": insertMethod NATIVE is not available because " + reason + ".");
			}
			info("Generator table=", table.getSchemaName(), ".", table.getName(), ": using JDBC batches because ",
					reason, ".");
			return null;
		}
		final BulkInsertExecutor executor = createBulkInsertExecutor(dialect, method);
		if (method == BulkInsertMethod.AUTO) {
			if (executor instanceof JdbcBatchBulkInsertExecutor) {
				// No vendor bulk insert for this database: keep the regular path, which also
				// reports progress per batch and honors batchesPerCommit.
				return null;
			}
			if (!executor.supportsCallerTransactionAtomicity()) {
				info("Generator table=", table.getSchemaName(), ".", table.getName(),
						": using JDBC batches because the bulk insert does not join the command's transaction.");
				return null;
			}
		} else if (!executor.supportsCallerTransactionAtomicity()) {
			warn("Generator table=" + table.getSchemaName() + "." + table.getName()
					+ ": the NATIVE bulk insert does not join the command's transaction; rows may remain after a later failure.");
		}
		info("Generator table=", table.getSchemaName(), ".", table.getName(), ": insertMethod=", method, ", executor=",
				executor.getClass().getSimpleName());
		return executor;
	}

	/**
	 * @return why a vendor bulk insert cannot write the same rows as insertSql, or
	 *         null when it can
	 */
	private String getBulkInsertIneligibility(final Dialect dialect, final Table table,
			final TableGeneratorConfig tableConfig, final List<SqlNode> insertSqlNodes) {
		if (insertSqlNodes.size() != 1) {
			return "insertSql contains several statements";
		}
		if (table.getColumns().stream().anyMatch(Column::isIdentity)) {
			return "the table has an identity column";
		}
		if (getGeneratorConfigFactory().usesInsertSelectNotExists(table, SqlType.INSERT)) {
			return "the default INSERT skips rows that already exist (unique key), which a bulk insert cannot do";
		}
		if (!CommonUtils.isBlank(tableConfig.getInsertSql()) && !isDefaultInsertSql(dialect, table, tableConfig)) {
			return "insertSql is customized";
		}
		return null;
	}

	private boolean isDefaultInsertSql(final Dialect dialect, final Table table, final TableGeneratorConfig config) {
		final String actual = normalizeSql(config.getInsertSql());
		for (boolean withSchemaName : new boolean[] { false, true }) {
			final String expected = getGeneratorConfigFactory().createInsertSql(table, dialect, getTableOptions(),
					SqlType.INSERT, withSchemaName);
			if (actual.equals(normalizeSql(expected))) {
				return true;
			}
		}
		return false;
	}

	private static String normalizeSql(final String sql) {
		return sql == null ? "" : sql.trim().replaceAll("\\s+", " ");
	}

	/**
	 * Options that make the bulk insert behave like a regular INSERT. Executors
	 * reject options they do not support, so only the relevant ones are set:
	 * PostgreSQL COPY and MySQL LOAD DATA check constraints and fire triggers like
	 * INSERT and accept no extra options, while SQL Server bulk copy skips them and
	 * replaces NULL with column defaults unless told otherwise.
	 */
	protected BulkOption createBulkOption(final Dialect dialect, final BulkInsertExecutor executor, final Table table) {
		final BulkOption.BulkOptionBuilder builder = BulkOption.builder().insertMethod(getInsertMethod());
		final int batchSize = this.getTableOptions().getDmlBatchSize().apply(table);
		if (executor instanceof JdbcBatchBulkInsertExecutor) {
			return builder.batchSize(batchSize).build();
		}
		if ("Microsoft SQL Server".equals(dialect.getProductName())) {
			return builder.batchSize(batchSize).checkConstraints(true).fireTriggers(true).keepNulls(true).build();
		}
		return builder.build();
	}

	/**
	 * Creates the bulk insert executor. Tests may override this.
	 */
	protected BulkInsertExecutor createBulkInsertExecutor(final Dialect dialect, final BulkInsertMethod method) {
		return BulkInsertResolver.resolve(dialect, method);
	}

	private long bulkInsertAll(final Connection connection, final Dialect dialect,
			final SqlParameterCollection sqlParameterCollection, final Table startTable, final Table table,
			final List<SqlNode> insertSqlNodes, final long totalRows, final TableGeneratorConfig tableConfig,
			final BulkInsertExecutor executor) throws SQLException {
		final long[] generatedCount = new long[1];
		final BulkOption option = createBulkOption(dialect, executor, table);
		if (!executor.supportsCallerTransactionAtomicity()) {
			loadTracker.notTransactional();
		}
		try (final PreparedStatement statement = JdbcHandlerUtils.getStatement(connection, sqlParameterCollection)) {
			setStartRowFetchSize(statement, dialect);
			try (final ResultSet resultSet = statement.executeQuery()) {
				DbUtils.readTableMetaData(resultSet, startTable);
				final GeneratedRowIterator rows = new GeneratedRowIterator(resultSet, startTable, table, tableConfig,
						insertSqlNodes, generatedCount, new GeneratorProgress(totalRows, System::nanoTime));
				table.setRowIteratorHandler(c -> rows);
				final long affected;
				try {
					affected = executor.execute(connection, table, option);
				} catch (GeneratorSqlException e) {
					throw e.getCause();
				}
				insertedRowCounter.setRows(affected);
			}
			// Each table is committed when it completes, as with JDBC batches.
			commitRows(connection);
		} catch (SQLException e) {
			throw sqlFailure(table, generatedCount[0], e);
		}
		return generatedCount[0];
	}

	/**
	 * Other statements run on the connection while the startValueSql rows are read:
	 * the inserts, and queries of the database metadata. Connector/J rejects them
	 * during {@link Dialect#setFetchSizeForStream}, so that is only for reads that
	 * run alone.
	 */
	private void setStartRowFetchSize(final PreparedStatement statement, final Dialect dialect) throws SQLException {
		if (fetchSize > 0) {
			statement.setFetchSize(Math.min(fetchSize, dialect.getMaxFetchSize()));
		}
	}

	/** Carries a SQLException through an Iterator. */
	private static final class GeneratorSqlException extends RuntimeException {
		private static final long serialVersionUID = 1L;

		GeneratorSqlException(SQLException cause) {
			super(cause);
		}

		@Override
		public synchronized SQLException getCause() {
			return (SQLException) super.getCause();
		}
	}

	/**
	 * Generates rows lazily from startValueSql rows and dataSourceExpression, so
	 * that a bulk insert can stream them.
	 */
	private final class GeneratedRowIterator implements java.util.Iterator<dev.sqlapp.data.schemas.Row>, AutoCloseable {
		private final ResultSet resultSet;
		private final Table startTable;
		private final Table table;
		private final TableGeneratorConfig tableConfig;
		private final List<SqlNode> insertSqlNodes;
		private final long[] generatedCount;
		private final GeneratorProgress progress;
		private java.util.Iterator<Map<String, Object>> dataSource;
		private Map<String, Object> startValues;
		private long startRowIndex = -1;
		private long iterateIndex;
		private dev.sqlapp.data.schemas.Row nextRow;
		private boolean finished;

		GeneratedRowIterator(ResultSet resultSet, Table startTable, Table table, TableGeneratorConfig tableConfig,
				List<SqlNode> insertSqlNodes, long[] generatedCount, GeneratorProgress progress) {
			this.resultSet = resultSet;
			this.startTable = startTable;
			this.table = table;
			this.tableConfig = tableConfig;
			this.insertSqlNodes = insertSqlNodes;
			this.generatedCount = generatedCount;
			this.progress = progress;
		}

		@Override
		public boolean hasNext() {
			if (nextRow == null && !finished) {
				nextRow = advance();
			}
			return nextRow != null;
		}

		@Override
		public dev.sqlapp.data.schemas.Row next() {
			if (!hasNext()) {
				throw new java.util.NoSuchElementException();
			}
			final dev.sqlapp.data.schemas.Row row = nextRow;
			nextRow = null;
			return row;
		}

		private dev.sqlapp.data.schemas.Row advance() {
			try {
				while (true) {
					if (dataSource != null && dataSource.hasNext()) {
						return toRow(dataSource.next());
					}
					closeDataSource(null);
					if (!resultSet.next()) {
						finished = true;
						return null;
					}
					startValues = CommonUtils.upperMap();
					for (int j = 0; j < startTable.getColumns().size(); j++) {
						startValues.put(startTable.getColumns().get(j).getName(), resultSet.getObject(j + 1));
					}
					startRowIndex++;
					iterateIndex = 0;
					tableConfig.setSqlStartValue(startValues);
					dataSource = tableConfig.getDataSource().iterator();
				}
			} catch (SQLException e) {
				throw new GeneratorSqlException(e);
			}
		}

		private dev.sqlapp.data.schemas.Row toRow(final Map<String, Object> input) {
			try {
				final GeneratedRow generated = generateRow(tableConfig, input, startRowIndex, generatedCount[0]);
				final Map<String, Object> values = generated.values();
				getRowMonitor().handle(tableConfig, startValues, startRowIndex, iterateIndex, generatedCount[0],
						generatedCount[0], generated.mapping(), values, startTable, table, insertSqlNodes);
				if (generated.mapping() != null) {
					values.putAll(generated.mapping());
				}
				final dev.sqlapp.data.schemas.Row row = table.newRow();
				for (final Map.Entry<String, Object> entry : values.entrySet()) {
					final Column column = table.getColumns().get(entry.getKey());
					if (column != null) {
						row.put(column.getName(), entry.getValue());
					}
				}
				generatedCount[0]++;
				iterateIndex++;
				final String message = progress.update(generatedCount[0]);
				if (message != null) {
					info(message);
				}
				return row;
			} catch (RuntimeException e) {
				throw rowFailure(table, startRowIndex, iterateIndex, generatedCount[0], e);
			}
		}

		private void closeDataSource(Throwable failure) {
			final java.util.Iterator<Map<String, Object>> current = dataSource;
			dataSource = null;
			dev.sqlapp.util.iterator.IteratorCloseUtils.close(failure, current);
		}

		@Override
		public void close() {
			closeDataSource(null);
		}
	}

	/** Inserted row count for the current table, from JDBC update counts. */
	@Getter(lombok.AccessLevel.NONE)
	@Setter(lombok.AccessLevel.NONE)
	private InsertedRowCounter insertedRowCounter = new InsertedRowCounter(false);

	/**
	 * Sums JDBC update counts. Drivers may return SUCCESS_NO_INFO for batches, and
	 * a custom insertSql may contain several statements; the count is then unknown.
	 */
	static final class InsertedRowCounter {
		private long rows;
		private boolean known;

		InsertedRowCounter(boolean known) {
			this.known = known;
		}

		void add(int[] counts) {
			if (!known || counts == null) {
				known = false;
				return;
			}
			for (int count : counts) {
				if (count < 0) {
					known = false;
					return;
				}
				rows += count;
			}
		}

		boolean isKnown() {
			return known;
		}

		/** Sets the exact count reported by a bulk insert. */
		void setRows(long rows) {
			this.rows = rows;
			this.known = true;
		}

		long getRows() {
			return rows;
		}
	}

	private void reportInsertedRows(Table table, long generatedRows, InsertedRowCounter counter) {
		if (!counter.isKnown()) {
			info(MESSAGE_SEPARATOR_START, table.getName(), " generatedRows=[", generatedRows,
					"]. insertedRows=[unknown] (the driver or insertSql does not report row counts).",
					MESSAGE_SEPARATOR_END);
			return;
		}
		info(MESSAGE_SEPARATOR_START, table.getName(), " generatedRows=[", generatedRows, "]. insertedRows=[",
				counter.getRows(), "].", MESSAGE_SEPARATOR_END);
		if (counter.getRows() < generatedRows) {
			warn("Generator table=" + table.getSchemaName() + "." + table.getName() + ": "
					+ (generatedRows - counter.getRows()) + " of " + generatedRows
					+ " generated rows were not inserted, for example because insertSql skips rows that already exist.");
		}
	}

	private SQLException sqlFailure(Table table, long convertedCount, SQLException cause) {
		final String message = "Generator table=" + table.getSchemaName() + "." + table.getName()
				+ ", phase=insert/startValueSql, convertedInputCount=" + convertedCount
				+ ". Exact failing row within a JDBC batch is unknown. " + cause.getMessage();
		if (cause instanceof java.sql.BatchUpdateException batch) {
			return new java.sql.BatchUpdateException(message, cause.getSQLState(), cause.getErrorCode(),
					batch.getLargeUpdateCounts(), cause);
		}
		return new SQLException(message, cause.getSQLState(), cause.getErrorCode(), cause);
	}

	private RuntimeException rowFailure(Table table, long startRow, long iterateIndex, long convertedCount,
			RuntimeException cause) {
		return new IllegalStateException("Generator table=" + table.getSchemaName() + "." + table.getName()
				+ ", startRowIndex=" + startRow + ", iterateIndex=" + iterateIndex + ", convertedInputCount="
				+ convertedCount + " (indexes are zero-based). " + cause.getMessage(), cause);
	}

	private List<SqlNode> createSqlNode(Dialect dialect, final SqlConverter sqlConverter, String sql) {
		final SqlSplitter splitter = dialect.createSqlSplitter();
		final List<SplitResult> splitResults = splitter.parse(sql);
		final List<SqlNode> nodes = splitResults.stream().map(c -> {
			final ParametersContext context = new ParametersContext();
			context.putAll(this.getContext());
			if (c.getTextType().isComment() || CommonUtils.isBlank(c.getText())) {
				return null;
			}
			final SqlNode sqlNode = sqlConverter.parseSql(dialect, context, c.getText());
			return sqlNode;
		}).filter(c -> c != null).collect(Collectors.toList());
		return nodes;
	}

	private JdbcBatchIterateHander createJdbcBatchIterateHander(final Connection connection, final Dialect dialect,
			final Table table, final List<SqlNode> nodes, final long total, long[] generatedCount,
			final long[] updatedRowCount, final long handlerCommitSize, Function<Object, Object> valueConverter,
			SQLConsumer<Connection> commitHandler) {
		final GeneratorProgress progress = new GeneratorProgress(total, System::nanoTime);
		if (!nodes.isEmpty() && nodes.get(nodes.size() - 1).returnsGeneratedKeys()) {
			throw new IllegalArgumentException("insertSql of table " + table.getName()
					+ " has generatedKeys=true, but no later statement that could use the keys. Separate the statements as "
					+ dialect.getProductName() + " scripts do, for example with GO for SQL Server and SAP ASE.");
		}
		// Keys of an earlier statement are passed to the later ones of the same row.
		final boolean passesGeneratedKeys = nodes.stream().limit(Math.max(0, nodes.size() - 1L))
				.anyMatch(SqlNode::returnsGeneratedKeys);
		int batchSize = this.getTableOptions().getDmlBatchSize().apply(table);
		if (passesGeneratedKeys && !dialect.supportsGeneratedKeys()) {
			throw new IllegalArgumentException("insertSql of table " + table.getName()
					+ " has generatedKeys=true, but the JDBC driver of " + dialect.getProductName()
					+ " returns no generated keys. Remove it, set dmlBatchSize to 1, and use the current value of the"
					+ " sequence, or the last identity value, in the later statement.");
		}
		if (passesGeneratedKeys) {
			batchSize = dialect.supportsBatchExecuteGeneratedKeys()
					? Math.min(batchSize, dialect.getMaxGeneratedKeysBatchSize())
					: 1;
		}
		final JdbcBatchIterateHander handler = new JdbcBatchIterateHander(nodes, batchSize, handlerCommitSize);
		final Column identityColumn = getSingleIdentityColumn(table);
		if (identityColumn != null) {
			handler.setGeneratedKeyColumnNames(dialect.getGeneratedKeyColumnNames(table, identityColumn));
		}
		handler.setValueConverter(valueConverter);
		handler.setCommitHandler(commitHandler);
		handler.setBatchUpdateResultHandler(result -> {
			updatedRowCount[0] = updatedRowCount[0] + result.getValues().size();
			insertedRowCounter.add(result.getResult());
			if (passesGeneratedKeys && result.getSqlNode().returnsGeneratedKeys()
					&& result.getSqlNode() != nodes.get(nodes.size() - 1)) {
				passGeneratedKeys(table, identityColumn, result);
			}
			debug("execute query batch size=[", result.getResult().length, "]. [", result.getMillis(), " ms]");
			String message = progress.update(generatedCount[0]);
			if (message != null) {
				info(message);
			}
		});
		return handler;
	}

	private static Column getSingleIdentityColumn(final Table table) {
		final List<Column> columns = table.getColumns().stream().filter(Column::isIdentity).toList();
		return columns.size() == 1 ? columns.get(0) : null;
	}

	/** Makes the generated keys of a statement visible to the later statements of the same rows. */
	private static void passGeneratedKeys(final Table table, final Column identityColumn,
			final BatchExecResult result) {
		final List<List<GeneratedKeyInfo>> keysOfRows = CommonUtils.list();
		for (final GeneratedKeyInfo key : result.getGeneratedKeys()) {
			if (key.getColumnNo() == 0) {
				keysOfRows.add(CommonUtils.list());
			}
			keysOfRows.get(keysOfRows.size() - 1).add(key);
		}
		final int rows = result.getValues().size();
		if (keysOfRows.size() != rows) {
			throw new IllegalStateException("The database returned " + keysOfRows.size() + " generated keys for " + rows
					+ " rows of table " + table.getName()
					+ ", so they cannot be passed to the later statements of insertSql. "
					+ "Use an INSERT that adds one row for each generated row, or set dmlBatchSize to 1.");
		}
		for (int i = 0; i < rows; i++) {
			final ParametersContext context = (ParametersContext) result.getValues().get(i).converted();
			for (final GeneratedKeyInfo key : keysOfRows.get(i)) {
				putGeneratedKey(context, table, identityColumn, key.getColumnName(), key);
				putGeneratedKey(context, table, identityColumn, key.getColumnLabel(), key);
			}
			// Some drivers return a name of their own, such as GENERATED_KEY. The key
			// replaces a value of startValueSql with the name of the identity column.
			if (identityColumn != null && keysOfRows.get(i).size() == 1
					&& isUnknownColumn(table, keysOfRows.get(i).get(0))) {
				context.put(identityColumn.getName(), keysOfRows.get(i).get(0).getValue());
			}
		}
	}

	private static boolean isUnknownColumn(final Table table, final GeneratedKeyInfo key) {
		return (key.getColumnName() == null || table.getColumns().get(key.getColumnName()) == null)
				&& (key.getColumnLabel() == null || table.getColumns().get(key.getColumnLabel()) == null);
	}

	private static void putGeneratedKey(final ParametersContext context, final Table table,
			final Column identityColumn, final String name, final GeneratedKeyInfo key) {
		if (CommonUtils.isEmpty(name)) {
			return;
		}
		final Column column = table.getColumns().get(name);
		final String parameterName = column == null ? name : column.getName();
		// Some drivers return every column; keep the values that were inserted.
		if (column == null || column == identityColumn || key.isAutoIncrement() || context.get(parameterName) == null) {
			context.put(parameterName, key.getValue());
			context.put(name, key.getValue());
		}
	}

	private void executeSql(final Connection connection, final Dialect dialect, final Table table, String type,
			String sql) throws SQLException {
		execute(table.getName() + " " + type, () -> {
			final SqlSplitter sqlSplitter = dialect.createSqlSplitter();
			final SqlConverter sqlConverter = getSqlConverter();
			executeSql(sqlSplitter, sqlConverter, dialect, connection, sql);
		});
	}

	private void execute(String type, SQLRunnable run) throws SQLException {
		final long start = System.currentTimeMillis();
		final LocalDateTime startLocalTime = LocalDateTime.now();
		info(MESSAGE_SEPARATOR_START, type, " start. start=[", startLocalTime, "].", MESSAGE_SEPARATOR_END);
		try {
			run.run();
			LocalDateTime endLocalTime = LocalDateTime.now();
			long end = System.currentTimeMillis();
			info(MESSAGE_SEPARATOR_START, type, " completed. end=[", endLocalTime, "]. [", (end - start), " ms].",
					MESSAGE_SEPARATOR_END);
		} catch (RuntimeException e) {
			LocalDateTime endLocalTime = LocalDateTime.now();
			long end = System.currentTimeMillis();
			error(e, MESSAGE_SEPARATOR_START, type, " errored. end=[", endLocalTime, "]. [", (end - start), " ms].",
					MESSAGE_SEPARATOR_END);
			throw e;
		}
	}

	private void executeSql(final SqlSplitter sqlSplitter, final SqlConverter sqlConverter, final Dialect dialect,
			final Connection connection, final String sql) throws SQLException {
		final ParametersContext context = new ParametersContext();
		context.putAll(this.getContext());
		final List<SplitResult> sqls = sqlSplitter.parse(sql);
		for (final SplitResult splitResult : sqls) {
			if (!splitResult.getTextType().isComment()) {
				info(splitResult.getText());
				executeSql(sqlConverter, dialect, connection, splitResult);
			}
		}
	}

	private void executeSql(final SqlConverter sqlConverter, final Dialect dialect, final Connection connection,
			final SplitResult splitResult) throws SQLException {
		final ParametersContext context = new ParametersContext();
		context.putAll(this.getContext());
		final SqlNode sqlNode = sqlConverter.parseSql(dialect, context, splitResult.getText());
		final OutputFormatType outputFormatType = OutputFormatType.TSV;
		final Table table = new Table();
		table.setDialect(dialect);
		final JdbcHandler jdbcHandler = dialect.createJdbcHandler(sqlNode, rs -> {
			boolean first = false;
			if (table.getColumns().size() == 0) {
				DbUtils.readTableMetaData(rs, table);
				final StringBuilder builder = new StringBuilder();
				for (final Column column : table.getColumns()) {
					builder.append(column.getName());
					builder.append(outputFormatType.getSeparator());
				}
				this.info(builder.substring(0, builder.length() - 1));
				first = true;
			}
			final StringBuilder builder = new StringBuilder();
			final int size = table.getColumns().size();
			for (int i = 1; i <= size; i++) {
				final Object obj = rs.getObject(i);
				final Column column = table.getColumns().get(i - 1);
				final String text = dialect.getValueForDisplay(column, obj);
				builder.append(text);
				builder.append(outputFormatType.getSeparator());
			}
			String text = builder.substring(0, builder.length() - 1);
			if (first) {
				this.info(getCharText("-", 10));
			}
			this.info(text);
		});
		jdbcHandler.execute(connection, context);
	}

	private String getCharText(String text, int len) {
		final StringBuilder builder = new StringBuilder(len);
		for (int i = 0; i < len; i++) {
			builder.append(text);
		}
		return builder.toString();
	}

	private Map<String, List<TableGeneratorConfig>> readConfig()
			throws EncryptedDocumentException, InvalidFormatException, IOException {
		final Map<String, List<TableGeneratorConfig>> ret = CommonUtils.caseInsensitiveMap();
		if (this.files != null) {
			readConfig(files, ret);
			return ret;
		}
		if (this.getDirectory() == null) {
			return Collections.emptyMap();
		}
		final File[] files = this.getDirectory().listFiles();
		if (files == null) {
			return Collections.emptyMap();
		}
		readConfig(files, ret);
		return ret;
	}

	private void readConfig(File[] files, Map<String, List<TableGeneratorConfig>> ret)
			throws EncryptedDocumentException, InvalidFormatException, IOException {
		if (files == null) {
			return;
		}
		// Sort so that several configurations for one table run in a stable order.
		final File[] sorted = files.clone();
		Arrays.sort(sorted);
		List<File> fileList = List.of(sorted);
		readConfig(fileList, ret);
	}

	private void readConfig(List<File> files, Map<String, List<TableGeneratorConfig>> ret)
			throws EncryptedDocumentException, InvalidFormatException, IOException {
		for (File file : files) {
			if (isUseSchemaNameDirectory()) {
				if (!file.isDirectory()) {
					continue;
				}
				final File[] children = file.listFiles();
				if (children == null) {
					continue;
				}
				Arrays.sort(children);
				for (File child : children) {
					addTableGeneratorConfig(child, ret);
				}
			} else {
				addTableGeneratorConfig(file, ret);
			}
		}
	}

	protected void addTableGeneratorConfig(File file, final Map<String, List<TableGeneratorConfig>> map) {
		if (!this.getFileFilter().test(file)) {
			return;
		}
		final TableGeneratorConfig config = this.getGeneratorConfigFactory().fromFile(file);
		if (config != null) {
			addTableGeneratorConfig(config, map);
		}
	}

	protected void addTableGeneratorConfig(TableGeneratorConfig tableConfig,
			final Map<String, List<TableGeneratorConfig>> map) {
		List<TableGeneratorConfig> list = map.get(tableConfig.getName());
		if (list == null) {
			list = CommonUtils.list();
			map.put(tableConfig.getName(), list);
		}
		list.add(tableConfig);
	}

	protected SqlConverter getSqlConverter() {
		final SqlConverter sqlConverter = new SqlConverter();
		return sqlConverter;
	}

	/**
	 * JDBCのバッチ実行のサイズを設定します
	 * 
	 * @param batchSize JDBCのバッチ実行のサイズ
	 */
	@Override
	public void setDmlBatchSize(int batchSize) {
		this.getTableOptions().setDmlBatchSize(batchSize);
	}

	public static class RowMonitor {

		public RowMonitor() {
			this.internal = null;
		}

		protected final RowMonitor internal;

		public RowMonitor(RowMonitor internal) {
			this.internal = internal;
		}

		public void handle(final TableGeneratorConfig tableConfig, final Map<String, Object> resultSetValueMap,
				long readRowCount, long dataSourceRowNumber, long generatedCount, long updatedRowCount,
				Map<String, Object> covertedColumnMapping, Map<String, Object> generatedValue, final Table startTable,
				final Table table, final List<SqlNode> insertSqlNodes) {
		}
	}
}
