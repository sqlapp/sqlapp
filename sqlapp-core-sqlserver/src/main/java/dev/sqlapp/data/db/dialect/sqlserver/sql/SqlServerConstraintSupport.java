/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Constraint;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Table;

final class SqlServerConstraintSupport {
	private SqlServerConstraintSupport() {
	}

	static boolean flag(Constraint constraint, String key) {
		String value = constraint.getSpecifics().get(key);
		if (value == null)
			return false;
		if ("true".equalsIgnoreCase(value) || "1".equals(value))
			return true;
		if ("false".equalsIgnoreCase(value) || "0".equals(value))
			return false;
		throw new IllegalArgumentException(key + " requires true, false, 1 or 0: " + value);
	}

	static boolean untrusted(Constraint constraint) {
		boolean untrusted = Boolean.FALSE.equals(constraint.getValidated());
		flag(constraint, "is_not_for_replication");
		if (Boolean.FALSE.equals(constraint.getEnforced()) && Boolean.TRUE.equals(constraint.getValidated()))
			throw new IllegalArgumentException(
					"Disabled constraints cannot be marked trusted: " + constraint.getName());
		return untrusted || Boolean.FALSE.equals(constraint.getEnforced());
	}

	static void replication(Constraint constraint, SqlServerSqlBuilder builder) {
		untrusted(constraint);
		if (flag(constraint, "is_not_for_replication"))
			builder.space()._add("NOT FOR REPLICATION");
	}

	static void addPrefix(Constraint constraint, SqlServerSqlBuilder builder) {
		builder.space()._add(untrusted(constraint) ? "WITH NOCHECK" : "WITH CHECK");
	}

	static void columnCheck(dev.sqlapp.data.schemas.Column column, SqlServerSqlBuilder builder) {
		var constraint = column.getCheckConstraint();
		if (constraint.getName() != null && !constraint.getName().isBlank())
			builder.constraint().space().name(constraint.getName());
		builder.check();
		replication(constraint, builder);
		builder.space()._add("(")._add(constraint.getExpression())._add(")");
	}

	private static Table table(Constraint constraint) {
		return constraint instanceof CheckConstraint check ? check.getTable()
				: ((ForeignKeyConstraint) constraint).getTable();
	}

	static boolean stateOnly(Constraint original, Constraint target) {
		Constraint normalized = target.clone();
		normalized.setEnforced(original.getEnforced());
		normalized.setValidated(original.getValidated());
		return original.equals(normalized);
	}

	static void changeState(Constraint original, Constraint target, SqlServerSqlBuilder builder,
			boolean decorate, List<SqlOperation> result) {
		untrusted(target); // Reject only an explicitly forbidden pair.
		boolean enforcementChanged = target.getEnforced() != null
				&& !java.util.Objects.equals(original.getEnforced(), target.getEnforced());
		boolean validationChanged = target.getValidated() != null
				&& !java.util.Objects.equals(original.getValidated(), target.getValidated());
		if (!enforcementChanged && !validationChanged) return;
		Boolean enforced = target.getEnforced() == null ? original.getEnforced() : target.getEnforced();
		if (enforced == null && Boolean.FALSE.equals(target.getValidated()))
			throw new IllegalArgumentException("Read the current enforcement state or specify enforced before changing validation state");
		if (Boolean.TRUE.equals(target.getValidated()) && Boolean.FALSE.equals(enforced))
			throw new IllegalArgumentException("Enable constraint enforcement explicitly before validating it.");
		String action;
		if (Boolean.FALSE.equals(target.getEnforced()) || Boolean.FALSE.equals(enforced)) {
			action = "NOCHECK CONSTRAINT ";
		} else if (Boolean.TRUE.equals(target.getValidated())) {
			action = "WITH CHECK CHECK CONSTRAINT ";
		} else if (Boolean.FALSE.equals(target.getValidated()) && !Boolean.FALSE.equals(original.getValidated())) {
			stateStatement(target, builder, decorate, "NOCHECK CONSTRAINT ", result);
			builder = (SqlServerSqlBuilder) builder.getDialect().createSqlBuilder();
			action = "CHECK CONSTRAINT ";
		} else {
			action = "CHECK CONSTRAINT ";
		}
		stateStatement(target, builder, decorate, action, result);
	}

	private static void stateStatement(Constraint constraint, SqlServerSqlBuilder builder, boolean decorate,
			String action, List<SqlOperation> result) {
		if (constraint.getName() == null || constraint.getName().isBlank())
			throw new IllegalArgumentException("A named constraint is required to change lifecycle state");
		builder.alter().table().name(table(constraint), decorate).space()._add(action).name(constraint.getName());
		result.add(new SqlOperation(builder.toString(), SqlType.ALTER, null, constraint));
	}

	static void changeState(Constraint constraint, SqlServerSqlBuilder builder, boolean decorate,
			List<SqlOperation> result) {
		if (untrusted(constraint)) {
			restore(constraint, builder, decorate, true, result);
			return;
		}
		if (constraint.getName() == null || constraint.getName().isBlank())
			throw new IllegalArgumentException("A named constraint is required to validate existing data");
		builder.alter().table().name(table(constraint), decorate).space()._add("WITH CHECK CHECK CONSTRAINT ")
				.name(constraint.getName());
		result.add(new SqlOperation(builder.toString(), SqlType.ALTER, null, constraint));
	}

	static void restore(Constraint constraint, SqlServerSqlBuilder builder, boolean decorate, boolean inline,
			List<SqlOperation> result) {
		if (!untrusted(constraint))
			return;
		if (constraint.getName() == null || constraint.getName().isBlank())
			throw new IllegalArgumentException("A named constraint is required to restore disabled or untrusted state");
		if (inline || Boolean.FALSE.equals(constraint.getEnforced())) {
			builder.alter().table().name(table(constraint), decorate).space()._add("NOCHECK CONSTRAINT ")
					.name(constraint.getName());
			result.add(new SqlOperation(builder.toString(), SqlType.ALTER, null, constraint));
		}
		if (inline && !Boolean.FALSE.equals(constraint.getEnforced())) {
			builder = (SqlServerSqlBuilder) builder.getDialect().createSqlBuilder();
			builder.alter().table().name(table(constraint), decorate).space()._add("CHECK CONSTRAINT ")
					.name(constraint.getName());
			result.add(new SqlOperation(builder.toString(), SqlType.ALTER, null, constraint));
		}
	}
}
