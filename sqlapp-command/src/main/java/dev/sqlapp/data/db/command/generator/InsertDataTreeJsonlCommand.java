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

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.config.SqlappConfig;
import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.db.command.AbstractTableCommand;
import dev.sqlapp.data.db.command.properties.ForeignKeyDefinitionDirectoryProperty;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.SchemaReader;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.VirtualForeignKeyLoader;
import dev.sqlapp.data.schemas.rowiterator.DataFormat;
import dev.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult;
import dev.sqlapp.jdbc.sql.JdbcTreeDataSession;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.JsonConverter;

import lombok.Getter;
import lombok.Setter;

/**
 * Inserts hierarchical JSON Lines (JSONL) files produced by
 * {@link GenerateDataTreeJsonlCommand} into a database using
 * {@link JdbcTreeDataSession}, propagating generated parent keys (IDENTITY or
 * sequences) to child foreign keys automatically.
 */
@Getter
@Setter
public class InsertDataTreeJsonlCommand extends AbstractTableCommand implements ForeignKeyDefinitionDirectoryProperty {

	/** Input JSONL file (one root tree JSON object per line). */
	private File inputFile;
	/** Target root table name. */
	private String rootTableName;
	/** Number of root trees buffered per JdbcTreeDataSession batch. */
	private int rootBatchSize = 500;
	/** Number of root batches between intermediate commits. */
	private long commitEveryRootBatches = Long.MAX_VALUE;
	/** Optional virtual foreign key definitions directory. */
	private File foreignKeyDefinitionDirectory = null;

	@Getter(lombok.AccessLevel.NONE)
	@Setter(lombok.AccessLevel.NONE)
	private JdbcTreeDataExecutionResult executionResult;
	@Getter(lombok.AccessLevel.NONE)
	@Setter(lombok.AccessLevel.NONE)
	private long insertedRootCount = 0;
	@Getter(lombok.AccessLevel.NONE)
	@Setter(lombok.AccessLevel.NONE)
	private final Map<String, Long> insertedCountsByTable = new LinkedHashMap<>();

	public JdbcTreeDataExecutionResult getExecutionResult() {
		return executionResult;
	}

	public long getInsertedRootCount() {
		return insertedRootCount;
	}

	public Map<String, Long> getInsertedCountsByTable() {
		return Collections.unmodifiableMap(new LinkedHashMap<>(insertedCountsByTable));
	}

	@Override
	protected void doRun() {
		executionResult = null;
		insertedRootCount = 0;
		insertedCountsByTable.clear();
		if (inputFile == null || !inputFile.isFile()) {
			throw new IllegalArgumentException("inputFile must point to an existing JSONL file: " + inputFile);
		}
		if (CommonUtils.isBlank(rootTableName)) {
			throw new IllegalArgumentException("rootTableName is required");
		}
		if (rootBatchSize <= 0) {
			throw new IllegalArgumentException("rootBatchSize must be greater than zero");
		}
		execute(getDataSource(), connection -> {
			final Dialect dialect = this.getDialect(connection);
			final SchemaReader schemaReader = getSchemaReader(connection, dialect);
			final Map<String, Schema> schemaMap = this.getSchemas(connection, dialect, schemaReader, s -> true);
			final Catalog catalog = new Catalog();
			catalog.setDialect(dialect);
			final List<Table> allTables = CommonUtils.list();
			schemaMap.forEach((k, v) -> {
				catalog.getSchemas().add(v);
				v.getTables().forEach(allTables::add);
			});
			if (getForeignKeyDefinitionDirectory() != null) {
				new VirtualForeignKeyLoader().load(catalog, getForeignKeyDefinitionDirectory());
			}
			final Table rootTable = resolveRootTable(allTables);
			final Map<Table, List<Table>> childrenByParent = buildChildMap(allTables, rootTable);
			final List<Table> treeTables = collectTreeTables(rootTable, childrenByParent);

			final JsonConverter jsonConverter = DataFormat.JSON.createJsonConverter();
			connection.setAutoCommit(false);
			try (JdbcTreeDataSession session = new JdbcTreeDataSession(connection, treeTables)) {
				session.setRootBatchSize(rootBatchSize);
				session.setCommitEveryRootBatches(commitEveryRootBatches);
				executionResult = session.execute(s -> {
					try (BufferedReader reader = Files.newBufferedReader(inputFile.toPath(), StandardCharsets.UTF_8)) {
						String line;
						long lineNo = 0;
						while ((line = reader.readLine()) != null) {
							lineNo++;
							if (line.isBlank()) {
								continue;
							}
							@SuppressWarnings("unchecked")
							final Map<String, Object> rootMap = jsonConverter.fromJsonString(line, Map.class);
							insertNode(s, rootTable, rootMap, childrenByParent, lineNo);
							insertedRootCount++;
						}
					} catch (IOException e) {
						throw new RuntimeException("Failed to read tree JSONL file: " + inputFile.getAbsolutePath(), e);
					}
				});
			}
			info("Tree JSONL inserted. file=", inputFile.getAbsolutePath(), ", rootTable=", rootTable.getName(),
					", rootRows=", insertedRootCount, ", counts=", insertedCountsByTable);
		});
	}

	private void insertNode(final JdbcTreeDataSession session, final Table table, final Map<String, Object> nodeMap,
			final Map<Table, List<Table>> childrenByParent, final long lineNo) throws SQLException {
		final Map<String, Object> ciMap = CommonUtils.caseInsensitiveMap(nodeMap);
		final Row row = session.newRow(table);
		for (Column column : table.getColumns()) {
			if (!ciMap.containsKey(column.getName())) {
				continue;
			}
			final Object raw = ciMap.get(column.getName());
			final Object converted = convertValue(column, raw);
			row.put(column.getName(), converted);
		}
		row.insert();
		insertedCountsByTable.merge(table.getName(), 1L, Long::sum);

		for (Table childTable : childrenByParent.getOrDefault(table, Collections.emptyList())) {
			if (!ciMap.containsKey(childTable.getName())) {
				continue;
			}
			final Object childrenObj = ciMap.get(childTable.getName());
			if (childrenObj == null) {
				continue;
			}
			if (!(childrenObj instanceof List<?> childList)) {
				throw new IllegalArgumentException("Line " + lineNo + ": expected JSON array for child table "
						+ childTable.getName() + " under " + table.getName());
			}
			for (Object item : childList) {
				if (!(item instanceof Map<?, ?> childRawMap)) {
					throw new IllegalArgumentException("Line " + lineNo + ": expected JSON object element for child table "
							+ childTable.getName());
				}
				@SuppressWarnings("unchecked")
				final Map<String, Object> childMap = (Map<String, Object>) childRawMap;
				insertNode(session, childTable, childMap, childrenByParent, lineNo);
			}
		}
	}

	private static Object convertValue(final Column column, final Object raw) {
		if (raw == null || column.getDataType() == null) {
			return raw;
		}
		final Class<?> targetClass = column.getDataType().getDefaultClass();
		if (targetClass == null || targetClass.isInstance(raw)) {
			return raw;
		}
		return SqlappConfig.getDefault().getConverters().convertObject(raw, targetClass);
	}

	private Table resolveRootTable(final List<Table> tables) {
		final List<Table> matches = tables.stream()
				.filter(t -> CommonUtils.eqIgnoreCase(t.getName(), rootTableName)).toList();
		if (matches.isEmpty()) {
			throw new TableNotFoundException("rootTableName=" + rootTableName + " not found among selected tables.");
		}
		if (matches.size() > 1) {
			throw new MultiTableFoundException("Ambiguous rootTableName=" + rootTableName);
		}
		return matches.get(0);
	}

	private Map<Table, List<Table>> buildChildMap(final List<Table> allTables, final Table rootTable) {
		final Map<Table, List<Table>> childrenByParent = new IdentityHashMap<>();
		final Set<Table> inTree = Collections.newSetFromMap(new IdentityHashMap<>());
		final Deque<Table> queue = new ArrayDeque<>();
		inTree.add(rootTable);
		queue.add(rootTable);
		while (!queue.isEmpty()) {
			final Table parent = queue.poll();
			for (Table candidate : allTables) {
				if (candidate == parent || inTree.contains(candidate)) {
					continue;
				}
				for (ForeignKeyConstraint fk : candidate.getConstraints().getForeignKeyConstraints()) {
					if (fk.getRelatedTable() != null && (SchemaUtils.isSameTable(parent, fk.getRelatedTable())
							|| CommonUtils.eqIgnoreCase(parent.getName(), fk.getRelatedTable().getName()))) {
						childrenByParent.computeIfAbsent(parent, k -> new ArrayList<>()).add(candidate);
						inTree.add(candidate);
						queue.add(candidate);
						break;
					}
				}
			}
		}
		return childrenByParent;
	}

	private List<Table> collectTreeTables(final Table root, final Map<Table, List<Table>> childrenByParent) {
		final List<Table> ordered = new ArrayList<>();
		final Deque<Table> queue = new ArrayDeque<>();
		queue.add(root);
		while (!queue.isEmpty()) {
			final Table current = queue.poll();
			ordered.add(current);
			queue.addAll(childrenByParent.getOrDefault(current, Collections.emptyList()));
		}
		return ordered;
	}
}
