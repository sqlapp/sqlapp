/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.sql;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiPredicate;

import dev.sqlapp.config.SqlappConfig;
import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.SchemaProperties;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.migration.BulkMigrationColumnConversions;
import dev.sqlapp.jdbc.sql.JdbcTreeDataSession.TableOperationMode;
import dev.sqlapp.jdbc.sql.JdbcTreeDataValueVerificationResult.Mismatch;
import dev.sqlapp.jdbc.sql.JdbcTreeDataValueVerificationResult.MismatchKind;
import dev.sqlapp.jdbc.sql.JdbcTreeDataValueVerificationResult.TableResult;
import dev.sqlapp.jdbc.sql.TableRelationTreeHolder.TableRelation;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.DoubleKeyMap;

/**
 * Verifies copied tree values by reading source and target trees with
 * user-specified (or default) SELECT SQL, projecting source rows through the
 * configured {@link JdbcTreeDataColumnMapping}, and comparing root rows by key
 * and child rows as multisets per root.
 * <p>
 * Intended for non-destructive source reads (for example
 * {@link JdbcTreeDataRestart#checkpoint checkpoint} restart or a quiescent
 * source snapshot). When the default {@link JdbcTreeDataRestart#none()} deletes
 * copied source rows, source rows are no longer present for post-copy
 * comparison.
 * </p>
 */
public class JdbcTreeDataValueVerifier implements AutoCloseable {

	private final JdbcTreeDataSession source;
	private final JdbcTreeDataSession target;
	private final List<TablePair> pairs = new ArrayList<>();
	private final DoubleKeyMap<Table, Table, JdbcTreeDataColumnMapping> columnRules = CommonUtils.doubleKeyMap();
	private final Map<Table, Set<String>> excludedTargetColumns = new IdentityHashMap<>();
	private BiPredicate<Column, Column> copyColumnPredicate = (sourceColumn, targetColumn) -> true;
	private List<String> rootKeyColumns;
	private boolean excludeGeneratedAndForeignKeyColumns = true;
	private int maxMismatches = 100;

	public JdbcTreeDataValueVerifier(final JdbcTreeDataSession source, final JdbcTreeDataSession target) {
		this.source = Objects.requireNonNull(source, "source");
		this.target = Objects.requireNonNull(target, "target");
		this.source.setTableOperationMode(TableOperationMode.NONE);
		this.target.setTableOperationMode(TableOperationMode.NONE);
	}

	/**
	 * Registers a source-to-target table pair to verify. The root pair must be
	 * registered before {@link #verify()} is called.
	 */
	public JdbcTreeDataValueVerifier pair(final Table sourceTable, final Table targetTable) {
		Objects.requireNonNull(sourceTable, "sourceTable");
		Objects.requireNonNull(targetTable, "targetTable");
		if (source.getTableRelation(sourceTable) == null) {
			throw new IllegalArgumentException(
					"Source table is not managed by the source session: " + sourceTable.getName());
		}
		if (target.getTableRelation(targetTable) == null) {
			throw new IllegalArgumentException(
					"Target table is not managed by the target session: " + targetTable.getName());
		}
		for (final TablePair existing : pairs) {
			if (existing.source() == sourceTable && existing.target() == targetTable) {
				return this;
			}
			if (existing.target() == targetTable) {
				throw new IllegalArgumentException("Target table " + targetTable.getName()
						+ " is already paired with " + existing.source().getName() + ".");
			}
		}
		pairs.add(new TablePair(sourceTable, targetTable));
		return this;
	}

	/**
	 * Configures an explicit SELECT SQL for a source table. If omitted for a paired
	 * table, {@link JdbcTreeDataSession#select(Table)} is used automatically.
	 */
	public JdbcTreeDataValueVerifier selectSource(final Table table, final String sql) {
		source.select(Objects.requireNonNull(table, "table"), Objects.requireNonNull(sql, "sql"));
		return this;
	}

	/**
	 * Configures an explicit SELECT SQL with a bind context for a source table.
	 */
	public JdbcTreeDataValueVerifier selectSource(final Table table, final String sql, final Object context) {
		source.select(Objects.requireNonNull(table, "table"), Objects.requireNonNull(sql, "sql"), context);
		return this;
	}

	/**
	 * Configures an explicit SELECT SQL for a target table. If omitted for a paired
	 * table, {@link JdbcTreeDataSession#select(Table)} is used automatically.
	 */
	public JdbcTreeDataValueVerifier selectTarget(final Table table, final String sql) {
		target.select(Objects.requireNonNull(table, "table"), Objects.requireNonNull(sql, "sql"));
		return this;
	}

	/**
	 * Configures an explicit SELECT SQL with a bind context for a target table.
	 */
	public JdbcTreeDataValueVerifier selectTarget(final Table table, final String sql, final Object context) {
		target.select(Objects.requireNonNull(table, "table"), Objects.requireNonNull(sql, "sql"), context);
		return this;
	}

	/**
	 * Sets column rename, conversion, and exclusion rules for a table pair.
	 */
	public JdbcTreeDataValueVerifier setColumnMapping(final Table sourceTable, final Table targetTable,
			final JdbcTreeDataColumnMapping mapping) {
		Objects.requireNonNull(sourceTable, "sourceTable");
		Objects.requireNonNull(targetTable, "targetTable");
		Objects.requireNonNull(mapping, "mapping");
		columnRules.put(sourceTable, targetTable, mapping);
		return this;
	}

	public JdbcTreeDataValueVerifier setCopyColumnPredicate(final BiPredicate<Column, Column> copyColumnPredicate) {
		this.copyColumnPredicate = Objects.requireNonNull(copyColumnPredicate, "copyColumnPredicate");
		return this;
	}

	/**
	 * Sets source column names that identify each root tree when matching source
	 * roots with target roots (for example, a natural key when target primary keys
	 * are generated). When omitted, the source root table's primary key columns are
	 * used.
	 */
	public JdbcTreeDataValueVerifier setRootKeyColumns(final String... sourceColumnNames) {
		Objects.requireNonNull(sourceColumnNames, "sourceColumnNames");
		return setRootKeyColumns(List.of(sourceColumnNames));
	}

	public JdbcTreeDataValueVerifier setRootKeyColumns(final List<String> sourceColumnNames) {
		Objects.requireNonNull(sourceColumnNames, "sourceColumnNames");
		if (sourceColumnNames.isEmpty()) {
			throw new IllegalArgumentException("rootKeyColumns must not be empty.");
		}
		this.rootKeyColumns = List.copyOf(sourceColumnNames);
		return this;
	}

	/**
	 * Excludes specific target columns from value comparison (for example generated
	 * IDs, foreign keys, or audit timestamps).
	 */
	public JdbcTreeDataValueVerifier excludeTargetColumns(final Table targetTable, final String... targetColumnNames) {
		Objects.requireNonNull(targetTable, "targetTable");
		Objects.requireNonNull(targetColumnNames, "targetColumnNames");
		final Set<String> excluded = excludedTargetColumns.computeIfAbsent(targetTable, k -> new LinkedHashSet<>());
		for (final String name : targetColumnNames) {
			if (name == null || name.isBlank()) {
				throw new IllegalArgumentException("Excluded column name must not be blank.");
			}
			excluded.add(name.toUpperCase(Locale.ROOT));
		}
		return this;
	}

	/**
	 * Controls whether target identity columns and foreign-key columns referencing
	 * parent tables are automatically excluded from value comparison (default
	 * {@code true}). Root key columns are never excluded automatically.
	 */
	public JdbcTreeDataValueVerifier setExcludeGeneratedAndForeignKeyColumns(final boolean exclude) {
		this.excludeGeneratedAndForeignKeyColumns = exclude;
		return this;
	}

	/**
	 * Maximum number of detailed {@link Mismatch} entries retained in the result
	 * (default 100).
	 */
	public JdbcTreeDataValueVerifier setMaxMismatches(final int maxMismatches) {
		if (maxMismatches <= 0) {
			throw new IllegalArgumentException("maxMismatches must be greater than zero.");
		}
		this.maxMismatches = maxMismatches;
		return this;
	}

	/**
	 * Reads both source and target trees and compares root and child row values.
	 */
	public JdbcTreeDataValueVerificationResult verify() throws SQLException {
		if (pairs.isEmpty()) {
			throw new IllegalStateException("At least the root table pair must be registered before verify().");
		}
		final Table sourceRoot = source.getRootTableRelation().getTable();
		final Table targetRoot = target.getRootTableRelation().getTable();
		TablePair rootPair = null;
		final List<TablePair> childPairs = new ArrayList<>();
		for (final TablePair pair : pairs) {
			if (pair.source() == sourceRoot && pair.target() == targetRoot) {
				rootPair = pair;
			} else if (pair.source() == sourceRoot || pair.target() == targetRoot) {
				throw new IllegalStateException("Root tables must be paired with each other: " + sourceRoot.getName()
						+ " -> " + targetRoot.getName());
			} else {
				childPairs.add(pair);
			}
		}
		if (rootPair == null) {
			throw new IllegalStateException("The root table pair (" + sourceRoot.getName() + " -> "
					+ targetRoot.getName() + ") must be registered.");
		}

		// Ensure every paired table has a SELECT registered (defaulting to select(table)).
		for (final TablePair pair : pairs) {
			final TableRelation srcRel = source.getTableRelation(pair.source());
			if (!srcRel.isSelectRegistered()) {
				source.select(pair.source());
			}
			final TableRelation tgtRel = target.getTableRelation(pair.target());
			if (!tgtRel.isSelectRegistered()) {
				target.select(pair.target());
			}
		}

		final List<String> resolvedRootKeys = resolveRootKeyColumns(sourceRoot);
		final Map<TablePair, PairPlan> plans = new LinkedHashMap<>();
		for (final TablePair pair : pairs) {
			final boolean isRoot = pair == rootPair;
			plans.put(pair, buildPlan(pair, isRoot ? resolvedRootKeys : List.of()));
		}
		final PairPlan rootPlan = plans.get(rootPair);

		final Map<RowTuple, TreeData> sourceTrees = readSourceTrees(rootPair, rootPlan, plans);
		final Map<RowTuple, TreeData> targetTrees = readTargetTrees(rootPair, rootPlan, plans);

		return compareTrees(rootPair, childPairs, plans, sourceTrees, targetTrees);
	}

	private List<String> resolveRootKeyColumns(final Table sourceRoot) {
		if (rootKeyColumns != null) {
			for (final String name : rootKeyColumns) {
				if (sourceRoot.getColumns().get(name) == null) {
					throw new IllegalArgumentException(
							"Root key column not found on source root table " + sourceRoot.getName() + ": " + name);
				}
			}
			return rootKeyColumns;
		}
		if (sourceRoot.getPrimaryKeyConstraint() == null || sourceRoot.getPrimaryKeyConstraint().getColumns().isEmpty()) {
			throw new IllegalStateException("Source root table " + sourceRoot.getName()
					+ " has no primary key; specify rootKeyColumns explicitly.");
		}
		return sourceRoot.getPrimaryKeyConstraint().getColumns().stream()
				.map(ref -> ref.getColumn() == null ? ref.getName() : ref.getColumn().getName()).toList();
	}

	private PairPlan buildPlan(final TablePair pair, final List<String> rootSourceKeyNames) {
		final Table src = pair.source();
		final Table tgt = pair.target();
		final JdbcTreeDataColumnMapping rules = columnRules.get(src, tgt);
		final JdbcTreeDataColumnMapping mapping = rules == null ? JdbcTreeDataColumnMapping.builder().build() : rules;

		for (final String name : java.util.stream.Stream
				.of(mapping.getNames().keySet(), mapping.getConversions().keySet(), mapping.getExcluded())
				.flatMap(java.util.Collection::stream).toList()) {
			if (src.getColumns().get(name) == null) {
				throw new IllegalArgumentException(
						"Verification mapping source column is missing: " + src.getName() + "." + name);
			}
		}

		final List<Column> projectedSourceColumns = new ArrayList<>();
		final List<Column> projectedTargetColumns = new ArrayList<>();
		final Set<String> seenTargets = new LinkedHashSet<>();
		for (int i = 0; i < src.getColumns().size(); i++) {
			final Column sourceColumn = src.getColumns().get(i);
			if (mapping.getExcluded().contains(sourceColumn.getName())) {
				continue;
			}
			final String targetName = mapping.getNames().get(sourceColumn.getName());
			final Column targetColumn = tgt.getColumns().get(targetName == null ? sourceColumn.getName() : targetName);
			if (targetColumn == null) {
				if (targetName != null || mapping.getConversions().containsKey(sourceColumn.getName())) {
					throw new IllegalArgumentException("Verification mapping target column is missing: " + tgt.getName()
							+ "." + (targetName == null ? sourceColumn.getName() : targetName));
				}
				continue;
			}
			if (copyColumnPredicate.test(sourceColumn, targetColumn)) {
				if (!seenTargets.add(targetColumn.getName())) {
					throw new IllegalArgumentException(
							"Two source columns map to " + tgt.getName() + "." + targetColumn.getName());
				}
				projectedSourceColumns.add(sourceColumn);
				projectedTargetColumns.add(targetColumn);
			}
		}

		final BulkMigrationColumnConversions conversions;
		if (mapping.getConversions().isEmpty()) {
			conversions = null;
		} else {
			final Table logical = src.clone();
			for (int i = 0; i < projectedSourceColumns.size(); i++) {
				final String sourceName = projectedSourceColumns.get(i).getName();
				if (!mapping.getConversions().containsKey(sourceName)) {
					continue;
				}
				final Column targetColumn = projectedTargetColumns.get(i);
				final Column projected = logical.getColumns().get(sourceName);
				projected.setDataType(targetColumn.getDataType());
				SchemaProperties.DATA_TYPE_NAME.setValue(projected, null);
				projected.setLength(targetColumn.getLength());
				projected.setScale(targetColumn.getScale());
			}
			conversions = BulkMigrationColumnConversions.of(src, logical, mapping.getConversions());
		}

		// Resolve root key columns (both source and corresponding target column).
		final List<Column> keySourceColumns = new ArrayList<>();
		final List<Column> keyTargetColumns = new ArrayList<>();
		final Set<String> keyTargetUpper = new LinkedHashSet<>();
		for (final String keySourceName : rootSourceKeyNames) {
			final Column srcCol = src.getColumns().get(keySourceName);
			final String mappedTargetName = mapping.getNames().get(srcCol.getName());
			final Column tgtCol = tgt.getColumns().get(mappedTargetName == null ? srcCol.getName() : mappedTargetName);
			if (tgtCol == null) {
				throw new IllegalArgumentException("Root key column " + src.getName() + "." + srcCol.getName()
						+ " has no corresponding column on target root table " + tgt.getName() + ".");
			}
			keySourceColumns.add(srcCol);
			keyTargetColumns.add(tgtCol);
			keyTargetUpper.add(tgtCol.getName().toUpperCase(Locale.ROOT));
		}

		// Determine excluded target columns for comparison.
		final Set<String> autoExcluded = new LinkedHashSet<>(
				excludedTargetColumns.getOrDefault(tgt, Collections.emptySet()));
		if (excludeGeneratedAndForeignKeyColumns) {
			for (final Column col : tgt.getColumns()) {
				if (col.isIdentity() && !keyTargetUpper.contains(col.getName().toUpperCase(Locale.ROOT))) {
					autoExcluded.add(col.getName().toUpperCase(Locale.ROOT));
				}
			}
			for (final var constraint : tgt.getConstraints()) {
				if (constraint instanceof ForeignKeyConstraint fk) {
					for (final var fkCol : fk.getColumns()) {
						final String fkName = fkCol.getName().toUpperCase(Locale.ROOT);
						if (!keyTargetUpper.contains(fkName)) {
							autoExcluded.add(fkName);
						}
					}
				}
			}
		}

		final List<Column> comparedSourceColumns = new ArrayList<>();
		final List<Column> comparedTargetColumns = new ArrayList<>();
		for (int i = 0; i < projectedTargetColumns.size(); i++) {
			final Column tgtCol = projectedTargetColumns.get(i);
			if (autoExcluded.contains(tgtCol.getName().toUpperCase(Locale.ROOT))) {
				continue;
			}
			comparedSourceColumns.add(projectedSourceColumns.get(i));
			comparedTargetColumns.add(tgtCol);
		}

		return new PairPlan(pair, conversions, keySourceColumns, keyTargetColumns, comparedSourceColumns,
				comparedTargetColumns);
	}

	private Map<RowTuple, TreeData> readSourceTrees(final TablePair rootPair, final PairPlan rootPlan,
			final Map<TablePair, PairPlan> plans) throws SQLException {
		final Map<Table, PairPlan> bySourceTable = new IdentityHashMap<>();
		plans.forEach((pair, plan) -> bySourceTable.put(pair.source(), plan));

		final Map<RowTuple, TreeData> trees = new LinkedHashMap<>();
		final Map<Row, RowTuple> rootRowToKey = new IdentityHashMap<>();
		source.execute(session -> session.readAll((table, rowNo, row) -> {
			final PairPlan plan = bySourceTable.get(table);
			if (plan == null) {
				return;
			}
			if (table == rootPair.source()) {
				final RowTuple key = plan.extractSourceKey(row);
				rootRowToKey.put(row, key);
				final TreeData tree = trees.computeIfAbsent(key, k -> new TreeData(key));
				tree.rootOccurrences++;
				if (tree.rootValues == null) {
					tree.rootValues = plan.extractSourceValues(row);
				}
			} else {
				final Row rootRow = rootOf(row);
				final RowTuple key = rootRowToKey.get(rootRow);
				if (key != null) {
					final TreeData tree = trees.get(key);
					if (tree != null) {
						tree.childRows.computeIfAbsent(plan.pair(), k -> new ArrayList<>())
								.add(plan.extractSourceValues(row));
					}
				}
			}
		}));
		return trees;
	}

	private Map<RowTuple, TreeData> readTargetTrees(final TablePair rootPair, final PairPlan rootPlan,
			final Map<TablePair, PairPlan> plans) throws SQLException {
		final Map<Table, PairPlan> byTargetTable = new IdentityHashMap<>();
		plans.forEach((pair, plan) -> byTargetTable.put(pair.target(), plan));

		final Map<RowTuple, TreeData> trees = new LinkedHashMap<>();
		final Map<Row, RowTuple> rootRowToKey = new IdentityHashMap<>();
		target.execute(session -> session.readAll((table, rowNo, row) -> {
			final PairPlan plan = byTargetTable.get(table);
			if (plan == null) {
				return;
			}
			if (table == rootPair.target()) {
				final RowTuple key = plan.extractTargetKey(row);
				rootRowToKey.put(row, key);
				final TreeData tree = trees.computeIfAbsent(key, k -> new TreeData(key));
				tree.rootOccurrences++;
				if (tree.rootValues == null) {
					tree.rootValues = plan.extractTargetValues(row);
				}
			} else {
				final Row rootRow = rootOf(row);
				final RowTuple key = rootRowToKey.get(rootRow);
				if (key != null) {
					final TreeData tree = trees.get(key);
					if (tree != null) {
						tree.childRows.computeIfAbsent(plan.pair(), k -> new ArrayList<>())
								.add(plan.extractTargetValues(row));
					}
				}
			}
		}));
		return trees;
	}

	private JdbcTreeDataValueVerificationResult compareTrees(final TablePair rootPair, final List<TablePair> childPairs,
			final Map<TablePair, PairPlan> plans, final Map<RowTuple, TreeData> sourceTrees,
			final Map<RowTuple, TreeData> targetTrees) {
		final List<Mismatch> mismatches = new ArrayList<>();
		final long[] totalMismatches = new long[1];
		final Map<TablePair, long[]> stats = new LinkedHashMap<>();
		for (final TablePair pair : pairs) {
			stats.put(pair, new long[3]); // [sourceRows, targetRows, mismatches]
		}

		final Set<RowTuple> allKeys = new LinkedHashSet<>(sourceTrees.keySet());
		allKeys.addAll(targetTrees.keySet());

		final PairPlan rootPlan = plans.get(rootPair);
		final long[] rootStats = stats.get(rootPair);

		for (final RowTuple key : allKeys) {
			final TreeData src = sourceTrees.get(key);
			final TreeData tgt = targetTrees.get(key);
			final String keyText = key.display();

			if (src != null) {
				rootStats[0] += src.rootOccurrences;
				if (src.rootOccurrences > 1) {
					recordMismatch(mismatches, totalMismatches, rootStats,
							new Mismatch(MismatchKind.DUPLICATE_SOURCE_ROOT_KEY, keyText, rootPair.source().getName(),
									null, 1, src.rootOccurrences,
									"Source root key appeared " + src.rootOccurrences + " times"));
				}
			}
			if (tgt != null) {
				rootStats[1] += tgt.rootOccurrences;
				if (tgt.rootOccurrences > 1) {
					recordMismatch(mismatches, totalMismatches, rootStats,
							new Mismatch(MismatchKind.DUPLICATE_TARGET_ROOT_KEY, keyText, rootPair.target().getName(),
									null, 1, tgt.rootOccurrences,
									"Target root key appeared " + tgt.rootOccurrences + " times"));
				}
			}
			if (src != null && tgt == null) {
				recordMismatch(mismatches, totalMismatches, rootStats,
						new Mismatch(MismatchKind.MISSING_IN_TARGET, keyText, rootPair.target().getName(), null,
								keyText, null, "Root row present in source but missing in target"));
				countChildRows(src, stats, 0);
				continue;
			}
			if (src == null && tgt != null) {
				recordMismatch(mismatches, totalMismatches, rootStats,
						new Mismatch(MismatchKind.EXTRA_IN_TARGET, keyText, rootPair.target().getName(), null, null,
								keyText, "Root row present in target but missing in source"));
				countChildRows(tgt, stats, 1);
				continue;
			}

			// Compare root row values column by column.
			for (int i = 0; i < rootPlan.comparedTargetColumns().size(); i++) {
				final NormalizedValue expected = src.rootValues.values().get(i);
				final NormalizedValue actual = tgt.rootValues.values().get(i);
				if (!Objects.equals(expected, actual)) {
					final String colName = rootPlan.comparedTargetColumns().get(i).getName();
					recordMismatch(mismatches, totalMismatches, rootStats,
							new Mismatch(MismatchKind.VALUE_MISMATCH, keyText, rootPair.target().getName(), colName,
									expected.raw(), actual.raw(),
									"expected=" + expected.raw() + ", actual=" + actual.raw()));
				}
			}

			// Compare each child table as a multiset per root.
			for (final TablePair childPair : childPairs) {
				final long[] childStats = stats.get(childPair);
				final List<RowTuple> srcChildren = src.childRows.getOrDefault(childPair, List.of());
				final List<RowTuple> tgtChildren = tgt.childRows.getOrDefault(childPair, List.of());
				childStats[0] += srcChildren.size();
				childStats[1] += tgtChildren.size();

				final Map<RowTuple, Integer> srcBag = multiset(srcChildren);
				final Map<RowTuple, Integer> tgtBag = multiset(tgtChildren);

				for (final Map.Entry<RowTuple, Integer> entry : srcBag.entrySet()) {
					final int expectedCount = entry.getValue();
					final int actualCount = tgtBag.getOrDefault(entry.getKey(), 0);
					if (expectedCount > actualCount) {
						final int diff = expectedCount - actualCount;
						recordMismatch(mismatches, totalMismatches, childStats,
								new Mismatch(MismatchKind.CHILD_ROW_MISSING_IN_TARGET, keyText,
										childPair.target().getName(), null, entry.getKey().display(), null,
										"Missing " + diff + " matching child row(s): " + entry.getKey().display()));
					}
				}
				for (final Map.Entry<RowTuple, Integer> entry : tgtBag.entrySet()) {
					final int actualCount = entry.getValue();
					final int expectedCount = srcBag.getOrDefault(entry.getKey(), 0);
					if (actualCount > expectedCount) {
						final int diff = actualCount - expectedCount;
						recordMismatch(mismatches, totalMismatches, childStats,
								new Mismatch(MismatchKind.CHILD_ROW_EXTRA_IN_TARGET, keyText,
										childPair.target().getName(), null, null, entry.getKey().display(),
										"Extra " + diff + " unexpected child row(s): " + entry.getKey().display()));
					}
				}
			}
		}

		final List<TableResult> tableResults = new ArrayList<>(pairs.size());
		for (final TablePair pair : pairs) {
			final long[] s = stats.get(pair);
			tableResults.add(new TableResult(JdbcTreeDataExecutionTracker.identity(pair.source()),
					JdbcTreeDataExecutionTracker.identity(pair.target()), s[0], s[1], s[2]));
		}
		return new JdbcTreeDataValueVerificationResult(tableResults, mismatches, totalMismatches[0]);
	}

	private void countChildRows(final TreeData tree, final Map<TablePair, long[]> stats, final int index) {
		tree.childRows.forEach((pair, rows) -> {
			final long[] s = stats.get(pair);
			if (s != null) {
				s[index] += rows.size();
			}
		});
	}

	private void recordMismatch(final List<Mismatch> mismatches, final long[] totalMismatches, final long[] tableStats,
			final Mismatch mismatch) {
		totalMismatches[0]++;
		tableStats[2]++;
		if (mismatches.size() < maxMismatches) {
			mismatches.add(mismatch);
		}
	}

	private static Map<RowTuple, Integer> multiset(final List<RowTuple> rows) {
		final Map<RowTuple, Integer> bag = new LinkedHashMap<>();
		for (final RowTuple row : rows) {
			bag.merge(row, 1, Integer::sum);
		}
		return bag;
	}

	private static Row rootOf(Row row) {
		while (row.getParentRow() != null) {
			row = row.getParentRow();
		}
		return row;
	}

	@Override
	public void close() throws SQLException {
		SQLException exception = null;
		try {
			source.close();
		} catch (final SQLException e) {
			exception = e;
		}
		try {
			target.close();
		} catch (final SQLException e) {
			if (exception == null) {
				exception = e;
			} else {
				exception.addSuppressed(e);
			}
		}
		if (exception != null) {
			throw exception;
		}
	}

	private record TablePair(Table source, Table target) {
	}

	private static final class TreeData {
		final RowTuple key;
		int rootOccurrences;
		RowTuple rootValues;
		final Map<TablePair, List<RowTuple>> childRows = new LinkedHashMap<>();

		TreeData(final RowTuple key) {
			this.key = key;
		}
	}

	private record PairPlan(TablePair pair, BulkMigrationColumnConversions conversions, List<Column> keySourceColumns,
			List<Column> keyTargetColumns, List<Column> comparedSourceColumns, List<Column> comparedTargetColumns) {

		RowTuple extractSourceKey(final Row row) {
			final Row effective = conversions == null ? row : conversions.apply(row);
			final List<NormalizedValue> values = new ArrayList<>(keySourceColumns.size());
			for (int i = 0; i < keySourceColumns.size(); i++) {
				final Object raw = effective.get(keySourceColumns.get(i).getName());
				values.add(NormalizedValue.of(raw, keyTargetColumns.get(i)));
			}
			return new RowTuple(values);
		}

		RowTuple extractTargetKey(final Row row) {
			final List<NormalizedValue> values = new ArrayList<>(keyTargetColumns.size());
			for (final Column col : keyTargetColumns) {
				values.add(NormalizedValue.of(row.get(col), col));
			}
			return new RowTuple(values);
		}

		RowTuple extractSourceValues(final Row row) {
			final Row effective = conversions == null ? row : conversions.apply(row);
			final List<NormalizedValue> values = new ArrayList<>(comparedSourceColumns.size());
			for (int i = 0; i < comparedSourceColumns.size(); i++) {
				final Object raw = effective.get(comparedSourceColumns.get(i).getName());
				values.add(NormalizedValue.of(raw, comparedTargetColumns.get(i)));
			}
			return new RowTuple(values);
		}

		RowTuple extractTargetValues(final Row row) {
			final List<NormalizedValue> values = new ArrayList<>(comparedTargetColumns.size());
			for (final Column col : comparedTargetColumns) {
				values.add(NormalizedValue.of(row.get(col), col));
			}
			return new RowTuple(values);
		}
	}

	private record RowTuple(List<NormalizedValue> values) {
		String display() {
			if (values.size() == 1) {
				return String.valueOf(values.get(0).raw());
			}
			return values.stream().map(v -> String.valueOf(v.raw())).toList().toString();
		}
	}

	/**
	 * Normalizes values according to the target column type so cross-database
	 * differences (DECIMAL scale, CHAR padding, Timestamp precision, byte arrays)
	 * compare consistently.
	 */
	private static final class NormalizedValue {
		private final Object key;
		private final Object raw;

		private NormalizedValue(final Object key, final Object raw) {
			this.key = key;
			this.raw = raw;
		}

		Object raw() {
			return raw;
		}

		static NormalizedValue of(final Object value, final Column targetColumn) {
			if (value == null) {
				return new NormalizedValue(null, null);
			}
			final DataType dataType = targetColumn == null ? null : targetColumn.getDataType();
			Object converted = value;
			if (dataType != null && dataType.getDefaultClass() != null) {
				try {
					converted = SqlappConfig.getDefault().getConverters().convertObject(value, dataType.getDefaultClass());
				} catch (final RuntimeException ignored) {
					converted = value;
				}
			}
			if (converted == null) {
				return new NormalizedValue(null, null);
			}
			if (converted instanceof byte[] bytes) {
				return new NormalizedValue(new ByteArrayKey(bytes), bytes);
			}
			if (converted instanceof BigDecimal bd) {
				return new NormalizedValue(normalizeDecimal(bd), bd);
			}
			if (converted instanceof Number num && dataType != null && dataType.isNumeric()) {
				final BigDecimal bd = num instanceof BigDecimal b ? b : new BigDecimal(num.toString());
				return new NormalizedValue(normalizeDecimal(bd), converted);
			}
			if (converted instanceof String str) {
				if (dataType == DataType.CHAR || dataType == DataType.NCHAR) {
					final String trimmed = trimRight(str);
					return new NormalizedValue(trimmed, trimmed);
				}
				return new NormalizedValue(str, str);
			}
			if (converted instanceof Timestamp ts) {
				final LocalDateTime ldt = truncateToScale(ts.toLocalDateTime(), targetColumn);
				return new NormalizedValue(ldt, ldt);
			}
			if (converted instanceof LocalDateTime ldt) {
				final LocalDateTime truncated = truncateToScale(ldt, targetColumn);
				return new NormalizedValue(truncated, truncated);
			}
			if (converted instanceof OffsetDateTime odt) {
				final OffsetDateTime truncated = truncateToScale(odt, targetColumn);
				return new NormalizedValue(truncated.toInstant(), truncated);
			}
			if (converted instanceof Time time) {
				final LocalTime lt = truncateToScale(time.toLocalTime(), targetColumn);
				return new NormalizedValue(lt, lt);
			}
			if (converted instanceof LocalTime lt) {
				final LocalTime truncated = truncateToScale(lt, targetColumn);
				return new NormalizedValue(truncated, truncated);
			}
			if (converted instanceof OffsetTime ot) {
				final OffsetTime truncated = truncateToScale(ot, targetColumn);
				return new NormalizedValue(truncated, truncated);
			}
			if (converted instanceof java.sql.Date d) {
				final LocalDate ld = d.toLocalDate();
				return new NormalizedValue(ld, ld);
			}
			return new NormalizedValue(converted, converted);
		}

		private static BigDecimal normalizeDecimal(final BigDecimal value) {
			final BigDecimal stripped = value.stripTrailingZeros();
			return stripped.compareTo(BigDecimal.ZERO) == 0 ? BigDecimal.ZERO : stripped;
		}

		private static String trimRight(final String value) {
			int end = value.length();
			while (end > 0 && value.charAt(end - 1) == ' ') {
				end--;
			}
			return end == value.length() ? value : value.substring(0, end);
		}

		private static LocalDateTime truncateToScale(final LocalDateTime value, final Column column) {
			final Integer scale = column == null ? null : column.getScale();
			if (scale == null || scale >= 9) {
				return value;
			}
			if (scale <= 0) {
				return value.truncatedTo(ChronoUnit.SECONDS);
			}
			final int factor = (int) Math.pow(10, 9 - scale);
			return value.withNano((value.getNano() / factor) * factor);
		}

		private static OffsetDateTime truncateToScale(final OffsetDateTime value, final Column column) {
			final Integer scale = column == null ? null : column.getScale();
			if (scale == null || scale >= 9) {
				return value;
			}
			if (scale <= 0) {
				return value.truncatedTo(ChronoUnit.SECONDS);
			}
			final int factor = (int) Math.pow(10, 9 - scale);
			return value.withNano((value.getNano() / factor) * factor);
		}

		private static LocalTime truncateToScale(final LocalTime value, final Column column) {
			final Integer scale = column == null ? null : column.getScale();
			if (scale == null || scale >= 9) {
				return value;
			}
			if (scale <= 0) {
				return value.truncatedTo(ChronoUnit.SECONDS);
			}
			final int factor = (int) Math.pow(10, 9 - scale);
			return value.withNano((value.getNano() / factor) * factor);
		}

		private static OffsetTime truncateToScale(final OffsetTime value, final Column column) {
			final Integer scale = column == null ? null : column.getScale();
			if (scale == null || scale >= 9) {
				return value;
			}
			if (scale <= 0) {
				return value.truncatedTo(ChronoUnit.SECONDS);
			}
			final int factor = (int) Math.pow(10, 9 - scale);
			return value.withNano((value.getNano() / factor) * factor);
		}

		@Override
		public boolean equals(final Object obj) {
			if (this == obj) {
				return true;
			}
			if (!(obj instanceof NormalizedValue other)) {
				return false;
			}
			return Objects.equals(this.key, other.key);
		}

		@Override
		public int hashCode() {
			return Objects.hashCode(this.key);
		}

		private record ByteArrayKey(byte[] bytes) {
			@Override
			public boolean equals(final Object obj) {
				return obj instanceof ByteArrayKey other && Arrays.equals(bytes, other.bytes);
			}

			@Override
			public int hashCode() {
				return Arrays.hashCode(bytes);
			}
		}
	}
}
