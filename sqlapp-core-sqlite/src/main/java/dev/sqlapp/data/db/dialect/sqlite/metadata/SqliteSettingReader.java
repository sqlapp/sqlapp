/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlite.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.SettingReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Setting;

/**
 * Reads the settings of SQLite, which are pragmas of the database file or of the
 * connection. Counters and pragmas that do something are not settings and are not
 * read. SQLite returns no row for a pragma that it does not know, so one fixed
 * list serves all versions. A pragma can only be read alone; the number of
 * statements does not depend on the database.
 */
public class SqliteSettingReader extends SettingReader {

	private static final List<String> NAMES = List.of("analysis_limit", "application_id", "auto_vacuum",
			"automatic_index", "busy_timeout", "cache_size", "cache_spill", "cell_size_check", "checkpoint_fullfsync",
			"defer_foreign_keys", "encoding", "foreign_keys", "fullfsync", "hard_heap_limit",
			"ignore_check_constraints", "journal_mode", "journal_size_limit", "legacy_alter_table", "locking_mode",
			"max_page_count", "mmap_size", "page_size", "query_only", "read_uncommitted", "recursive_triggers",
			"reverse_unordered_selects", "secure_delete", "soft_heap_limit", "synchronous", "temp_store", "threads",
			"trusted_schema", "user_version", "wal_autocheckpoint");

	protected SqliteSettingReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Setting> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<Setting> result = new ArrayList<>();
		try (var statement = connection.createStatement()) {
			for (final String name : NAMES) {
				try (var rows = statement.executeQuery("PRAGMA " + name)) {
					if (rows.next()) {
						result.add(new Setting(name).setValue(rows.getString(1)));
					}
				}
			}
		} catch (final SQLException e) {
			throw new RuntimeException(e);
		}
		return result;
	}
}
