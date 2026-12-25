/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.migration.bulk;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;

import dev.sqlapp.jdbc.bulk.migration.BulkMigrationJobLeaseManager;
import dev.sqlapp.jdbc.bulk.migration.BulkMigrationJobLeaseStore;
import dev.sqlapp.jdbc.bulk.migration.JdbcBulkMigrationJobLeaseStore;

/**
 * Creates a lease manager from the validated database-or-file configuration.
 */
public final class BulkMigrationJobLeaseManagerFactory {
	private BulkMigrationJobLeaseManagerFactory() {
	}

	public static BulkMigrationJobLeaseManager create(final Connection leaseConnection,
			final BulkMigrationJobLeaseConfiguration configuration) throws SQLException {
		Objects.requireNonNull(configuration, "configuration");
		final BulkMigrationJobLeaseStore store = switch (configuration.mode()) {
		case DATABASE -> new JdbcBulkMigrationJobLeaseStore(
				Objects.requireNonNull(leaseConnection, "leaseConnection is required for DATABASE lease mode"),
				configuration.tableName());
		case FILE -> new FileBulkMigrationJobLeaseStore(configuration.directory());
		};
		return new BulkMigrationJobLeaseManager(store, configuration.ownerId(), configuration.duration());
	}
}
