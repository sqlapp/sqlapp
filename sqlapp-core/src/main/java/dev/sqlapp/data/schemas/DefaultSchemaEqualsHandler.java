/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.schemas;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import dev.sqlapp.util.CommonUtils;

/**
 * スキーマ比較用のデフォルトのハンドラー
 * 
 * @author 竜夫
 *
 */
public class DefaultSchemaEqualsHandler extends ExcludeFilterEqualsHandler {

	private static final Logger logger = LogManager.getLogger(DefaultSchemaEqualsHandler.class);

	private static final String POSTGRES_PARTITION_BY_SPECIFIC = "postgres.partitionBy";

	private static final String FILE_GROUP_NAME_SPECIFIC = "FILE_GROUP_NAME";

	/**
	 * Next sequence/identity values. They advance with every insert, so comparing
	 * them by default would report a difference between any two live databases.
	 */
	private static final java.util.Set<String> SEQUENCE_VALUE_PROPERTIES = java.util.Set
			.of(SchemaProperties.NEXT_VALUE.getLabel(), SchemaProperties.IDENTITY_NEXT_VALUE.getLabel());

	/** Whether next sequence/identity values are compared. */
	private boolean compareSequenceValues = false;

	/**
	 * Whether the partitions of a partitioned table that exists on both sides take
	 * part in the comparison.
	 */
	private boolean comparePartitions = false;

	/**
	 * Whether partition changes that SQL cannot be generated for are left out with
	 * a warning instead of stopping the SQL generation.
	 */
	private boolean skipPartitionChanges = false;

	/**
	 * Whether omitting {@link Partitioning} on the target removes DB-side
	 * partitioning. Defaults to false: DB-side partitioning and its supporting
	 * objects are preserved as no-diff when omitted on the target.
	 */
	private boolean removePartitioning = false;

	public DefaultSchemaEqualsHandler() {
		super(SchemaProperties.CREATED_AT.getLabel(), SchemaProperties.LAST_ALTERED_AT.getLabel(),
				SchemaProperties.STATISTICS.getLabel(), SchemaProperties.DISPLAY_NAME.getLabel(),
				SchemaProperties.DISPLAY_REMARKS.getLabel(), SchemaProperties.VIRTUAL.getLabel(),
				SchemaProperties.OCTET_LENGTH.getLabel(), SchemaObjectProperties.ROWS.getLabel());
	}

	/**
	 * @return true when {@code nextValue} and {@code identityNextValue} take part
	 *         in the comparison. Defaults to false.
	 */
	public boolean isCompareSequenceValues() {
		return compareSequenceValues;
	}

	/**
	 * Includes the next sequence/identity values in the comparison, for example to
	 * verify a migration or to generate RESTART statements.
	 *
	 * @param compareSequenceValues true to compare next values
	 */
	public DefaultSchemaEqualsHandler setCompareSequenceValues(final boolean compareSequenceValues) {
		this.compareSequenceValues = compareSequenceValues;
		return this;
	}

	/**
	 * @return true when the partitions of partitioned tables take part in the
	 *         comparison. Defaults to false.
	 */
	public boolean isComparePartitions() {
		return comparePartitions;
	}

	/**
	 * Includes the partitions of partitioned tables in the comparison, so that a
	 * schema difference adds, changes and drops them. By default they are left out:
	 * partitions are maintained with a partition policy
	 * ({@code planPartitionMaintenance} and {@code applyPartitionMaintenance}), and
	 * a difference against a fixed schema would otherwise drop the partitions that
	 * the maintenance created, with their rows.
	 * <p>
	 * Left out are, for a partitioned table on both sides, its partitions as tables
	 * (PostgreSQL {@code PARTITION OF}), at every level, and the {@link Partition} and
	 * {@link SubPartition} elements of its {@link Partitioning}. A new partitioned
	 * table is still created with its partitions, and the partition key of a table
	 * is still compared.
	 * </p>
	 *
	 * @param comparePartitions true to compare partitions
	 * @return this
	 */
	public DefaultSchemaEqualsHandler setComparePartitions(final boolean comparePartitions) {
		this.comparePartitions = comparePartitions;
		return this;
	}

	/**
	 * @param difference a difference
	 * @return true when the difference was computed with a
	 *         {@link DefaultSchemaEqualsHandler} that compares partitions, or with
	 *         another equals handler
	 */
	public static boolean isComparePartitions(final DbObjectDifference difference) {
		return difference == null || !(difference.getUsedEqualsHandler() instanceof DefaultSchemaEqualsHandler handler)
				|| handler.isComparePartitions();
	}

	@Override
	protected boolean excludes(final DbObjectCollection<?> originals, final DbObjectCollection<?> targets,
			final Object original, final Object target) {
		if (!removePartitioning && target == null) {
			if (original instanceof PartitionScheme scheme && originals instanceof PartitionSchemeCollection origSchemes
					&& targets instanceof PartitionSchemeCollection targetSchemes) {
				return isPartitionSchemePreserved(origSchemes.getParent(), targetSchemes.getParent(), scheme);
			}
			if (original instanceof PartitionFunction function
					&& originals instanceof PartitionFunctionCollection origFuncs
					&& targets instanceof PartitionFunctionCollection targetFuncs) {
				return isPartitionFunctionPreserved(origFuncs.getParent(), targetFuncs.getParent(), function);
			}
		}
		if (comparePartitions) {
			return false;
		}
		if (original instanceof AbstractPartition || target instanceof AbstractPartition) {
			// a partition element of a partitioning that exists on both sides
			return originals != null && targets != null;
		}
		final Table before = original instanceof Table table ? table : null;
		final Table after = target instanceof Table table ? table : null;
		if (before == null && after == null) {
			return false;
		}
		final PartitionParent beforeParent = before != null ? before.getPartitionParent() : null;
		final PartitionParent afterParent = after != null ? after.getPartitionParent() : null;
		if (isEmpty(beforeParent) && isEmpty(afterParent)) {
			return false;
		}
		// a partition as a table: left out while its partitioned table is on both
		// sides; with a new or dropped partitioned table it goes with that table
		final boolean fromBefore = !isEmpty(beforeParent);
		return hasCommonAncestor(originals, targets, fromBefore ? originals : targets,
				fromBefore ? beforeParent : afterParent);
	}

	/**
	 * Follows the partition parents upwards. A partition of a partition has a
	 * parent that is itself left out and is on one side only, so the direct parent
	 * alone does not tell that its partitioned table is on both sides.
	 *
	 * @param side the tables that the partition belongs to
	 * @return true when a table above the partition is on both sides
	 */
	private static boolean hasCommonAncestor(final DbObjectCollection<?> originals,
			final DbObjectCollection<?> targets, final DbObjectCollection<?> side, PartitionParent parent) {
		final java.util.Set<Table> visited = java.util.Collections
				.newSetFromMap(new java.util.IdentityHashMap<>());
		while (!isEmpty(parent)) {
			if (findTable(originals, parent) != null && findTable(targets, parent) != null) {
				return true;
			}
			final Table table = findTable(side, parent);
			if (table == null || !visited.add(table)) {
				return false;
			}
			parent = table.getPartitionParent();
		}
		return false;
	}

	private static boolean isEmpty(final PartitionParent parent) {
		return parent == null || parent.getTableName() == null;
	}

	/**
	 * @return the partitioned table of {@code parent} in the schema of
	 *         {@code tables} or in another schema of its catalog, or {@code null}
	 */
	private static Table findTable(final DbObjectCollection<?> tables, final PartitionParent parent) {
		if (!(tables instanceof TableCollection collection)) {
			return null;
		}
		final Schema schema = collection.getParent();
		final String schemaName = parent.getSchemaName();
		if (schema == null || schemaName == null || schemaName.equalsIgnoreCase(schema.getName())) {
			final Table table = collection.get(parent.getTableName());
			if (table != null || schema == null || schemaName == null) {
				return table;
			}
		}
		final Catalog catalog = schema.getCatalog();
		if (catalog == null) {
			return null;
		}
		final Schema other = catalog.getSchemas().get(schemaName);
		return other == null ? null : other.getTables().get(parent.getTableName());
	}

	/**
	 * @return true when partition changes that SQL cannot be generated for, such as
	 *         a changed partition bound, are left out with a warning. Defaults to
	 *         false: the SQL generation stops with an
	 *         {@link IllegalArgumentException} that lists the changes.
	 */
	public boolean isSkipPartitionChanges() {
		return skipPartitionChanges;
	}

	/**
	 * Leaves out partition changes that SQL cannot be generated for, such as a
	 * changed bound or parent of a partition, or a changed partition key of a
	 * partitioned table. The differences still appear in the comparison; the
	 * dialect writes a warning ({@code SqlType.COMMENT}) for each of them instead
	 * of stopping the SQL generation.
	 *
	 * @param skipPartitionChanges true to leave the changes out with a warning
	 * @return this
	 */
	public DefaultSchemaEqualsHandler setSkipPartitionChanges(final boolean skipPartitionChanges) {
		this.skipPartitionChanges = skipPartitionChanges;
		return this;
	}

	/**
	 * @param difference a difference
	 * @return true when the difference was computed with a
	 *         {@link DefaultSchemaEqualsHandler} that skips partition changes
	 */
	public static boolean isSkipPartitionChanges(final DbObjectDifference difference) {
		return difference != null && difference.getUsedEqualsHandler() instanceof DefaultSchemaEqualsHandler handler
				&& handler.isSkipPartitionChanges();
	}

	/**
	 * @return true when omitting {@link Partitioning} on the target removes
	 *         DB-side partitioning instead of preserving it. Defaults to false.
	 */
	public boolean isRemovePartitioning() {
		return removePartitioning;
	}

	/**
	 * Controls whether omitting {@link Partitioning} on the target removes DB-side
	 * partitioning. By default ({@code false}), when the database table is
	 * partitioned and the target table omits {@link Partitioning}, the schema diff
	 * treats the table partitioning, its aligned index/constraint placement, and
	 * referenced {@link PartitionScheme}/{@link PartitionFunction} objects as
	 * unchanged. Set to {@code true} to explicitly remove partitioning.
	 *
	 * @param removePartitioning true to remove DB-side partitioning when omitted on
	 *                           the target
	 * @return this
	 */
	public DefaultSchemaEqualsHandler setRemovePartitioning(final boolean removePartitioning) {
		this.removePartitioning = removePartitioning;
		return this;
	}

	/**
	 * @param difference a difference
	 * @return true when the difference was computed with a
	 *         {@link DefaultSchemaEqualsHandler} that removes omitted partitioning,
	 *         or with another equals handler
	 */
	public static boolean isRemovePartitioning(final DbObjectDifference difference) {
		return difference == null || !(difference.getUsedEqualsHandler() instanceof DefaultSchemaEqualsHandler handler)
				|| handler.isRemovePartitioning();
	}

	@Override
	public boolean valueEquals(final String propertyName, final Object object1, final Object object2,
			final Object value1, final Object value2, final java.util.function.BooleanSupplier p) {
		if (!compareSequenceValues && SEQUENCE_VALUE_PROPERTIES.contains(propertyName)) {
			return true;
		}
		if (!comparePartitions && object1 instanceof Partitioning before && object2 instanceof Partitioning after) {
			if (SchemaObjectProperties.PARTITIONS.getLabel().equals(propertyName)) {
				return true;
			}
			// the number of listed partitions; a number set alone (HASH) is compared
			if (SchemaProperties.PARTITION_SIZE.getLabel().equals(propertyName) && !before.getPartitions().isEmpty()
					&& !after.getPartitions().isEmpty()) {
				return true;
			}
		}
		if (!removePartitioning) {
			if (object1 instanceof Table before && object2 instanceof Table after) {
				if (SchemaObjectProperties.PARTITIONING.getLabel().equals(propertyName)
						&& value1 instanceof Partitioning && value2 == null) {
					if (logger.isInfoEnabled()) {
						logger.info("Preserving DB-side partitioning on table {} because target omits partitioning"
								+ " (set removePartitioning=true to remove)", qualifiedTableName(before));
					}
					return true;
				}
				if (isPreservedPartitionedTable(before, after)) {
					if (SchemaProperties.TABLE_SPACE_NAME.getLabel().equals(propertyName)) {
						return true;
					}
					if (SchemaProperties.SPECIFICS.getLabel().equals(propertyName) && value1 instanceof DbInfo info1
							&& value2 instanceof DbInfo info2
							&& CommonUtils.isEmpty(info2.get(POSTGRES_PARTITION_BY_SPECIFIC))) {
						return specificsEqualIgnoring(info1, info2, POSTGRES_PARTITION_BY_SPECIFIC);
					}
				}
			} else if (object1 instanceof Index before && object2 instanceof Index after) {
				if (SchemaObjectProperties.PARTITIONING.getLabel().equals(propertyName)
						&& value1 instanceof Partitioning && value2 == null) {
					return true;
				}
				final Table beforeTable = before.getAncestor(Table.class);
				final Table afterTable = after.getAncestor(Table.class);
				if (after.getPartitioning() == null
						&& (before.getPartitioning() != null || isPreservedPartitionedTable(beforeTable, afterTable))) {
					if (SchemaProperties.TABLE_SPACE_NAME.getLabel().equals(propertyName)) {
						return true;
					}
					if (SchemaProperties.SPECIFICS.getLabel().equals(propertyName) && value1 instanceof DbInfo info1
							&& value2 instanceof DbInfo info2 && (before.getPartitioning() != null
									|| matchesOrEmptyPartitionScheme(info1, beforeTable))) {
						return specificsEqualIgnoring(info1, info2, FILE_GROUP_NAME_SPECIFIC);
					}
				}
			} else if (object1 instanceof UniqueConstraint before && object2 instanceof UniqueConstraint after) {
				final Table beforeTable = before.getAncestor(Table.class);
				final Table afterTable = after.getAncestor(Table.class);
				if (SchemaProperties.SPECIFICS.getLabel().equals(propertyName) && value1 instanceof DbInfo info1
						&& value2 instanceof DbInfo info2 && isPreservedPartitionedTable(beforeTable, afterTable)
						&& matchesOrEmptyPartitionScheme(info1, beforeTable)) {
					return specificsEqualIgnoring(info1, info2, FILE_GROUP_NAME_SPECIFIC);
				}
			}
		}
		return super.valueEquals(propertyName, object1, object2, value1, value2, p);
	}

	private boolean isPreservedPartitionedTable(final Table before, final Table after) {
		return !removePartitioning && before != null && after != null && before.getPartitioning() != null
				&& after.getPartitioning() == null;
	}

	private boolean isPartitionSchemePreserved(final Catalog origCatalog, final Catalog targetCatalog,
			final PartitionScheme scheme) {
		if (origCatalog == null || targetCatalog == null || scheme == null || CommonUtils.isEmpty(scheme.getName())) {
			return false;
		}
		final String schemeName = scheme.getName();
		for (final Schema origSchema : origCatalog.getSchemas()) {
			final Schema targetSchema = targetCatalog.getSchemas().get(origSchema.getName());
			if (targetSchema == null) {
				continue;
			}
			for (final Table origTable : origSchema.getTables()) {
				final Table targetTable = targetSchema.getTables().get(origTable.getName());
				if (targetTable == null) {
					continue;
				}
				if (isPreservedPartitionedTable(origTable, targetTable)
						&& schemeName.equalsIgnoreCase(origTable.getPartitioning().getPartitionSchemeName())) {
					return true;
				}
				for (final Index origIndex : origTable.getIndexes()) {
					final Index targetIndex = targetTable.getIndexes().get(origIndex.getName());
					if (targetIndex != null && origIndex.getPartitioning() != null
							&& targetIndex.getPartitioning() == null
							&& schemeName.equalsIgnoreCase(origIndex.getPartitioning().getPartitionSchemeName())) {
						return true;
					}
				}
			}
		}
		return false;
	}

	private boolean isPartitionFunctionPreserved(final Catalog origCatalog, final Catalog targetCatalog,
			final PartitionFunction function) {
		if (origCatalog == null || targetCatalog == null || function == null
				|| CommonUtils.isEmpty(function.getName())) {
			return false;
		}
		final String functionName = function.getName();
		for (final PartitionScheme scheme : origCatalog.getPartitionSchemes()) {
			if (functionName.equalsIgnoreCase(scheme.getPartitionFunctionName())
					&& isPartitionSchemePreserved(origCatalog, targetCatalog, scheme)) {
				return true;
			}
		}
		return false;
	}

	private static boolean matchesOrEmptyPartitionScheme(final DbInfo info1, final Table beforeTable) {
		final String fg = info1 == null ? null : info1.get(FILE_GROUP_NAME_SPECIFIC);
		if (CommonUtils.isEmpty(fg)) {
			return true;
		}
		final Partitioning partitioning = beforeTable == null ? null : beforeTable.getPartitioning();
		final String scheme = partitioning == null ? null : partitioning.getPartitionSchemeName();
		return !CommonUtils.isEmpty(scheme) && fg.equalsIgnoreCase(scheme);
	}

	private static boolean specificsEqualIgnoring(final DbInfo info1, final DbInfo info2, final String ignoredKey) {
		if (info1 == info2) {
			return true;
		}
		if (info1 == null || info2 == null) {
			final DbInfo present = info1 != null ? info1 : info2;
			return present.isEmpty() || (present.size() == 1 && present.containsKey(ignoredKey));
		}
		final DbInfo copy1 = info1.clone();
		final DbInfo copy2 = info2.clone();
		copy1.remove(ignoredKey);
		copy2.remove(ignoredKey);
		return copy1.equals(copy2);
	}

	private static String qualifiedTableName(final Table table) {
		return CommonUtils.isEmpty(table.getSchemaName()) ? table.getName()
				: table.getSchemaName() + "." + table.getName();
	}

	@Override
	public DefaultSchemaEqualsHandler setRenameDetection(final RenameDetection renameDetection) {
		super.setRenameDetection(renameDetection);
		return this;
	}

	@Override
	public DefaultSchemaEqualsHandler setColumnRenameDeclarations(
			final ColumnRenameDeclarations columnRenameDeclarations) {
		super.setColumnRenameDeclarations(columnRenameDeclarations);
		return this;
	}

	@Override
	public DefaultSchemaEqualsHandler clone() {
		return (DefaultSchemaEqualsHandler) super.clone();
	}

}
