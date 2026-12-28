/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.metadata;

import java.sql.SQLException;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.metadata.MySqlTriggerReader;
import dev.sqlapp.data.schemas.Trigger;
import dev.sqlapp.jdbc.ExResultSet;

/**
 * Reads OceanBase trigger bodies.
 * <p>
 * OceanBase 4.x stores the whole trigger header in
 * {@code INFORMATION_SCHEMA.TRIGGERS.ACTION_STATEMENT}, for example
 * {@code trigger t before insert on tab for each row set NEW.c = 1}, where
 * MySQL stores only the body. The header is removed so that the modeled
 * statement can recreate the trigger with the MySQL trigger factory.
 */
public class OceanBaseMySqlTriggerReader extends MySqlTriggerReader {
	private static final String IDENTIFIER = "(?:`(?:[^`]|``)+`|[\\p{L}\\p{N}_$]+)";
	private static final String QUALIFIED = IDENTIFIER + "(?:\\s*\\.\\s*" + IDENTIFIER + ")?";
	private static final Pattern HEADER = Pattern.compile("^\\s*trigger\\s+" + QUALIFIED
			+ "\\s+(?:before|after)\\s+(?:insert|update|delete)\\s+on\\s+" + QUALIFIED
			+ "\\s+for\\s+each\\s+row(?:\\s+(?:follows|precedes)\\s+" + IDENTIFIER + ")?\\s+",
			Pattern.CASE_INSENSITIVE);
	private static final Pattern STARTS_WITH_TRIGGER = Pattern.compile("^\\s*trigger\\s", Pattern.CASE_INSENSITIVE);

	/**
	 * Creates the reader.
	 *
	 * @param dialect OceanBase MySQL-mode dialect
	 */
	protected OceanBaseMySqlTriggerReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected Trigger createTrigger(final ExResultSet rs) throws SQLException {
		final Trigger trigger = super.createTrigger(rs);
		if (trigger.getStatement() != null && !trigger.getStatement().isEmpty()) {
			trigger.setStatement(body(trigger.getName(), String.join("\n", trigger.getStatement())));
		}
		return trigger;
	}

	/**
	 * Removes the OceanBase trigger header from an action statement.
	 *
	 * @param name      trigger name, for the error message
	 * @param statement {@code ACTION_STATEMENT} as read
	 * @return the trigger body
	 * @throws IllegalStateException when the statement starts with an
	 *                               unrecognized trigger header
	 */
	static String body(final String name, final String statement) {
		final var matcher = HEADER.matcher(statement);
		if (matcher.find()) {
			return statement.substring(matcher.end());
		}
		if (STARTS_WITH_TRIGGER.matcher(statement).find()) {
			throw new IllegalStateException("Unrecognized OceanBase trigger header for " + name + ": " + statement);
		}
		return statement;
	}
}
