/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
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

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;

import dev.sqlapp.config.SqlappConfig;
import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.db.command.AbstractTableCommand;
import dev.sqlapp.data.db.command.generator.config.ColumnGeneratorConfig;
import dev.sqlapp.data.db.command.generator.config.FileGeneratorConfig;
import dev.sqlapp.data.db.command.generator.config.QueryGeneratorConfig;
import dev.sqlapp.data.db.command.generator.config.TableGeneratorConfig;
import dev.sqlapp.data.db.command.generator.factory.TableGeneratorConfigFactory;
import dev.sqlapp.data.db.command.generator.util.CachedMvelEvaluatorUtils;
import dev.sqlapp.data.db.command.generator.util.GeneratorMvelUtils;
import dev.sqlapp.data.db.command.properties.CsvEncodingProperty;
import dev.sqlapp.data.db.command.properties.DirectoryProperty;
import dev.sqlapp.data.db.command.properties.FetchSizeProperty;
import dev.sqlapp.data.db.command.properties.FileFilterProperty;
import dev.sqlapp.data.db.command.properties.FilesProperty;
import dev.sqlapp.data.db.command.properties.ForeignKeyDefinitionDirectoryProperty;
import dev.sqlapp.data.db.command.properties.GeneratorConfigFactoryProperty;
import dev.sqlapp.data.db.command.properties.OutputDirectoryProperty;
import dev.sqlapp.data.db.command.properties.OutputFileTypeProperty;
import dev.sqlapp.data.db.command.properties.TargetFileProperty;
import dev.sqlapp.data.db.command.properties.UseSchemaNameDirectoryProperty;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.ReadDbObjectPredicate;
import dev.sqlapp.data.db.metadata.SchemaReader;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaTypeHandler;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.Table.TableOrder;
import dev.sqlapp.data.schemas.VirtualForeignKeyLoader;
import dev.sqlapp.data.schemas.rowiterator.DataFormat;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.JsonConverter;
import dev.sqlapp.util.eval.mvel.CachedMvelEvaluator;
import dev.sqlapp.util.eval.mvel.MvelUtils;
import dev.sqlapp.util.file.TextFileWriter;
import dev.sqlapp.util.iterator.IteratorCloseUtils;

import lombok.Getter;
import lombok.Setter;

/**
 * Generates flat per-table data files (CSV, TSV, or JSONL) from generator
 * configurations without executing INSERT statements. Tables are generated in
 * parent-before-child ({@link TableOrder#CREATE}) order so generated parent
 * key columns can be propagated to child foreign-key lookups even offline
 * against a Schema XML ({@code targetFile}).
 */
@Getter
@Setter
public class GenerateDataFileCommand extends AbstractTableCommand
		implements FilesProperty, DirectoryProperty, FileFilterProperty, UseSchemaNameDirectoryProperty,
		GeneratorConfigFactoryProperty, ForeignKeyDefinitionDirectoryProperty, TargetFileProperty,
		OutputDirectoryProperty, OutputFileTypeProperty, CsvEncodingProperty, FetchSizeProperty {

	/** Optional Schema XML file for offline generation without a database connection. */
	private File targetFile;
	/** Output directory for per-table generated files. */
	private File outputDirectory = new File(".");
	/** Output file format: CSV (default), TSV, or JSONL. */
	private DataFormat outputFileType = DataFormat.CSV;
	/** Character encoding for CSV/TSV files. */
	private String csvEncoding = StandardCharsets.UTF_8.name();
	/** Input generator config files. */
	private List<File> files;
	/** Input generator config directory. */
	private File directory;
	private boolean useSchemaNameDirectory = false;
	private Predicate<File> fileFilter = f -> true;
	private int fetchSize = 10000;
	private CachedMvelEvaluator evaluator = CachedMvelEvaluatorUtils.getCachedMvelEvaluator();
	private TableGeneratorConfigFactory generatorConfigFactory = new TableGeneratorConfigFactory();
	private File foreignKeyDefinitionDirectory = null;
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
	/** Optional hard cap on generated rows per table. */
	private Long maxRowsPerTable;
	/** Optional directory restricting fileIterator/fileIteratorRecursive access. */
	private File allowedDataDirectory;
	/** Maximum generated parent key rows retained in memory per parent table for child FK lookups. */
	private int parentKeyCacheLimit = 100000;
	/** Programmatic generator configurations keyed by table name. */
	private Map<String, List<TableGeneratorConfig>> tableConfigs;

	@Getter(lombok.AccessLevel.NONE)
	@Setter(lombok.AccessLevel.NONE)
	private final Map<String, File> writtenFiles = new LinkedHashMap<>();
	@Getter(lombok.AccessLevel.NONE)
	@Setter(lombok.AccessLevel.NONE)
	private final Map<String, Long> generatedCountsByTable = new LinkedHashMap<>();
	@Getter(lombok.AccessLevel.NONE)
	@Setter(lombok.AccessLevel.NONE)
	private final List<String> notes = CommonUtils.list();

	public Map<String, File> getWrittenFiles() {
		return Collections.unmodifiableMap(new LinkedHashMap<>(writtenFiles));
	}

	public Map<String, Long> getGeneratedCountsByTable() {
		return Collections.unmodifiableMap(new LinkedHashMap<>(generatedCountsByTable));
	}

	public List<String> getNotes() {
		return List.copyOf(notes);
	}

	public void setOutputFileType(DataFormat outputFileType) {
		this.outputFileType = outputFileType == null ? DataFormat.CSV : outputFileType;
	}

	public void setOutputFileType(String outputFileType) {
		if (CommonUtils.isBlank(outputFileType)) {
			setOutputFileType(DataFormat.CSV);
			return;
		}
		final DataFormat parsed = DataFormat.parse(outputFileType);
		if (parsed == null) {
			throw new IllegalArgumentException("Unknown outputFileType: " + outputFileType + ". Expected CSV, TSV, or JSONL.");
		}
		setOutputFileType(parsed);
	}

	@Override
	protected void doRun() {
		final CachedMvelEvaluator previousEvaluator = CachedMvelEvaluatorUtils.getCachedMvelEvaluator();
		if (this.evaluator != null) {
			CachedMvelEvaluatorUtils.setCachedMvelEvaluator(this.evaluator);
		}
		final Path previousAllowedDir = GeneratorMvelUtils
				.setAllowedDataDirectory(this.allowedDataDirectory == null ? null : this.allowedDataDirectory.toPath());
		try {
			doRunInternal();
		} finally {
			GeneratorMvelUtils.setAllowedDataDirectory(previousAllowedDir);
			CachedMvelEvaluatorUtils.setCachedMvelEvaluator(previousEvaluator);
		}
	}

	private void doRunInternal() {
		writtenFiles.clear();
		generatedCountsByTable.clear();
		notes.clear();
		validateOptions();
		if (this.evaluator == null) {
			this.evaluator = CachedMvelEvaluatorUtils.getCachedMvelEvaluator();
		} else {
			this.evaluator.addAllStaticMethodsImport(GeneratorMvelUtils.class);
		}
		final Map<String, List<TableGeneratorConfig>> configs = loadTableConfigs();
		if (configs.isEmpty()) {
			info("No generator configuration found.");
			return;
		}
		if (targetFile != null) {
			final List<Table> tables = readTablesFromFile(targetFile);
			generateFiles(null, tables, configs);
		} else {
			executeNoTranAndClose(getDataSource(), connection -> {
				final Dialect dialect = this.getDialect(connection);
				final SchemaReader schemaReader = getSchemaReader(connection, dialect);
				final Map<String, Schema> schemaMap = this.getSchemas(connection, dialect, schemaReader, s -> true);
				final Catalog catalog = new Catalog();
				catalog.setDialect(dialect);
				final List<Table> tables = CommonUtils.list();
				schemaMap.forEach((k, v) -> {
					catalog.getSchemas().add(v);
					v.getTables().forEach(tables::add);
				});
				if (getForeignKeyDefinitionDirectory() != null) {
					new VirtualForeignKeyLoader().load(catalog, getForeignKeyDefinitionDirectory());
				}
				generateFiles(connection, tables, configs);
			});
		}
	}

	private void validateOptions() {
		if (outputDirectory == null) {
			throw new IllegalArgumentException("outputDirectory is required");
		}
		if (outputFileType != DataFormat.CSV && outputFileType != DataFormat.TSV && outputFileType != DataFormat.JSONL) {
			throw new IllegalArgumentException(
					"Unsupported outputFileType: " + outputFileType + ". Supported formats are CSV, TSV, and JSONL.");
		}
		if (maxRowsPerTable != null && maxRowsPerTable <= 0) {
			throw new IllegalArgumentException("maxRowsPerTable must be greater than zero");
		}
		if (parentKeyCacheLimit < 0) {
			throw new IllegalArgumentException("parentKeyCacheLimit must not be negative");
		}
	}

	private void generateFiles(final Connection connection, final List<Table> allTables,
			final Map<String, List<TableGeneratorConfig>> rawConfigs) {
		if (allTables.isEmpty()) {
			throw new TableNotFoundException("No selected table found.");
		}
		final List<Table> sorted = SchemaUtils.getNewSortedTableList(allTables, TableOrder.CREATE);
		final Map<Table, List<TableGeneratorConfig>> resolved = resolveTableConfigs(sorted, rawConfigs);
		final List<Table> configuredTables = sorted.stream().filter(resolved::containsKey).toList();
		if (configuredTables.isEmpty()) {
			throw new TableNotFoundException("No table configuration matched selected tables.");
		}

		// Determine which columns of each parent table are referenced by child FKs.
		final Map<Table, Set<String>> referencedParentCols = new IdentityHashMap<>();
		for (Table child : configuredTables) {
			for (ForeignKeyConstraint fk : child.getConstraints().getForeignKeyConstraints()) {
				final Table parent = findTableInSet(configuredTables, fk.getRelatedTable());
				if (parent == null || parent == child) {
					continue;
				}
				final Set<String> cols = referencedParentCols.computeIfAbsent(parent,
						k -> CommonUtils.caseInsensitiveLinkedSet());
				for (ReferenceColumn refCol : fk.getRelatedColumns()) {
					cols.add(refCol.getName());
				}
			}
		}

		final Map<String, Long> nameCounts = configuredTables.stream()
				.collect(Collectors.groupingBy(t -> t.getName().toUpperCase(Locale.ROOT), Collectors.counting()));
		final Map<Table, List<Map<String, Object>>> generatedParentKeys = new IdentityHashMap<>();

		for (Table table : configuredTables) {
			final List<TableGeneratorConfig> list = resolved.get(table);
			if (list.size() > 1) {
				throw new IllegalArgumentException(
						"File generation supports at most one configuration per table: "
								+ table.getSchemaName() + "." + table.getName());
			}
			final TableGeneratorConfig config = list.get(0);
			final boolean duplicated = nameCounts.get(table.getName().toUpperCase(Locale.ROOT)) > 1;
			final String baseName = duplicated && !CommonUtils.isBlank(table.getSchemaName())
					? table.getSchemaName() + "." + table.getName()
					: table.getName();
			final File outFile = new File(outputDirectory, baseName + "." + outputFileType.getFileExtension());
			generateTableFile(connection, table, config, configuredTables, referencedParentCols, generatedParentKeys,
					outFile, baseName);
		}
	}

	private void generateTableFile(final Connection connection, final Table table, final TableGeneratorConfig config,
			final List<Table> configuredTables, final Map<Table, Set<String>> referencedParentCols,
			final Map<Table, List<Map<String, Object>>> generatedParentKeys, final File outFile,
			final String tableKey) {
		config.setEvaluator(evaluator);
		if (randomSeed != null) {
			config.setRandomSeed(randomSeed);
		}
		if (baseTime != null) {
			config.setBaseTime(baseTime);
		}
		config.check();
		config.validateExpressions();
		config.resolveGenerators(dataLocale, dataFilter);
		config.initializeTableColumnData(table);

		// Resolve lookups: prefer in-run generated parent keys for matching FKs.
		final Set<String> usedGroups = config.getColumns().values().stream()
				.map(ColumnGeneratorConfig::getLookupGroup).filter(g -> !CommonUtils.isEmpty(g))
				.collect(Collectors.toSet());
		for (QueryGeneratorConfig query : config.getQueries().values()) {
			query.setValues(null);
			query.setValueSelectionFunction(null);
			if (!usedGroups.contains(query.getGenerationGroup())) {
				continue;
			}
			final ForeignKeyConstraint matchingFk = findMatchingFk(table, config, query);
			final Table parent = matchingFk == null ? null
					: findTableInSet(configuredTables, matchingFk.getRelatedTable());
			if (parent != null && generatedParentKeys.containsKey(parent)) {
				final List<Map<String, Object>> parentRows = generatedParentKeys.get(parent);
				final List<Map<String, Object>> sliced = applyOffsetLimit(parentRows, query.getOffset(),
						query.getLimit());
				query.loadValues(sliced);
				info("File generation table=", table.getName(), ": propagated ", sliced.size(),
						" parent key rows from ", parent.getName(), " for lookupGroup=", query.getGenerationGroup());
			} else if (connection != null) {
				try {
					query.loadData(connection, fetchSize);
				} catch (SQLException e) {
					throw new RuntimeException("Failed to load query lookup " + query.getGenerationGroup()
							+ " for table " + table.getName(), e);
				}
			} else {
				final String note = "Offline file generation table=" + table.getSchemaName() + "." + table.getName()
						+ ": skipped Query lookup group=" + query.getGenerationGroup()
						+ " (no database connection and parent table not generated in this run).";
				info(note);
				notes.add(note);
			}
		}

		final Map<String, FileGeneratorConfig> fileCacheMap = CommonUtils.map();
		try {
			config.loadFileData((idx, fileCfg) -> {
				final String key = fileCfg.getConditionKey();
				final FileGeneratorConfig cache = fileCacheMap.get(key);
				if (cache != null) {
					fileCfg.copyData(cache);
				} else {
					fileCfg.loadData();
					fileCacheMap.put(key, fileCfg);
				}
			});
		} catch (SQLException e) {
			throw new RuntimeException(e);
		}
		config.setEvaluator(evaluator);
		config.validateLoadedData(false);

		final Long seed = config.getRandomSeed();
		final Random previousRandom = seed == null ? null
				: MvelUtils.setRandom(config.createSelectionRandom("expressions"));
		try {
			config.calculateInitialObjectValues();

			// Build seed rows: for 1:1 PK-FK tables with generated parent keys, seed from parent keys.
			final List<Map<String, Object>> seedRows = resolveSeedRows(table, configuredTables, generatedParentKeys);
			final Set<String> captureCols = referencedParentCols.getOrDefault(table, Collections.emptySet());
			final List<Map<String, Object>> capturedKeys = captureCols.isEmpty() ? null : new ArrayList<>();

			final long written = writeTableFileAtomically(table, config, seedRows, captureCols, capturedKeys, outFile);
			writtenFiles.put(tableKey, outFile);
			generatedCountsByTable.put(tableKey, written);
			if (capturedKeys != null) {
				generatedParentKeys.put(table, capturedKeys);
			}
			info("Generated data file. table=", tableKey, ", format=", outputFileType, ", rows=", written, ", file=",
					outFile.getAbsolutePath());
		} finally {
			if (seed != null) {
				MvelUtils.setRandom(previousRandom);
			}
		}
	}

	private List<Map<String, Object>> resolveSeedRows(final Table table, final List<Table> configuredTables,
			final Map<Table, List<Map<String, Object>>> generatedParentKeys) {
		final ForeignKeyConstraint pkfk = TableGeneratorConfigFactory.getPKFK(table);
		if (pkfk != null) {
			final Table parent = findTableInSet(configuredTables, pkfk.getRelatedTable());
			if (parent != null && generatedParentKeys.containsKey(parent)) {
				final List<Map<String, Object>> parentRows = generatedParentKeys.get(parent);
				final List<Map<String, Object>> mapped = new ArrayList<>(parentRows.size());
				for (Map<String, Object> parentRow : parentRows) {
					final Map<String, Object> seed = CommonUtils.caseInsensitiveLinkedMap();
					for (int i = 0; i < pkfk.getColumns().size(); i++) {
						final String childCol = pkfk.getColumns().get(i).getName();
						final String parentCol = pkfk.getRelatedColumns().get(i).getName();
						if (parentRow.containsKey(parentCol)) {
							seed.put(childCol, parentRow.get(parentCol));
						}
					}
					mapped.add(seed);
				}
				return mapped;
			}
		}
		return List.of(Collections.emptyMap());
	}

	private long writeTableFileAtomically(final Table table, final TableGeneratorConfig config,
			final List<Map<String, Object>> seedRows, final Set<String> captureCols,
			final List<Map<String, Object>> capturedKeys, final File outFile) {
		final Path targetPath = outFile.toPath().toAbsolutePath().normalize();
		try {
			final Path parentDir = targetPath.getParent();
			if (parentDir != null && !Files.exists(parentDir)) {
				Files.createDirectories(parentDir);
			}
			final Path tempFile = Files.createTempFile(parentDir, "." + outFile.getName() + ".", ".tmp");
			Throwable writeFailure = null;
			long totalWritten = 0;
			try {
				if (outputFileType == DataFormat.JSONL) {
					totalWritten = writeJsonl(table, config, seedRows, captureCols, capturedKeys, tempFile);
				} else {
					totalWritten = writeDelimited(table, config, seedRows, captureCols, capturedKeys, tempFile);
				}
				try {
					Files.move(tempFile, targetPath, StandardCopyOption.REPLACE_EXISTING,
							StandardCopyOption.ATOMIC_MOVE);
				} catch (AtomicMoveNotSupportedException e) {
					Files.move(tempFile, targetPath, StandardCopyOption.REPLACE_EXISTING);
				}
				return totalWritten;
			} catch (RuntimeException | Error e) {
				writeFailure = e;
				throw e;
			} catch (Exception e) {
				writeFailure = e;
				throw new RuntimeException("Failed to write generated data file: " + outFile.getAbsolutePath(), e);
			} finally {
				try {
					Files.deleteIfExists(tempFile);
				} catch (IOException e) {
					if (writeFailure != null) {
						writeFailure.addSuppressed(e);
					}
				}
			}
		} catch (IOException e) {
			throw new RuntimeException("Failed to write generated data file: " + outFile.getAbsolutePath(), e);
		}
	}

	private long writeDelimited(final Table table, final TableGeneratorConfig config,
			final List<Map<String, Object>> seedRows, final Set<String> captureCols,
			final List<Map<String, Object>> capturedKeys, final Path tempFile) throws Exception {
		final Charset charset = Charset.forName(csvEncoding);
		long generatedIndex = 0;
		try (BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(Files.newOutputStream(tempFile), charset));
				TextFileWriter csvWriter = outputFileType.createCsvListWriter(bw)) {
			final String[] headers = table.getColumns().stream().map(Column::getName).toArray(String[]::new);
			csvWriter.writeHeader(headers);
			final String[] formatted = new String[table.getColumns().size()];
			for (int startRowIdx = 0; startRowIdx < seedRows.size(); startRowIdx++) {
				config.setSqlStartValue(seedRows.get(startRowIdx));
				Iterator<Map<String, Object>> iterator = null;
				Throwable iterFailure = null;
				try {
					iterator = config.getDataSource().iterator();
					while (iterator.hasNext()) {
						if (maxRowsPerTable != null && generatedIndex >= maxRowsPerTable) {
							throw new IllegalStateException("File generation table=" + table.getName()
									+ ": generated rows exceed maxRowsPerTable=" + maxRowsPerTable + ".");
						}
						final Map<String, Object> rowValues = evaluateRow(config, iterator.next(), startRowIdx,
								generatedIndex);
						for (int i = 0; i < table.getColumns().size(); i++) {
							final Column col = table.getColumns().get(i);
							final Object val = rowValues.get(col.getName());
							formatted[i] = formatColumnValue(col, val);
						}
						csvWriter.writeRow(formatted);
						captureParentKey(captureCols, capturedKeys, rowValues);
						generatedIndex++;
					}
				} catch (RuntimeException | Error e) {
					iterFailure = e;
					throw e;
				} finally {
					IteratorCloseUtils.close(iterFailure, iterator);
				}
			}
		}
		return generatedIndex;
	}

	private long writeJsonl(final Table table, final TableGeneratorConfig config,
			final List<Map<String, Object>> seedRows, final Set<String> captureCols,
			final List<Map<String, Object>> capturedKeys, final Path tempFile) throws IOException {
		final JsonConverter converter = DataFormat.JSON.createJsonConverter();
		converter.setIndentOutput(false);
		long generatedIndex = 0;
		try (BufferedWriter bw = Files.newBufferedWriter(tempFile, StandardCharsets.UTF_8)) {
			for (int startRowIdx = 0; startRowIdx < seedRows.size(); startRowIdx++) {
				config.setSqlStartValue(seedRows.get(startRowIdx));
				Iterator<Map<String, Object>> iterator = null;
				Throwable iterFailure = null;
				try {
					iterator = config.getDataSource().iterator();
					while (iterator.hasNext()) {
						if (maxRowsPerTable != null && generatedIndex >= maxRowsPerTable) {
							throw new IllegalStateException("File generation table=" + table.getName()
									+ ": generated rows exceed maxRowsPerTable=" + maxRowsPerTable + ".");
						}
						final Map<String, Object> rowValues = evaluateRow(config, iterator.next(), startRowIdx,
								generatedIndex);
						final Map<String, Object> outputRow = new LinkedHashMap<>();
						for (Column col : table.getColumns()) {
							if (rowValues.containsKey(col.getName())) {
								outputRow.put(col.getName(), rowValues.get(col.getName()));
							}
						}
						bw.write(converter.toJsonString(outputRow));
						bw.newLine();
						captureParentKey(captureCols, capturedKeys, rowValues);
						generatedIndex++;
					}
				} catch (RuntimeException | Error e) {
					iterFailure = e;
					throw e;
				} finally {
					IteratorCloseUtils.close(iterFailure, iterator);
				}
			}
		}
		return generatedIndex;
	}

	@SuppressWarnings("unchecked")
	private static String formatColumnValue(final Column col, final Object val) {
		if (val == null) {
			return null;
		}
		final Converters configured = SqlappConfig.getDefault().getConverters();
		// Expression and lookup values need not have the column's Java type.
		final Object converted = col.getConverter(configured).convertObject(val);
		return converted == null ? null : col.getFormatter(configured).format(converted);
	}

	private static Map<String, Object> evaluateRow(final TableGeneratorConfig config, final Map<String, Object> input,
			final long startRowIndex, final long generationIndex) {
		final Map<String, Object> mapping = config.convertColumnMapping(input);
		final Map<String, Object> values = config.generateValue(startRowIndex, generationIndex);
		if (mapping != null) {
			values.putAll(mapping);
		}
		return values;
	}

	private void captureParentKey(final Set<String> captureCols, final List<Map<String, Object>> capturedKeys,
			final Map<String, Object> rowValues) {
		if (capturedKeys == null || capturedKeys.size() >= parentKeyCacheLimit) {
			return;
		}
		final Map<String, Object> keyRow = CommonUtils.caseInsensitiveMap();
		for (String col : captureCols) {
			if (rowValues.containsKey(col)) {
				keyRow.put(col, rowValues.get(col));
			}
		}
		capturedKeys.add(keyRow);
	}

	private static ForeignKeyConstraint findMatchingFk(final Table table, final TableGeneratorConfig config,
			final QueryGeneratorConfig query) {
		final String group = query.getGenerationGroup();
		for (ForeignKeyConstraint fk : table.getConstraints().getForeignKeyConstraints()) {
			if (CommonUtils.eqIgnoreCase(fk.getName(), group)) {
				return fk;
			}
		}
		final Set<String> groupCols = config.getColumns().values().stream()
				.filter(c -> CommonUtils.eq(group, c.getLookupGroup())).map(ColumnGeneratorConfig::getName)
				.collect(Collectors.toSet());
		if (groupCols.isEmpty()) {
			return null;
		}
		for (ForeignKeyConstraint fk : table.getConstraints().getForeignKeyConstraints()) {
			final Set<String> fkCols = fk.getColumns().stream().map(Column::getName).collect(Collectors.toSet());
			if (fkCols.size() == groupCols.size()
					&& groupCols.stream().allMatch(gc -> fkCols.stream().anyMatch(fc -> CommonUtils.eqIgnoreCase(gc, fc)))) {
				return fk;
			}
		}
		return null;
	}

	private static List<Map<String, Object>> applyOffsetLimit(final List<Map<String, Object>> rows, final int offset,
			final int limit) {
		if (offset >= rows.size()) {
			return Collections.emptyList();
		}
		final int end = (int) Math.min(rows.size(), (long) offset + limit);
		return new ArrayList<>(rows.subList(offset, end));
	}

	private static Table findTableInSet(final List<Table> tables, final Table target) {
		if (target == null) {
			return null;
		}
		for (Table t : tables) {
			if (SchemaUtils.isSameTable(t, target)) {
				return t;
			}
		}
		for (Table t : tables) {
			if (CommonUtils.eqIgnoreCase(t.getName(), target.getName())
					&& (CommonUtils.isBlank(target.getSchemaName()) || CommonUtils.isBlank(t.getSchemaName())
							|| CommonUtils.eqIgnoreCase(t.getSchemaName(), target.getSchemaName()))) {
				return t;
			}
		}
		return null;
	}

	private List<Table> readTablesFromFile(final File inputFile) {
		try {
			final DbCommonObject<?> obj = SchemaUtils.readXml(inputFile);
			if (getForeignKeyDefinitionDirectory() != null) {
				final VirtualForeignKeyLoader loader = new VirtualForeignKeyLoader();
				final SchemaTypeHandler handler = new SchemaTypeHandler();
				handler.setCatalogConsumer(catalog -> loader.load(catalog, getForeignKeyDefinitionDirectory()));
				handler.setSchemaConsumer(schema -> loader.load(schema, getForeignKeyDefinitionDirectory()));
				handler.setTablesConsumer(tables -> loader.loadTables(tables, getForeignKeyDefinitionDirectory()));
				handler.apply(obj);
			}
			final ReadDbObjectPredicate filter = getMetadataReaderFilter();
			return SchemaUtils.toTables(obj).stream()
					.filter(t -> filter.test(t, null)
							&& (CommonUtils.isBlank(t.getSchemaName()) || filter.test(new Schema(t.getSchemaName()), null)))
					.collect(Collectors.toList());
		} catch (IOException e) {
			throw new RuntimeException(e);
		}
	}

	private Map<Table, List<TableGeneratorConfig>> resolveTableConfigs(final List<Table> tables,
			final Map<String, List<TableGeneratorConfig>> configs) {
		final GenerateDataInsertCommand resolver = new GenerateDataInsertCommand();
		resolver.setUseSchemaNameDirectory(this.useSchemaNameDirectory);
		resolver.setIncludeSchemas(this.getIncludeSchemas());
		resolver.setExcludeSchemas(this.getExcludeSchemas());
		resolver.setIncludeTables(this.getIncludeTables());
		resolver.setExcludeTables(this.getExcludeTables());
		return resolver.resolveTableConfigs(tables, configs);
	}

	private Map<String, List<TableGeneratorConfig>> loadTableConfigs() {
		if (this.tableConfigs != null) {
			return this.tableConfigs;
		}
		final Map<String, List<TableGeneratorConfig>> ret = CommonUtils.caseInsensitiveMap();
		try {
			if (this.files != null) {
				readConfigFiles(this.files, ret);
				return ret;
			}
			if (this.directory == null) {
				return Collections.emptyMap();
			}
			final File[] list = this.directory.listFiles();
			if (list == null) {
				return Collections.emptyMap();
			}
			final File[] sorted = list.clone();
			Arrays.sort(sorted);
			readConfigFiles(List.of(sorted), ret);
			return ret;
		} catch (EncryptedDocumentException | InvalidFormatException | IOException e) {
			throw new RuntimeException(e);
		}
	}

	private void readConfigFiles(final List<File> fileList, final Map<String, List<TableGeneratorConfig>> ret)
			throws EncryptedDocumentException, InvalidFormatException, IOException {
		for (File file : fileList) {
			if (useSchemaNameDirectory) {
				if (!file.isDirectory()) {
					continue;
				}
				final File[] children = file.listFiles();
				if (children == null) {
					continue;
				}
				Arrays.sort(children);
				for (File child : children) {
					addConfigFile(child, ret);
				}
			} else {
				addConfigFile(file, ret);
			}
		}
	}

	private void addConfigFile(final File file, final Map<String, List<TableGeneratorConfig>> ret) {
		if (!fileFilter.test(file)) {
			return;
		}
		final TableGeneratorConfig config = this.generatorConfigFactory.fromFile(file);
		if (config != null) {
			ret.computeIfAbsent(config.getName(), k -> CommonUtils.list()).add(config);
		}
	}
}
