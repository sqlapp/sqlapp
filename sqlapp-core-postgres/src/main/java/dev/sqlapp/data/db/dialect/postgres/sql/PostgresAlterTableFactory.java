/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-postgres.
 *
 * sqlapp-core-postgres is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-postgres is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-postgres.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.postgres.sql;

import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractAlterTableFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Constraint;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.DbObjectDifferenceCollection;
import dev.sqlapp.data.schemas.DbObjectPropertyDifference;
import dev.sqlapp.data.schemas.Difference;
import dev.sqlapp.data.schemas.IdentityGenerationType;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.SchemaObjectProperties;
import dev.sqlapp.data.schemas.SchemaProperties;
import dev.sqlapp.data.schemas.Table;

/**
 * Postgresテーブル生成クラス
 * 
 * @author satoh
 * 
 */
public class PostgresAlterTableFactory extends AbstractAlterTableFactory<PostgresSqlBuilder> {

	/**
	 * Detaches or attaches a table that stops or starts being a partition, and
	 * stops at a partition change that no SQL is generated for, such as a changed
	 * bound, or writes a warning for it; see {@link PostgresPartitionChanges}.
	 */
	/** The new name cannot have a schema: the table stays in its schema. */
	@Override
	protected void addRenameTable(final Table originalTable, final Table table, final List<SqlOperation> result) {
		final var builder = createSqlBuilder();
		builder.alter().table().name(originalTable, getOptions().isDecorateSchemaName());
		builder.rename().to().name(table, false);
		add(result, createOperation(builder.toString(), SqlType.ALTER, originalTable, table));
	}

	@Override
	public List<SqlOperation> createDiffSql(final DbObjectDifference difference) {
		final Table originalTable = difference.getOriginal(Table.class);
		final Table targetTable = difference.getTarget(Table.class);
		final PostgresPartitionChanges.Resolution partitions = PostgresPartitionChanges.resolve(difference,
				PostgresPartitionChanges.find(originalTable, targetTable), getDialect(),
				getOptions().isDecorateSchemaName());
		DbObjectDifference rest = difference;
		if (partitions.handled() && originalTable != null && targetTable != null) {
			// the other changes are generated without the partition definition change
			final Table original = originalTable.clone();
			final Table target = targetTable.clone();
			PostgresPartitionChanges.keepOriginal(List.of(original), List.of(target));
			rest = PostgresAlterSchemaFactory.diff(original, target, difference);
		}
		final List<SqlOperation> result = rest == null ? new java.util.ArrayList<>() : super.createDiffSql(rest);
		result.addAll(0, partitions.first());
		result.addAll(partitions.last());
		return result;
	}

	@Override
	protected void addAddColumn(Table originalTable, Table table, DbObjectDifference diff, List<SqlOperation> result) {
		Column column = diff.getTarget(Column.class);
		PostgresSqlBuilder builder = createSqlBuilder();
		String _default = column.getDefaultValue();
		boolean notNull = column.isNotNull();
		try {
			if (column.isNotNull()) {
				column.setDefaultValue(null);
				column.setNotNull(false);
			}
			builder.alter().table();
			builder.name(table, this.getOptions().isDecorateSchemaName());
			this.addTableComment(table, builder);
			builder.add().column();
			builder.name(column);
			builder.space().definitionForAlterColumn(column);
			add(result, createOperation(builder.toString(), SqlType.ALTER, null, column));
			if (notNull) {
				if (_default != null) {
					builder = createSqlBuilder();
					builder.alter().table();
					builder.name(table, this.getOptions().isDecorateSchemaName());
					builder.alter().column();
					builder.name(column);
					builder.set().default_().space()._add(_default);
					add(result, createOperation(builder.toString(), SqlType.ALTER, null, column));
					//
					builder = createSqlBuilder();
					builder.update().space().name(table, this.getOptions().isDecorateSchemaName());
					builder.lineBreak();
					builder.set().space().name(column).eq().space()._add(_default);
					builder.lineBreak();
					builder.where().space().name(column).is().null_();
					add(result, createOperation(builder.toString(), SqlType.UPDATE_TABLE, null, column));
				}
				//
				builder = createSqlBuilder();
				builder.alter().table();
				builder.name(table, this.getOptions().isDecorateSchemaName());
				builder.alter().column();
				builder.name(column);
				builder.set().not().null_();
				add(result, createOperation(builder.toString(), SqlType.ALTER, null, column));
			}
		} finally {
			column.setDefaultValue(_default);
			column.setNotNull(notNull);
		}
		// A comment of an added column is not a modified property, so the comment
		// definitions do not write it.
		if (!dev.sqlapp.util.CommonUtils.isEmpty(column.getRemarks())) {
			PostgresSqlBuilder comment = createSqlBuilder();
			comment.comment().on().column().space()
					.columnName(column, true, this.getOptions().isDecorateSchemaName()).is()
					.sqlChar(column.getRemarks());
			addSql(result, comment, SqlType.SET_COMMENT, column);
		}
	}

	private static final Set<String> TYPE_PROPERTIES = Set.of(SchemaProperties.DATA_TYPE.getLabel(),
			SchemaProperties.DATA_TYPE_NAME.getLabel(), SchemaProperties.LENGTH.getLabel(),
			SchemaProperties.OCTET_LENGTH.getLabel(), SchemaProperties.SCALE.getLabel(),
			SchemaProperties.ARRAY_DIMENSION.getLabel(), SchemaProperties.ARRAY_DIMENSION_LOWER_BOUND.getLabel(),
			SchemaProperties.ARRAY_DIMENSION_UPPER_BOUND.getLabel(), "domainName", "domain",
			SchemaProperties.COLLATION.getLabel());

	@Override
	protected void addAlterColumn(Table originalTable, Table table, Column oldColumn, Column column,
			DbObjectDifference diff, List<SqlOperation> result) {
		if (commentOnly(diff))
			return;
		Map<String, Difference<?>> changed = diff.getChangedProperties();
		boolean changeType = changed.keySet().stream().anyMatch(TYPE_PROPERTIES::contains);
		boolean changeNotNull = changed.containsKey(SchemaProperties.NOT_NULL.getLabel());
		boolean changeDefault = changed.containsKey(SchemaProperties.DEFAULT_VALUE.getLabel());
		boolean changeIdentity = changed.containsKey(SchemaProperties.IDENTITY.getLabel())
				|| changed.containsKey(SchemaProperties.IDENTITY_GENERATION_TYPE.getLabel());
		String _default = column.getDefaultValue();
		boolean notNull = column.isNotNull();
		if (changeType) {
			Column typeOnly = column.clone();
			typeOnly.setDefaultValue(null);
			typeOnly.setNotNull(false);
			typeOnly.setIdentity(false);
			typeOnly.setIdentityGenerationType((IdentityGenerationType) null);
			typeOnly.setCheck(null);
			typeOnly.setRemarks(null);
			PostgresSqlBuilder builder = createSqlBuilder();
			builder.alter().table();
			builder.name(table, this.getOptions().isDecorateSchemaName());
			builder.alterColumn();
			builder.name(column);
			builder._add(" TYPE ").definitionForAlterColumn(typeOnly);
			add(result, createOperation(builder.toString(), SqlType.ALTER, oldColumn, column));
		}
		if (changeIdentity) {
			PostgresSqlBuilder builder = createSqlBuilder();
			builder.alter().table();
			builder.name(table, this.getOptions().isDecorateSchemaName());
			builder.alter().column();
			builder.name(column);
			if (!oldColumn.isIdentity() && column.isIdentity()) {
				String gen = column.getIdentityGenerationType() == IdentityGenerationType.Always ? "ALWAYS"
						: "BY DEFAULT";
				builder._add(" ADD GENERATED ")._add(gen)._add(" AS IDENTITY");
				add(result, createOperation(builder.toString(), SqlType.ALTER, oldColumn, column));
			} else if (oldColumn.isIdentity() && !column.isIdentity()) {
				builder._add(" DROP IDENTITY");
				add(result, createOperation(builder.toString(), SqlType.ALTER, oldColumn, column));
			} else if (oldColumn.isIdentity() && column.isIdentity()
					&& changed.containsKey(SchemaProperties.IDENTITY_GENERATION_TYPE.getLabel())) {
				String gen = column.getIdentityGenerationType() == IdentityGenerationType.Always ? "ALWAYS"
						: "BY DEFAULT";
				builder._add(" SET GENERATED ")._add(gen);
				add(result, createOperation(builder.toString(), SqlType.ALTER, oldColumn, column));
			}
		}
		if (changeDefault) {
			PostgresSqlBuilder builder = createSqlBuilder();
			builder.alter().table();
			builder.name(table, this.getOptions().isDecorateSchemaName());
			builder.alter().column();
			builder.name(column);
			if (_default != null) {
				builder.set().default_().space()._add(_default);
				add(result, createOperation(builder.toString(), SqlType.ALTER, null, column));
				if (notNull) {
					builder = createSqlBuilder();
					builder.update().space().name(table, this.getOptions().isDecorateSchemaName());
					builder.lineBreak();
					builder.set().space().name(column).eq().space()._add(_default);
					builder.lineBreak();
					builder.where().space().name(column).is().null_();
					add(result, createOperation(builder.toString(), SqlType.UPDATE_TABLE, null, column));
				}
			} else {
				builder.drop().default_();
				add(result, createOperation(builder.toString(), SqlType.ALTER, null, column));
			}
		}
		if (changeNotNull) {
			PostgresSqlBuilder builder = createSqlBuilder();
			builder.alter().table();
			builder.name(table, this.getOptions().isDecorateSchemaName());
			builder.alter().column();
			builder.name(column);
			if (notNull) {
				builder.set().not().null_();
				add(result, createOperation(builder.toString(), SqlType.ALTER, null, column));
			} else {
				builder.drop().not().null_();
				add(result, createOperation(builder.toString(), SqlType.ALTER, null, column));
			}
		}
	}

	private boolean commentOnly(DbObjectDifference difference) {
		return !difference.getChangedProperties().isEmpty() && difference.getChangedProperties().keySet().stream()
				.allMatch(key -> key.equals(SchemaProperties.REMARKS.getLabel()));
	}

	@Override
	protected void addIndexDefinition(Table original, Table table, Index oldIndex, Index index,
			DbObjectDifference difference, List<SqlOperation> result) {
		if (!commentOnly(difference))
			super.addIndexDefinition(original, table, oldIndex, index, difference, result);
	}

	@Override
	protected void addConstraintDefinition(Table original, Table table, Constraint oldConstraint, Constraint constraint,
			DbObjectDifference difference, List<SqlOperation> result) {
		if (!commentOnly(difference))
			super.addConstraintDefinition(original, table, oldConstraint, constraint, difference, result);
	}

	@Override
	protected void addOtherDefinitions(Map<String, Difference<?>> allDiff, Table originalTable, Table table,
			List<SqlOperation> result) {
		addPropertiesDefinitions(allDiff, originalTable, table, result);
		addCommentDefinitions(allDiff, originalTable, table, result);
	}

	protected void addPropertiesDefinitions(Map<String, Difference<?>> allDiff, Table originalTable, Table table,
			List<SqlOperation> result) {
		Difference<?> diff = allDiff.get("oids");
		if (diff != null) {
			PostgresSqlBuilder builder = this.createSqlBuilder();
			builder.alter().table();
			builder.name(table, this.getOptions().isDecorateSchemaName());
			Boolean bool = Converters.getDefault().convertObject(diff.getTarget(), Boolean.class);
			if (bool != null && bool.booleanValue()) {
				builder.set().with().oids();
			} else {
				builder.set().without().oids();
			}
			addSql(result, builder, SqlType.ALTER, table);
		}
	}

	protected void addCommentDefinitions(Map<String, Difference<?>> allDiff, Table originalTable, Table table,
			List<SqlOperation> result) {
		Difference<?> tableProp = allDiff.get(SchemaProperties.REMARKS.getLabel());
		if (tableProp != null && tableProp.getState().isChanged()) {
			PostgresSqlBuilder builder = this.createSqlBuilder();
			builder.comment().on().table().space().name(table, this.getOptions().isDecorateSchemaName()).is()
					.$if(table.getRemarks() != null, () -> builder.sqlChar(table.getRemarks()), () -> builder.null_());
			addSql(result, builder, SqlType.SET_COMMENT, table);
		}
		DbObjectDifferenceCollection colsDiff = (DbObjectDifferenceCollection) allDiff
				.get(SchemaObjectProperties.COLUMNS.getLabel());
		if (colsDiff != null) {
			List<DbObjectPropertyDifference> diffs = colsDiff.findModifiedProperties(this.getDialect(),
					SchemaProperties.REMARKS.getLabel(), Column.class);
			for (DbObjectPropertyDifference diff : diffs) {
				Column obj = (Column) diff.getTargetParent();
				PostgresSqlBuilder builder = this.createSqlBuilder();
				builder.comment().on().column().space().columnName(obj, true, this.getOptions().isDecorateSchemaName())
						.is()
						.$if(obj.getRemarks() != null, () -> builder.sqlChar(obj.getRemarks()), () -> builder.null_());
				addSql(result, builder, SqlType.SET_COMMENT, obj);
			}
		}
		DbObjectDifferenceCollection indexDiff = (DbObjectDifferenceCollection) allDiff
				.get(SchemaObjectProperties.INDEXES.getLabel());
		if (indexDiff != null) {
			List<DbObjectPropertyDifference> diffs = indexDiff.findModifiedProperties(this.getDialect(),
					SchemaProperties.REMARKS.getLabel(), Index.class);
			for (DbObjectPropertyDifference diff : diffs) {
				Index obj = (Index) diff.getTargetParent();
				PostgresSqlBuilder builder = this.createSqlBuilder();
				builder.comment().on().index().space().name(obj, this.getOptions().isDecorateSchemaName()).is()
						.$if(obj.getRemarks() != null, () -> builder.sqlChar(obj.getRemarks()), () -> builder.null_());
				addSql(result, builder, SqlType.SET_COMMENT, obj);
			}
		}
		DbObjectDifferenceCollection consDiff = (DbObjectDifferenceCollection) allDiff
				.get(SchemaObjectProperties.CONSTRAINTS.getLabel());
		if (consDiff != null) {
			List<DbObjectPropertyDifference> diffs = consDiff.findModifiedProperties(this.getDialect(),
					SchemaProperties.REMARKS.getLabel(), Constraint.class);
			for (DbObjectPropertyDifference diff : diffs) {
				Constraint obj = (Constraint) diff.getTargetParent();
				PostgresSqlBuilder builder = this.createSqlBuilder();
				builder.comment().on().constraint().space().name(obj, this.getOptions().isDecorateSchemaName()).on()
						.name(table, this.getOptions().isDecorateSchemaName()).is()
						.$if(obj.getRemarks() != null, () -> builder.sqlChar(obj.getRemarks()), () -> builder.null_());
				addSql(result, builder, SqlType.SET_COMMENT, obj);
			}
		}
	}

	@Override
	protected void resolveConstraintLifecycle(Constraint original, Constraint requested, Constraint resolved) {
		super.resolveConstraintLifecycle(original, requested, resolved);
		if (requested.getValidated() == null && requested.getEnforced() != null
				&& !java.util.Objects.equals(requested.getEnforced(), original.getEnforced()))
			resolved.setValidated(requested.getEnforced());
	}

	@Override
	protected boolean addAlterConstraintStateDefinition(Table originalTable, Table table, Constraint original,
			Constraint target, DbObjectDifference diff, List<SqlOperation> result) {
		if (!hasConstraintLifecycleChange(original, target)) return true;
		validateConstraintEnforcement(target);
		if (Boolean.FALSE.equals(target.getEnforced()) && Boolean.TRUE.equals(target.getValidated()))
			throw new IllegalArgumentException("NOT ENFORCED cannot be VALIDATED");
		boolean enforcementChange = target.getEnforced() != null
				&& !java.util.Objects.equals(original.getEnforced(), target.getEnforced());
		boolean validationChange = target.getValidated() != null
				&& !java.util.Objects.equals(original.getValidated(), target.getValidated());
		boolean noInheritChange = target instanceof dev.sqlapp.data.schemas.properties.NoInheritProperty<?> n
				&& original instanceof dev.sqlapp.data.schemas.properties.NoInheritProperty<?> o
				&& n.isNoInherit() != o.isNoInherit();
		if (enforcementChange && !getDialect().supportsNonEnforcedConstraint(target)) {
			if (Boolean.FALSE.equals(original.getEnforced()))
				throw new UnsupportedOperationException("This PostgreSQL version cannot have a non-enforced constraint");
			// Enforced-only kinds/versions need no ALTER to establish this request.
			enforcementChange = false;
		}
		if (validationChange && !getDialect().supportsUnvalidatedConstraint(target)) {
			if (Boolean.FALSE.equals(original.getValidated()))
				throw new UnsupportedOperationException("This PostgreSQL version cannot have an unvalidated constraint of this kind");
			validationChange = false;
		}
		// PostgreSQL 18 can toggle FK enforcement, but CHECK requires recreation.
		if (enforcementChange && !(target instanceof dev.sqlapp.data.schemas.ForeignKeyConstraint)) return false;
		if (noInheritChange && !(target instanceof dev.sqlapp.data.schemas.NotNullConstraint)) return false;
		if (validationChange && Boolean.FALSE.equals(target.getValidated())) return false;
		if (enforcementChange && Boolean.TRUE.equals(target.getEnforced())
				&& Boolean.FALSE.equals(target.getValidated())) return false;
		if (target.getName() == null || target.getName().isBlank())
			throw new IllegalArgumentException("A named constraint is required to change lifecycle state");
		if (enforcementChange) {
			var builder = createSqlBuilder();
			builder.alter().table().name(table, getOptions().isDecorateSchemaName()).space()
					._add("ALTER CONSTRAINT ").name(target, false).space()
					._add(target.getEnforced() ? "ENFORCED" : "NOT ENFORCED");
			result.add(createOperation(builder.toString(), SqlType.ALTER, original, target));
		}
		if (validationChange && Boolean.TRUE.equals(target.getValidated()) && !enforcementChange) {
			if (Boolean.FALSE.equals(original.getEnforced()) && target.getEnforced() == null)
				throw new IllegalArgumentException("Enable constraint enforcement explicitly before validating it");
			var builder = createSqlBuilder();
			builder.alter().table().name(table, getOptions().isDecorateSchemaName()).space()
					._add("VALIDATE CONSTRAINT ").name(target, false);
			result.add(createOperation(builder.toString(), SqlType.VALIDATE_CONSTRAINT, original, target));
		}
		if (noInheritChange) {
			var builder = createSqlBuilder();
			builder.alter().table().name(table, getOptions().isDecorateSchemaName()).space()
					._add("ALTER CONSTRAINT ").name(target, false).space()
					._add(((dev.sqlapp.data.schemas.NotNullConstraint) target).isNoInherit() ? "NO INHERIT" : "INHERIT");
			result.add(createOperation(builder.toString(), SqlType.ALTER, original, target));
		}
		return true;
	}
}
