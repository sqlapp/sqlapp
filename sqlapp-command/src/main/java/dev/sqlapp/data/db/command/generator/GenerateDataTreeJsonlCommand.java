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
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;

import dev.sqlapp.data.db.command.AbstractTableCommand;
import dev.sqlapp.data.db.command.generator.config.FileGeneratorConfig;
import dev.sqlapp.data.db.command.generator.config.QueryGeneratorConfig;
import dev.sqlapp.data.db.command.generator.config.TableGeneratorConfig;
import dev.sqlapp.data.db.command.generator.factory.TableGeneratorConfigFactory;
import dev.sqlapp.data.db.command.generator.util.CachedMvelEvaluatorUtils;
import dev.sqlapp.data.db.command.generator.util.GeneratorMvelUtils;
import dev.sqlapp.data.db.command.properties.DirectoryProperty;
import dev.sqlapp.data.db.command.properties.FetchSizeProperty;
import dev.sqlapp.data.db.command.properties.FileFilterProperty;
import dev.sqlapp.data.db.command.properties.FilesProperty;
import dev.sqlapp.data.db.command.properties.ForeignKeyDefinitionDirectoryProperty;
import dev.sqlapp.data.db.command.properties.GeneratorConfigFactoryProperty;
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
import dev.sqlapp.util.iterator.IteratorCloseUtils;

import lombok.Getter;
import lombok.Setter;

/**
 * Generates hierarchical JSON Lines (JSONL) suitable for TreeInsert
 * ({@code JdbcTreeDataSession} / {@link InsertDataTreeJsonlCommand}).
 * Each line is one root table JSON object with nested child table arrays
 * derived from Schema foreign keys.
 */
@Getter
@Setter
public class GenerateDataTreeJsonlCommand extends AbstractTableCommand
		implements FilesProperty, DirectoryProperty, FileFilterProperty, UseSchemaNameDirectoryProperty,
		GeneratorConfigFactoryProperty, ForeignKeyDefinitionDirectoryProperty, TargetFileProperty, FetchSizeProperty {

	/** Optional Schema XML file for offline generation without a database connection. */
	private File targetFile;
	/** Destination JSONL file (UTF-8, one root tree JSON object per line). */
	private File outputFile;
	/** Optional root table name; inferred automatically when configurations form a single rooted tree. */
	private String rootTableName;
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
	/** Optional hard cap on generated root tree rows. */
	private Long maxRootRows;
	/** Optional directory restricting fileIterator/fileIteratorRecursive access. */
	private File allowedDataDirectory;
	/** Omit IDENTITY columns so TreeInsert lets the database generate them. */
	private boolean omitIdentityColumns = true;
	/** Omit child columns covered by the tree's parent foreign key so TreeInsert propagates parent keys. */
	private boolean omitTreeForeignKeys = true;
	/** Programmatic generator configurations keyed by table name. */
	private Map<String, List<TableGeneratorConfig>> tableConfigs;

	@Getter(lombok.AccessLevel.NONE)
	@Setter(lombok.AccessLevel.NONE)
	private long generatedRootCount = 0;
	@Getter(lombok.AccessLevel.NONE)
	@Setter(lombok.AccessLevel.NONE)
	private final Map<String, Long> generatedCountsByTable = new LinkedHashMap<>();
	@Getter(lombok.AccessLevel.NONE)
	@Setter(lombok.AccessLevel.NONE)
	private final List<String> notes = CommonUtils.list();

	public long getGeneratedRootCount() {
		return generatedRootCount;
	}

	public Map<String, Long> getGeneratedCountsByTable() {
		return Collections.unmodifiableMap(new LinkedHashMap<>(generatedCountsByTable));
	}

	public List<String> getNotes() {
		return List.copyOf(notes);
	}

	private record ChildEdge(Table childTable, ForeignKeyConstraint fk, Set<String> childFkColumnNames,
			Map<String, String> childToParentColumn) {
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
		generatedRootCount = 0;
		generatedCountsByTable.clear();
		notes.clear();
		if (outputFile == null) {
			throw new IllegalArgumentException("outputFile is required");
		}
		if (maxRootRows != null && maxRootRows <= 0) {
			throw new IllegalArgumentException("maxRootRows must be greater than zero");
		}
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
			generateTree(null, tables, configs);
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
				generateTree(connection, tables, configs);
			});
		}
	}

	private void generateTree(final Connection connection, final List<Table> allTables,
			final Map<String, List<TableGeneratorConfig>> rawConfigs) {
		if (allTables.isEmpty()) {
			throw new TableNotFoundException("No selected table found.");
		}
		final List<Table> sorted = SchemaUtils.getNewSortedTableList(allTables, TableOrder.CREATE);
		final Map<Table, List<TableGeneratorConfig>> resolvedMulti = resolveTableConfigs(sorted, rawConfigs);
		final Map<Table, TableGeneratorConfig> configByTable = new IdentityHashMap<>();
		for (Table table : sorted) {
			final List<TableGeneratorConfig> list = resolvedMulti.get(table);
			if (list == null || list.isEmpty()) {
				continue;
			}
			if (list.size() > 1) {
				throw new IllegalArgumentException(
						"Tree JSONL generation supports at most one configuration per table: "
								+ table.getSchemaName() + "." + table.getName());
			}
			configByTable.put(table, list.get(0));
		}
		if (configByTable.isEmpty()) {
			throw new TableNotFoundException("No table configuration matched selected tables.");
		}

		// Build parent -> children edges strictly within the configured table set.
		final Map<Table, List<ChildEdge>> childrenByParent = new IdentityHashMap<>();
		final Map<Table, ChildEdge> parentEdgeByChild = new IdentityHashMap<>();
		final List<Table> configuredTables = sorted.stream().filter(configByTable::containsKey).toList();
		for (Table child : configuredTables) {
			for (ForeignKeyConstraint fk : child.getConstraints().getForeignKeyConstraints()) {
				final Table parent = findTableInSet(configuredTables, fk.getRelatedTable());
				if (parent == null || parent == child) {
					continue;
				}
				if (parentEdgeByChild.containsKey(child)) {
					throw new IllegalArgumentException("Table " + child.getName()
							+ " has multiple parent foreign keys inside the configured tree ("
							+ parentEdgeByChild.get(child).fk().getName() + ", " + fk.getName()
							+ "). Tree JSONL requires a single rooted tree.");
				}
				final Set<String> childFkCols = CommonUtils.caseInsensitiveLinkedSet();
				final Map<String, String> childToParent = CommonUtils.caseInsensitiveLinkedMap();
				for (int i = 0; i < fk.getColumns().size(); i++) {
					final Column cCol = fk.getColumns().get(i);
					final ReferenceColumn rCol = fk.getRelatedColumns().get(i);
					childFkCols.add(cCol.getName());
					childToParent.put(cCol.getName(), rCol.getName());
				}
				final ChildEdge edge = new ChildEdge(child, fk, childFkCols, childToParent);
				parentEdgeByChild.put(child, edge);
				childrenByParent.computeIfAbsent(parent, k -> new ArrayList<>()).add(edge);
			}
		}

		final Table rootTable = resolveRootTable(configuredTables, parentEdgeByChild);
		final List<Table> treeTables = collectReachableTreeTables(rootTable, childrenByParent);
		for (Table configured : configuredTables) {
			if (!treeTables.contains(configured)) {
				throw new IllegalArgumentException("Configured table " + configured.getName()
						+ " is not reachable from root table " + rootTable.getName()
						+ ". Restrict configurations to one rooted tree.");
			}
		}

		// Prepare each table configuration and load lookups.
		final Map<Table, Set<String>> skippedQueryGroups = new IdentityHashMap<>();
		for (Table table : treeTables) {
			final TableGeneratorConfig config = configByTable.get(table);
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
			final ChildEdge incomingEdge = parentEdgeByChild.get(table);
			final Set<String> treeFkCols = incomingEdge == null ? Collections.emptySet()
					: incomingEdge.childFkColumnNames();
			final Set<String> usedGroups = config.getColumns().values().stream()
					.filter(c -> !CommonUtils.isEmpty(c.getLookupGroup()))
					.filter(c -> !treeFkCols.contains(c.getName()))
					.map(c -> c.getLookupGroup()).collect(Collectors.toSet());

			// Clear all query selection functions first; only load external lookups when online.
			final Set<String> skipped = CommonUtils.set();
			for (QueryGeneratorConfig query : config.getQueries().values()) {
				query.setValues(null);
				query.setValueSelectionFunction(null);
				if (usedGroups.contains(query.getGenerationGroup())) {
					if (connection != null) {
						try {
							query.loadData(connection, fetchSize);
						} catch (SQLException e) {
							throw new RuntimeException("Failed to load query lookup " + query.getGenerationGroup()
									+ " for table " + table.getName(), e);
						}
					} else {
						skipped.add(query.getGenerationGroup());
						final String note = "Offline tree JSONL table=" + table.getSchemaName() + "." + table.getName()
								+ ": skipped external Query lookup group=" + query.getGenerationGroup()
								+ " (no database connection).";
						info(note);
						notes.add(note);
					}
				}
			}
			skippedQueryGroups.put(table, skipped);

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
			config.calculateInitialObjectValues();
		}

		// Stream-write JSONL atomically.
		final Map<Table, long[]> indexByTable = new IdentityHashMap<>();
		for (Table t : treeTables) {
			indexByTable.put(t, new long[1]);
		}
		final Map<Table, Random> randomByTable = new IdentityHashMap<>();
		if (randomSeed != null) {
			for (Table t : treeTables) {
				randomByTable.put(t, configByTable.get(t).createSelectionRandom("expressions"));
			}
		}

		final JsonConverter jsonConverter = DataFormat.JSON.createJsonConverter();
		jsonConverter.setIndentOutput(false);

		final Path targetPath = outputFile.toPath().toAbsolutePath().normalize();
		try {
			final Path parentDir = targetPath.getParent();
			if (parentDir != null && !Files.exists(parentDir)) {
				Files.createDirectories(parentDir);
			}
			final Path tempFile = Files.createTempFile(parentDir, "." + outputFile.getName() + ".", ".tmp");
			Throwable writeFailure = null;
			try {
				try (BufferedWriter writer = Files.newBufferedWriter(tempFile, StandardCharsets.UTF_8)) {
					final TableGeneratorConfig rootConfig = configByTable.get(rootTable);
					rootConfig.setSqlStartValue(Collections.emptyMap());
					Iterator<Map<String, Object>> rootIter = null;
					Throwable iterFailure = null;
					try {
						rootIter = rootConfig.getDataSource().iterator();
						long rootIndex = 0;
						while (rootIter.hasNext()) {
							if (maxRootRows != null && rootIndex >= maxRootRows) {
								throw new IllegalStateException("Tree JSONL root table=" + rootTable.getName()
										+ ": generated root rows exceed maxRootRows=" + maxRootRows + ".");
							}
							final Map<String, Object> rootInput = rootIter.next();
							final Map<String, Object> treeNode = buildNode(rootTable, null, Collections.emptyMap(),
									rootInput, rootIndex, configByTable, childrenByParent, indexByTable, randomByTable);
							writer.write(jsonConverter.toJsonString(treeNode));
							writer.newLine();
							rootIndex++;
							generatedRootCount = rootIndex;
						}
					} catch (RuntimeException | Error e) {
						iterFailure = e;
						throw e;
					} finally {
						IteratorCloseUtils.close(iterFailure, rootIter);
					}
				}
				try {
					Files.move(tempFile, targetPath, StandardCopyOption.REPLACE_EXISTING,
							StandardCopyOption.ATOMIC_MOVE);
				} catch (AtomicMoveNotSupportedException e) {
					Files.move(tempFile, targetPath, StandardCopyOption.REPLACE_EXISTING);
				}
			} catch (IOException | RuntimeException | Error e) {
				writeFailure = e;
				throw e;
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
			throw new RuntimeException("Failed to write tree JSONL file: " + outputFile.getAbsolutePath(), e);
		}
		info("Tree JSONL generated. file=", outputFile.getAbsolutePath(), ", rootTable=", rootTable.getName(),
				", rootRows=", generatedRootCount, ", counts=", generatedCountsByTable);
	}

	private Map<String, Object> buildNode(final Table table, final ChildEdge incomingEdge,
			final Map<String, Object> parentGeneratedValues, final Map<String, Object> inputRow, final long parentRowNo,
			final Map<Table, TableGeneratorConfig> configByTable, final Map<Table, List<ChildEdge>> childrenByParent,
			final Map<Table, long[]> indexByTable, final Map<Table, Random> randomByTable) {
		final TableGeneratorConfig config = configByTable.get(table);
		final long generationIndex = indexByTable.get(table)[0]++;
		final Random tableRandom = randomByTable.get(table);
		final Random prevRandom = tableRandom != null ? MvelUtils.setRandom(tableRandom) : null;
		final Map<String, Object> generatedValues;
		try {
			final Map<String, Object> mapping = config.convertColumnMapping(inputRow);
			generatedValues = config.generateValue(parentRowNo, generationIndex);
			if (mapping != null) {
				generatedValues.putAll(mapping);
			}
		} finally {
			if (tableRandom != null) {
				MvelUtils.setRandom(prevRandom);
			}
		}

		final Set<String> treeFkCols = incomingEdge == null ? Collections.emptySet()
				: incomingEdge.childFkColumnNames();
		final Map<String, Object> node = new LinkedHashMap<>();
		for (Column column : table.getColumns()) {
			final String colName = column.getName();
			if (omitIdentityColumns && column.isIdentity()) {
				continue;
			}
			if (treeFkCols.contains(colName)) {
				if (omitTreeForeignKeys) {
					continue;
				}
				final String parentCol = incomingEdge.childToParentColumn().get(colName);
				if (parentGeneratedValues.containsKey(parentCol)) {
					node.put(colName, parentGeneratedValues.get(parentCol));
				}
				continue;
			}
			if (generatedValues.containsKey(colName)) {
				node.put(colName, generatedValues.get(colName));
			}
		}
		generatedCountsByTable.merge(table.getName(), 1L, Long::sum);

		final List<ChildEdge> childEdges = childrenByParent.getOrDefault(table, Collections.emptyList());
		for (ChildEdge childEdge : childEdges) {
			final Table childTable = childEdge.childTable();
			final TableGeneratorConfig childConfig = configByTable.get(childTable);
			final Map<String, Object> childSeed = new LinkedHashMap<>();
			for (Map.Entry<String, String> entry : childEdge.childToParentColumn().entrySet()) {
				if (generatedValues.containsKey(entry.getValue())) {
					childSeed.put(entry.getKey(), generatedValues.get(entry.getValue()));
				}
			}
			childConfig.setSqlStartValue(childSeed);
			final List<Map<String, Object>> childrenList = new ArrayList<>();
			Iterator<Map<String, Object>> childIter = null;
			Throwable failure = null;
			try {
				childIter = childConfig.getDataSource().iterator();
				while (childIter.hasNext()) {
					final Map<String, Object> childInput = childIter.next();
					childrenList.add(buildNode(childTable, childEdge, generatedValues, childInput, generationIndex,
							configByTable, childrenByParent, indexByTable, randomByTable));
				}
			} catch (RuntimeException | Error e) {
				failure = e;
				throw e;
			} finally {
				IteratorCloseUtils.close(failure, childIter);
			}
			node.put(childTable.getName(), childrenList);
		}
		return node;
	}

	private Table resolveRootTable(final List<Table> configuredTables, final Map<Table, ChildEdge> parentEdgeByChild) {
		if (!CommonUtils.isBlank(rootTableName)) {
			final List<Table> matches = configuredTables.stream()
					.filter(t -> CommonUtils.eqIgnoreCase(t.getName(), rootTableName)).toList();
			if (matches.isEmpty()) {
				throw new TableNotFoundException("rootTableName=" + rootTableName
						+ " not found among configured tables.");
			}
			if (matches.size() > 1) {
				throw new MultiTableFoundException("Ambiguous rootTableName=" + rootTableName);
			}
			return matches.get(0);
		}
		final List<Table> roots = configuredTables.stream().filter(t -> !parentEdgeByChild.containsKey(t)).toList();
		if (roots.size() == 1) {
			return roots.get(0);
		}
		if (roots.isEmpty()) {
			throw new IllegalArgumentException(
					"No root table found (possible foreign key cycle). Specify rootTableName explicitly.");
		}
		final String names = roots.stream().map(Table::getName).collect(Collectors.joining(", "));
		throw new IllegalArgumentException("Multiple root tables found [" + names
				+ "]. Specify rootTableName or restrict configurations to a single tree.");
	}

	private List<Table> collectReachableTreeTables(final Table root, final Map<Table, List<ChildEdge>> childrenByParent) {
		final List<Table> ordered = new ArrayList<>();
		final Set<Table> visited = Collections.newSetFromMap(new IdentityHashMap<>());
		final Deque<Table> queue = new ArrayDeque<>();
		queue.add(root);
		while (!queue.isEmpty()) {
			final Table current = queue.poll();
			if (!visited.add(current)) {
				throw new IllegalArgumentException("Foreign key cycle detected involving table " + current.getName());
			}
			ordered.add(current);
			for (ChildEdge edge : childrenByParent.getOrDefault(current, Collections.emptyList())) {
				queue.add(edge.childTable());
			}
		}
		return ordered;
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
