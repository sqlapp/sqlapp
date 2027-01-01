/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-sqlserver.
 *
 * sqlapp-core-sqlserver is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-sqlserver is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-sqlserver.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.sqlserver.sql;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.dialect.sqlserver.metadata.SqlServer2000IndexReader;
import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractAlterTableFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Constraint;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import dev.sqlapp.data.schemas.Difference;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.IndexType;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.CommonUtils;

/**
 * SQLServer2005用alterテーブル作成
 * 
 * @author tatsuo satoh
 * 
 */
public class SqlServer2005AlterTableFactory extends AbstractAlterTableFactory<SqlServerSqlBuilder> {
	@Override
	protected void addColumnDefinitions(Map<String, Difference<?>> allDiff, Table originalTable, Table table,
			dev.sqlapp.data.schemas.DbObjectDifferenceCollection columns, List<SqlOperation> result) {
		var modified = columns.getList(dev.sqlapp.data.schemas.State.Modified);
		for (var deleted : columns.getList(dev.sqlapp.data.schemas.State.Deleted)) {
			if (modified.stream().noneMatch(change -> change.getOriginal() == deleted.getOriginal()))
				addDeleteColumn(originalTable, table, deleted, result);
		}
		var changes = columns.getList(dev.sqlapp.data.schemas.State.Added, dev.sqlapp.data.schemas.State.Modified);
		sortColumnDiff(changes);
		for (var change : changes) {
			if (change.getState() == dev.sqlapp.data.schemas.State.Added) {
				if (modified.stream().noneMatch(item -> item.getTarget() == change.getTarget()))
					addAddColumn(originalTable, table, change, result);
			} else {
				addRenameOrAlterColumn(originalTable, table, change, result);
			}
		}
	}

	/** SQL Server omits the optional COLUMN keyword in ADD column syntax. */
	@Override
	protected void addAddColumn(final Table originalTable, final Table table, final DbObjectDifference diff,
			final List<SqlOperation> result) {
		final Column column = diff.getTarget(Column.class);
		final SqlServerSqlBuilder builder = createSqlBuilder();
		builder.alter().table();
		builder.name(table, this.getOptions().isDecorateSchemaName());
		if (column.getCheckConstraint() != null)
			SqlServerConstraintSupport.addPrefix(column.getCheckConstraint(), builder);
		builder.add();
		builder.name(column);
		builder.space().definition(column, this.getTableOptions().getWithColumnRemarks().test(column));
		add(result, createOperation(builder.toString(), SqlType.ALTER, null, column));
		if (column.getCheckConstraint() != null)
			SqlServerConstraintSupport.restore(column.getCheckConstraint(), createSqlBuilder(),
					getOptions().isDecorateSchemaName(), false, result);
	}

	/** The table is renamed before its indexes change, so its new name is used. */
	@Override
	protected void addDropIndexDefinition(final Table originalTable, final Table table, final Index originalIndex,
			final Index index, final DbObjectDifference diff, final List<SqlOperation> result) {
		final SqlServerSqlBuilder builder = createSqlBuilder();
		SqlServerDropIndexFactory.appendDrop(originalIndex, table, getDialect(), getOptions().isDecorateSchemaName(),
				builder);
		add(result, createOperation(builder.toString(), SqlType.DROP, originalIndex));
	}

	/**
	 * When DB-side partitioning is preserved on a table whose target definition
	 * omits partitioning, newly added or recreated indexes that omit partitioning
	 * are placed on the DB-side partition scheme instead of the target filegroup so
	 * they remain aligned.
	 */
	@Override
	protected void addCreateIndexDefinition(final Table originalTable, final Table table, final Index originalIndex,
			final Index index, final DbObjectDifference diff, final List<SqlOperation> result) {
		if (shouldAlignWithOriginalPartitionScheme(originalTable, table, index, diff)) {
			final Table resolvedTable = table.clone();
			final int idx = table.getIndexes().indexOf(index);
			final Index resolved = idx >= 0 ? resolvedTable.getIndexes().get(idx) : index.clone();
			resolved.setPartitioning(originalTable.getPartitioning().clone());
			resolved.getSpecifics().remove(SqlServer2000IndexReader.FILE_GROUP_NAME);
			super.addCreateIndexDefinition(originalTable, resolvedTable, originalIndex, resolved, diff, result);
			return;
		}
		super.addCreateIndexDefinition(originalTable, table, originalIndex, index, diff, result);
	}

	private static boolean shouldAlignWithOriginalPartitionScheme(final Table originalTable, final Table table,
			final Index index, final DbObjectDifference diff) {
		if (DefaultSchemaEqualsHandler.isRemovePartitioning(diff) || originalTable == null || table == null
				|| index == null) {
			return false;
		}
		if (table.getPartitioning() != null || index.getPartitioning() != null) {
			return false;
		}
		if (index.getIndexType() == IndexType.Json || index.getIndexType() == IndexType.Vector) {
			return false;
		}
		final Partitioning originalPartitioning = originalTable.getPartitioning();
		return originalPartitioning != null && !CommonUtils.isEmpty(originalPartitioning.getPartitionSchemeName())
				&& !CommonUtils.isEmpty(originalPartitioning.getPartitioningColumns());
	}

	/**
	 * SQL Server moves a table to or from a partition scheme only by building its
	 * clustered index there; no ALTER TABLE statement does it. A clustered index of
	 * the target that has the placement of the table is written by the index
	 * difference. Any other change of the placement stops the generation, or is left
	 * out with a warning when
	 * {@link DefaultSchemaEqualsHandler#isSkipPartitionChanges()} is set. Boundaries
	 * belong to the partition function and are not a change of the table.
	 */
	@Override
	protected void addPartitionDefinition(Map<String, Difference<?>> allDiff, Table originalTable, Table table,
			DbObjectDifference partitioningProp, List<SqlOperation> result) {
		final Partitioning original = originalTable.getPartitioning();
		final Partitioning target = table.getPartitioning();
		if (isSamePlacement(original, target) || isPlacedByClusteredIndex(table)) {
			return;
		}
		final String change = "table " + (table.getSchemaName() == null ? "" : table.getSchemaName() + ".")
				+ table.getName() + ": " + placement(original) + " -> " + placement(target);
		if (DefaultSchemaEqualsHandler.isSkipPartitionChanges(partitioningProp)) {
			result.add(new SqlOperation("-- WARNING: not applied, " + change.replace('\r', ' ').replace('\n', ' '),
					SqlType.COMMENT, originalTable, table));
			return;
		}
		throw new IllegalArgumentException("SQL Server cannot change the partition scheme of a table with ALTER TABLE."
				+ " Give the target table a clustered index with the same placement, rebuild the table by hand,"
				+ " or set skipPartitionChanges of the equals handler to leave the change out with a warning: "
				+ change);
	}

	private static boolean isSamePlacement(final Partitioning left, final Partitioning right) {
		if (left == null || right == null) {
			return left == right;
		}
		final String leftScheme = left.getPartitionSchemeName();
		return (leftScheme == null ? right.getPartitionSchemeName() == null
				: leftScheme.equalsIgnoreCase(right.getPartitionSchemeName()))
				&& columns(left).equalsIgnoreCase(columns(right));
	}

	/**
	 * @return true when the clustered index of the table states the placement of the
	 *         table: the same partition scheme, or a filegroup for a table that is
	 *         not partitioned. Without ON, SQL Server keeps the partition scheme.
	 */
	private static boolean isPlacedByClusteredIndex(final Table table) {
		for (final Index index : table.getIndexes()) {
			if (index.getIndexType() == null || !index.getIndexType().isClusterd()) {
				continue;
			}
			if (table.getPartitioning() != null) {
				return !CommonUtils.isEmpty(table.getPartitioning().getPartitionSchemeName())
						&& isSamePlacement(index.getPartitioning(), table.getPartitioning());
			}
			return index.getPartitioning() == null
					&& !CommonUtils.isEmpty(index.getSpecifics().get(SqlServer2000IndexReader.FILE_GROUP_NAME));
		}
		return false;
	}

	private static String placement(final Partitioning partitioning) {
		return partitioning == null ? "(not partitioned)"
				: partitioning.getPartitionSchemeName() + "(" + columns(partitioning) + ")";
	}

	private static String columns(final Partitioning partitioning) {
		return partitioning.getPartitioningColumns().stream().map(ReferenceColumn::getName)
				.collect(Collectors.joining(", "));
	}

	@Override
	protected void resolveConstraintLifecycle(Constraint original, Constraint requested, Constraint resolved) {
		super.resolveConstraintLifecycle(original, requested, resolved);
		if (requested.getValidated() == null && Boolean.FALSE.equals(requested.getEnforced()))
			resolved.setValidated(false);
	}

	@Override
	protected boolean addAlterConstraintStateDefinition(Table originalTable, Table table, Constraint original, Constraint target,
			DbObjectDifference diff, List<SqlOperation> result) {
		if (target instanceof dev.sqlapp.data.schemas.CheckConstraint
						|| target instanceof dev.sqlapp.data.schemas.ForeignKeyConstraint) {
			SqlServerConstraintSupport.changeState(original, target, createSqlBuilder(), getOptions().isDecorateSchemaName(),
					result);
			return true;
		}
		return super.addAlterConstraintStateDefinition(originalTable, table, original, target, diff, result);
	}

	@Override
	protected void addCreateConstraintDefinition(Table originalTable, Table table, Constraint originalConstraint,
			Constraint constraint, DbObjectDifference diff, List<SqlOperation> result) {
		if (constraint instanceof dev.sqlapp.data.schemas.CheckConstraint
				|| constraint instanceof dev.sqlapp.data.schemas.ForeignKeyConstraint) {
			result.addAll(getSqlFactoryRegistry().createSql(constraint, SqlType.CREATE));
		} else {
			super.addCreateConstraintDefinition(originalTable, table, originalConstraint, constraint, diff, result);
		}
	}

	@Override
	protected void addRenameOrAlterColumn(Table originalTable, Table table, DbObjectDifference diff,
			List<SqlOperation> result) {
		Column original = diff.getOriginal(Column.class), target = diff.getTarget(Column.class);
		if (!java.util.Objects.equals(original.getMaskingFunction(), target.getMaskingFunction())) {
			addAlterMask(table, original, target, result);
			return;
		}
		if (!java.util.Objects.equals(original.getCheckConstraint(), target.getCheckConstraint())) {
			Column normalized = target.clone();
			normalized.setCheckConstraint(
					original.getCheckConstraint() == null ? null : original.getCheckConstraint().clone());
			if (!original.equals(normalized))
				throw new IllegalArgumentException(
						"Change a column CHECK separately from its column definition: " + target.getName());
			return; // The CHECK is handled below as a named constraint, never ALTER COLUMN ...
					// CHECK.
		}
		if (original.getCheckConstraint() != null)
			throw new IllegalArgumentException(
					"Remove the column CHECK before altering its column definition: " + target.getName());
		boolean defaultChanged = !java.util.Objects.equals(original.getDefaultValue(), target.getDefaultValue())
				|| !dev.sqlapp.util.CommonUtils.isEmpty(original.getDefaultValue()) && !java.util.Objects
						.equals(original.getSpecifics().get("default_name"), target.getSpecifics().get("default_name"));
		if (defaultChanged && !dev.sqlapp.util.CommonUtils.isEmpty(original.getDefaultValue()))
			dropDefault(original, originalTable, result);
		if (!java.util.Objects.equals(original.getName(), target.getName()))
			addRenameColumn(originalTable, table, original, target, diff, result);
		var changes = diff.toDifference().getChangedProperties(getDialect());
		if (changes.keySet().stream()
				.anyMatch(key -> !key.equals("name") && !key.equals("defaultValue") && !key.equals("default_name")))
			addAlterColumn(originalTable, table, original, target, diff, result);
		if (defaultChanged && !dev.sqlapp.util.CommonUtils.isEmpty(target.getDefaultValue())) {
			var builder = createSqlBuilder();
			builder.alter().table().name(table, getOptions().isDecorateSchemaName()).add();
			String name = target.getSpecifics().get("default_name");
			if (name != null && !name.isBlank())
				builder.constraint().name(name);
			builder._add(" DEFAULT ")._add(target.getDefaultValue())._add(" FOR ").name(target);
			add(result, createOperation(builder.toString(), SqlType.ALTER, original, target));
		}
	}

	/** Overridden only by the version that supports dynamic data masking. */
	protected void addAlterMask(Table table, Column original, Column target, List<SqlOperation> result) {
		throw new IllegalArgumentException("Changing dynamic data masks requires SQL Server 2016 or later: " + target.getName());
	}

	@Override
	protected void addRenameTable(Table originalTable, Table table, List<SqlOperation> result) {
		var name = createSqlBuilder().name(originalTable, getOptions().isDecorateSchemaName());
		var builder = createSqlBuilder();
		builder._add("EXEC sys.sp_rename ")._add(SqlServerDdlSupport.nchar(name.toString().trim()))._add(", ")
				._add(SqlServerDdlSupport.nchar(table.getName()));
		add(result, createOperation(builder.toString(), SqlType.ALTER, originalTable, table));
	}

	@Override
	protected void addRenameColumn(Table originalTable, Table table, Column original, Column target,
			DbObjectDifference diff, List<SqlOperation> result) {
		var name = createSqlBuilder().name(originalTable, getOptions().isDecorateSchemaName());
		String qualified = name.toString().trim() + "." + getDialect().quote(original.getName());
		var builder = createSqlBuilder();
		builder._add("EXEC sys.sp_rename ")._add(SqlServerDdlSupport.nchar(qualified))._add(", ")
				._add(SqlServerDdlSupport.nchar(target.getName()))._add(", N'COLUMN'");
		add(result, createOperation(builder.toString(), SqlType.ALTER, original, target));
	}

	private void dropDefault(Column column, Table table, List<SqlOperation> result) {
		var builder = createSqlBuilder();
		String constraint = column.getSpecifics().get("default_name");
		if (constraint != null && !constraint.isBlank()) {
			builder.alter().table().name(table, getOptions().isDecorateSchemaName()).drop().constraint()
					.name(constraint);
		} else {
			// Old Schema XML need not duplicate a database-assigned constraint name.
			String tableName = createSqlBuilder().name(table, getOptions().isDecorateSchemaName()).toString().trim();
			String drop = "ALTER TABLE " + tableName + " DROP CONSTRAINT ";
			builder._add("DECLARE @sqlapp_default_name sysname;\nSELECT @sqlapp_default_name = dc.name ")
					._add("FROM sys.default_constraints dc JOIN sys.columns c ")
					._add("ON c.object_id = dc.parent_object_id AND c.column_id = dc.parent_column_id ")
					._add("WHERE dc.parent_object_id = OBJECT_ID(")._add(SqlServerDdlSupport.nchar(tableName))
					._add(") AND c.name = ")._add(SqlServerDdlSupport.nchar(column.getName()))
					._add(";\nIF @sqlapp_default_name IS NULL\n")
					._add("RAISERROR ('Expected DEFAULT constraint was not found', 16, 1);\nELSE\nEXEC (")
					._add(SqlServerDdlSupport.nchar(drop))._add(" + QUOTENAME(@sqlapp_default_name));");
			builder = createSqlBuilder()._add("EXEC (")._add(SqlServerDdlSupport.nchar(builder.toString()))._add(")");
		}
		add(result, createOperation(builder.toString(), SqlType.ALTER, column));
	}

	@Override
	protected void addOtherDefinitions(Map<String, Difference<?>> allDiff, Table originalTable, Table table,
			List<SqlOperation> result) {
		super.addOtherDefinitions(allDiff, originalTable, table, result);
		for (Column column : table.getColumns()) {
			Column original = originalTable.getColumns().get(column.getName());
			if (original == null
					|| java.util.Objects.equals(original.getCheckConstraint(), column.getCheckConstraint()))
				continue;
			if (original.getCheckConstraint() != null && column.getCheckConstraint() != null
					&& SqlServerConstraintSupport.stateOnly(original.getCheckConstraint(),
							column.getCheckConstraint())) {
				SqlServerConstraintSupport.changeState(original.getCheckConstraint(), column.getCheckConstraint(), createSqlBuilder(),
						getOptions().isDecorateSchemaName(), result);
				continue;
			}
			if (original.getCheckConstraint() != null)
				dropColumnCheck(original, table, result);
			if (column.getCheckConstraint() != null)
				if (original.getCheckConstraint() == null) {
					result.addAll(getSqlFactoryRegistry().createSql(column.getCheckConstraint(), SqlType.CREATE));
				} else {
					Table resolvedTable = table.clone();
					var resolved = resolvedTable.getColumns().get(column.getName()).getCheckConstraint();
					resolveConstraintLifecycle(original.getCheckConstraint(), column.getCheckConstraint(), resolved);
					result.addAll(getSqlFactoryRegistry().createSql(resolved, SqlType.CREATE));
				}
		}
	}

	private void dropColumnCheck(Column column, Table table, List<SqlOperation> result) {
		String name = column.getCheckConstraint().getName();
		if (name == null || name.isBlank())
			throw new IllegalArgumentException(
					"Read the database-assigned CHECK name before changing or dropping column " + column.getName());
		SqlServerSqlBuilder builder = createSqlBuilder();
		builder.alter().table().name(table, getOptions().isDecorateSchemaName()).drop().constraint().space().name(name);
		result.add(createOperation(builder.toString(), SqlType.ALTER, column.getCheckConstraint()));
	}

	@Override
	protected void addDeleteColumn(Table originalTable, Table table, DbObjectDifference diff,
			List<SqlOperation> result) {
		Column column = diff.getOriginal(Column.class);
		if (!dev.sqlapp.util.CommonUtils.isEmpty(column.getDefaultValue()))
			dropDefault(column, table, result);
		if (column.getCheckConstraint() != null)
			dropColumnCheck(column, table, result);
		super.addDeleteColumn(originalTable, table, diff, result);
	}

}
