/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;

import dev.sqlapp.jdbc.bulk.migration.BulkMigrationCheckpoint;
import dev.sqlapp.jdbc.bulk.migration.BulkMigrationCheckpointStore;
import dev.sqlapp.jdbc.bulk.migration.TransactionalBulkMigrationCheckpointStore;

/** Injects a checkpoint write failure while retaining the target connection. */
public final class FailingTransactionalCheckpointStore implements TransactionalBulkMigrationCheckpointStore {
	private final Connection connection;
	private final BulkMigrationCheckpointStore delegate;

	public FailingTransactionalCheckpointStore(final Connection connection,
			final BulkMigrationCheckpointStore delegate) {
		this.connection = connection;
		this.delegate = delegate;
	}

	@Override
	public boolean participatesIn(final Connection candidate) {
		return connection == candidate;
	}

	@Override
	public Optional<BulkMigrationCheckpoint> load(final String migrationId) throws SQLException {
		return delegate.load(migrationId);
	}

	@Override
	public void save(final BulkMigrationCheckpoint checkpoint) throws SQLException {
		throw new SQLException("simulated checkpoint write failure");
	}

	@Override
	public void delete(final String migrationId) throws SQLException {
		delegate.delete(migrationId);
	}
}
