/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import dev.sqlapp.data.schemas.Constraint;
import dev.sqlapp.data.schemas.NullsDistinct;
import dev.sqlapp.util.AbstractSqlBuilder;

/**
 * PostgreSQL CHECK and foreign-key generation options stored in Schema
 * Specifics.
 */
public final class PostgresConstraintOptions {
	private PostgresConstraintOptions() {
	}

	interface NotValidFactory {
	}

	static void appendNoInherit(dev.sqlapp.data.schemas.CheckConstraint constraint, AbstractSqlBuilder<?> builder,
			boolean supported) {
		if (!constraint.isNoInherit()) return;
		if (!supported) throw new UnsupportedOperationException("NO INHERIT requires PostgreSQL 9.2 or later");
		builder.space()._add("NO INHERIT");
	}

	static void constraintComment(Constraint constraint, dev.sqlapp.data.schemas.Table table,
			AbstractSqlBuilder<?> builder, boolean decorateSchemaName) {
		builder.comment().on().constraint().space().name(constraint, false).on().name(table, decorateSchemaName).is()
				.space().sqlChar(constraint.getRemarks());
	}

	static void backingIndexComment(dev.sqlapp.data.schemas.UniqueConstraint constraint, AbstractSqlBuilder<?> builder,
			boolean decorateSchemaName) {
		// ADD CONSTRAINT with a column list creates its index under the constraint
		// name.
		var index = new dev.sqlapp.data.schemas.Index(constraint.getName());
		index.setSchemaName(constraint.getTable().getSchemaName());
		builder.comment().on().index().space()
				.name((dev.sqlapp.data.schemas.AbstractSchemaObject<?>) index, decorateSchemaName).is().space()
				.sqlChar(backingIndexRemarks(constraint));
	}

	static String backingIndexRemarks(dev.sqlapp.data.schemas.UniqueConstraint constraint) {
		if (constraint.getIndex().getRemarks() != null)
			return constraint.getIndex().getRemarks();
		var table = constraint.getTable();
		if (table == null)
			return null;
		var index = table.getIndexes()
				.get(constraint.getIndexName() == null ? constraint.getName() : constraint.getIndexName());
		return index == null ? null : index.getRemarks();
	}

	static void appendIncludes(dev.sqlapp.data.schemas.UniqueConstraint constraint, AbstractSqlBuilder<?> builder) {
		if (!constraint.getIndex().getIncludedColumns().isEmpty()) {
			builder.space()._add("INCLUDE").space()
					.brackets(() -> builder.names(constraint.getIndex().getIncludedColumns()));
		}
	}

	/** The storage parameters stand after INCLUDE and before DEFERRABLE. */
	static void appendFillFactor(dev.sqlapp.data.schemas.UniqueConstraint constraint, AbstractSqlBuilder<?> builder) {
		if (constraint.getFillFactor() != null) {
			builder.space()._add("WITH (fillfactor = ")._add(constraint.getFillFactor())._add(")");
		}
	}

	static void appendNullsNotDistinct(dev.sqlapp.data.schemas.UniqueConstraint constraint,
			AbstractSqlBuilder<?> builder) {
		NullsDistinct value = constraint.getNullsDistinct();
		if (value == null)
			value = constraint.getIndex().getNullsDistinct();
		if (!constraint.isPrimaryKey())
			appendNullsNotDistinct(constraint.getName(), value, builder);
	}

	/** NULLS DISTINCT is the default and needs no clause. */
	static void appendNullsNotDistinct(String name, NullsDistinct value, AbstractSqlBuilder<?> builder) {
		if (value == NullsDistinct.AllDistinct)
			throw new IllegalArgumentException("PostgreSQL does not support NULLS ALL DISTINCT: " + name);
		if (value == NullsDistinct.NotDistinct)
			builder.space()._add(value.getSqlValue());
	}

	static void appendDeferrability(Constraint constraint, AbstractSqlBuilder<?> builder) {
		var mode = constraint.getDeferrability();
		if (mode != null && mode != dev.sqlapp.data.schemas.Deferrability.NotDeferrable) {
			builder.space()._add("DEFERRABLE").space()._add(mode.getSqlValue());
		}
	}

	static boolean isNotValid(Constraint constraint) {
		return Boolean.FALSE.equals(constraint.getValidated());
	}

	static void appendNotValid(Constraint constraint, AbstractSqlBuilder<?> builder, boolean supported) {
		if (Boolean.FALSE.equals(constraint.getEnforced()) && Boolean.TRUE.equals(constraint.getValidated()))
			throw new IllegalArgumentException("NOT ENFORCED constraints cannot be VALIDATED");
		if (!isNotValid(constraint))
			return;
		if (!supported)
			throw new IllegalArgumentException(
					"NOT VALID is unsupported for this constraint on the target PostgreSQL version.");
		builder.space()._add("NOT VALID");
	}

	static void appendCascadeRules(dev.sqlapp.data.schemas.ForeignKeyConstraint constraint,
			AbstractSqlBuilder<?> builder) {
		if (constraint.getDeleteRule() != null) {
			builder.space().on().space().delete().space()._add(cascadeRule(constraint.getDeleteRule()));
		}
		if (constraint.getUpdateRule() != null) {
			builder.space().on().space().update().space()._add(cascadeRule(constraint.getUpdateRule()));
		}
	}

	private static String cascadeRule(dev.sqlapp.data.schemas.CascadeRule rule) {
		return rule == dev.sqlapp.data.schemas.CascadeRule.None ? "NO ACTION" : rule.getSqlValue();
	}

}
