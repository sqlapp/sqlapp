/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mdb.sql;

import java.util.Objects;
import java.util.StringJoiner;

import dev.sqlapp.data.db.dialect.mdb.MdbConnectionObjects;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.CommonUtils;

/**
 * Validation rules, the CHECK of Access. UCanAccess forgets a CHECK in DDL when the
 * file is closed, and a rule such as {@code >0} is no SQL condition. The operation is
 * therefore a comment in a script and writes the rules when sqlapp executes it.
 */
final class MdbValidationRules {
	private MdbValidationRules() {
	}

	/** The operation that gives a table its rules, or null when they stay the same. */
	static SqlOperation operation(final Table original, final Table table) {
		final String before = original == null ? "" : text(original);
		final String after = text(table);
		if (Objects.equals(before, after)) {
			return null;
		}
		return new SqlOperation("-- Validation rules of " + table.getName() + ", not available in SQL: "
				+ (after.isEmpty() ? "none" : after), SqlType.COMMENT, table)
				.setDirectExecution(connection -> MdbConnectionObjects.writeValidationRules(connection, table));
	}

	private static String text(final Table table) {
		final StringJoiner text = new StringJoiner("; ");
		for (final CheckConstraint check : table.getConstraints().getCheckConstraints()) {
			text.add(check.getExpression());
		}
		for (final Column column : table.getColumns()) {
			if (!CommonUtils.isEmpty(column.getCheck())) {
				text.add(column.getName() + ": " + column.getCheck());
			}
		}
		return text.toString().replaceAll("\\R", " ");
	}
}
