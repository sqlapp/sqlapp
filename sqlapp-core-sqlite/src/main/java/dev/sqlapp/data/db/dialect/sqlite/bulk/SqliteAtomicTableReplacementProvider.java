/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlite.bulk;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.sqlite.Sqlite;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.migration.AtomicTableReplacementProvider;

/**
 * SQLite staged replacement with DELETE and INSERT in one transaction. SQLite has
 * one writer for a database, so the transaction takes the write lock before it
 * reads anything and no other connection can change a table until the commit.
 * <p>
 * The replacement reads the staging tables on a second connection. Only the
 * write-ahead log lets a transaction commit while another one reads, so
 * {@code journal_mode = WAL} is required, which also lets readers see the old
 * rows until the commit.
 * </p>
 */
public final class SqliteAtomicTableReplacementProvider implements AtomicTableReplacementProvider {
	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof Sqlite;
	}

	@Override
	public void validate(final Connection connection) throws SQLException {
		try (var statement = connection.createStatement(); var rows = statement.executeQuery("PRAGMA main.journal_mode")) {
			final String mode = rows.next() ? rows.getString(1) : null;
			if (!"wal".equalsIgnoreCase(mode)) {
				throw new IllegalArgumentException("SQLite staged replacement requires a database file with"
						+ " journal_mode = WAL, because it reads the staging tables while it commits; this database has "
						+ mode + ". Run PRAGMA journal_mode = WAL once; the file keeps it.");
			}
		}
	}

	@Override
	public void validateTables(final Connection connection, final List<Table> tables) throws SQLException {
		if (tables.isEmpty()) {
			return;
		}
		final Map<String, Set<String>> schemas = new HashMap<>();
		for (final Table table : tables) {
			schemas.computeIfAbsent(schema(table), key -> new HashSet<>());
		}
		final Set<String> triggers = new HashSet<>();
		for (final var entry : schemas.entrySet()) {
			// TEMP triggers of this connection are not in the catalog of the database
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT type, lower(tbl_name), sql FROM " + quote(entry.getKey())
							+ ".sqlite_master WHERE type IN ('table', 'trigger') UNION ALL"
							+ " SELECT type, lower(tbl_name), NULL FROM sqlite_temp_master WHERE type = 'trigger'")) {
				while (rows.next()) {
					if ("trigger".equals(rows.getString(1))) {
						triggers.add(entry.getKey() + "." + rows.getString(2));
					} else if (!String.valueOf(rows.getString(3)).stripLeading().toUpperCase(Locale.ROOT)
							.startsWith("CREATE VIRTUAL")) {
						entry.getValue().add(rows.getString(2));
					}
				}
			}
		}
		for (final Table table : tables) {
			final String name = table.getName().toLowerCase(Locale.ROOT);
			final String reason = !schemas.get(schema(table)).contains(name) ? "it is not an ordinary table."
					: triggers.contains(schema(table) + "." + name) ? "it has a trigger." : null;
			if (reason != null) {
				throw new IllegalArgumentException("SQLite staged replacement cannot replace " + schema(table) + "."
						+ table.getName() + ": " + reason);
			}
		}
	}

	/** A DELETE of no row: it takes the write lock of the database. */
	@Override
	public List<String> lockSql(final Dialect dialect, final List<Table> tables) {
		return tables.stream().collect(java.util.stream.Collectors.toMap(SqliteAtomicTableReplacementProvider::schema,
				table -> "DELETE FROM " + quote(schema(table)) + "." + quote(table.getName()) + " WHERE 0",
				(first, second) -> first, java.util.TreeMap::new)).values().stream().toList();
	}

	/** SQLite accepts an alias in DELETE only with AS. */
	@Override
	public String deleteFrom(final String table, final String alias) {
		return "DELETE FROM " + table + " AS " + alias;
	}

	private static String schema(final Table table) {
		return table.getSchemaName() == null ? "main" : table.getSchemaName().toLowerCase(Locale.ROOT);
	}

	private static String quote(final String name) {
		return "\"" + name.replace("\"", "\"\"") + "\"";
	}
}
