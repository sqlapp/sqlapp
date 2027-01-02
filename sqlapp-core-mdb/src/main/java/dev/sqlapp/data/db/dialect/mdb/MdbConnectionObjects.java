/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mdb;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;

import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import io.github.spannm.jackcess.Database;
import io.github.spannm.jackcess.PropertyMap;
import net.ucanaccess.jdbc.UcanaccessConnection;

/**
 * Writes objects that UCanAccess has no SQL for, through the file that an open
 * UCanAccess connection uses. Like DDL, this is not undone by a rollback.
 */
public final class MdbConnectionObjects {

	private interface Work {
		void accept(Database database) throws IOException;
	}

	private MdbConnectionObjects() {
	}

	/**
	 * Creates a saved query. UCanAccess reads saved queries when it loads the file,
	 * so SQL can select from it after the file is opened again.
	 */
	public static void createSavedQuery(final Connection connection, final String name, final String query)
			throws SQLException {
		write(connection, "create the saved query " + name, database -> MdbSavedQuerySupport.create(database, name, query));
	}

	/** Drops a saved query. It is an error if the file does not have it. */
	public static void dropSavedQuery(final Connection connection, final String name) throws SQLException {
		write(connection, "drop the saved query " + name, database -> {
			if (!MdbSavedQuerySupport.drop(database, name)) {
				throw new IOException("Access saved query not found: " + name);
			}
		});
	}

	/**
	 * Stores the checks of the table and its columns as validation rules, and removes
	 * the rules that the model does not have. Existing rows are not checked.
	 */
	public static void writeValidationRules(final Connection connection, final Table table) throws SQLException {
		write(connection, "write the validation rules of " + table.getName(), database -> {
			final var target = database.getTable(table.getName());
			if (target == null) {
				throw new IOException("Access table not found: " + table.getName());
			}
			set(target.getProperties(), MdbJackcessSupport.tableValidationRule(table));
			for (final Column column : table.getColumns()) {
				set(target.getColumn(column.getName()).getProperties(), column.getCheck());
			}
			target.getProperties().save();
		});
	}

	private static void set(final PropertyMap properties, final String rule) {
		if (rule == null || rule.isBlank()) {
			properties.remove(PropertyMap.VALIDATION_RULE_PROP);
		} else {
			properties.put(PropertyMap.VALIDATION_RULE_PROP, rule);
		}
	}

	private static void write(final Connection connection, final String action, final Work work) throws SQLException {
		final UcanaccessConnection access;
		// UCanAccess delegates Wrapper methods to HSQLDB, even for its own class.
		if (connection instanceof UcanaccessConnection direct) {
			access = direct;
		} else if (connection.isWrapperFor(UcanaccessConnection.class)) {
			access = connection.unwrap(UcanaccessConnection.class);
		} else {
			throw new SQLException("Cannot " + action + ": not a UCanAccess connection");
		}
		synchronized (UcanaccessConnection.class) {
			try {
				final Database database = access.getDbIO();
				work.accept(database);
				database.flush();
			} catch (final IOException | RuntimeException e) {
				throw new SQLException("Cannot " + action + ": " + e.getMessage(), e);
			}
		}
	}
}
