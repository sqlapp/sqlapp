/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.migration.bulk;

import java.util.Objects;

import dev.sqlapp.jdbc.bulk.migration.ChunkedBulkMigrationListener;
import dev.sqlapp.jdbc.bulk.migration.ChunkedBulkMigrationProgress;

/** Refreshes an operational report after each checkpoint-durable chunk. */
public final class BulkMigrationOperationalReportChunkListener implements ChunkedBulkMigrationListener {
	private final BulkMigrationOperationalReportJobListener reportListener;

	public BulkMigrationOperationalReportChunkListener(final BulkMigrationOperationalReportJobListener reportListener) {
		this.reportListener = Objects.requireNonNull(reportListener, "reportListener");
	}

	@Override
	public void onChunkCompleted(final ChunkedBulkMigrationProgress progress) {
		reportListener.refreshAfterChunk(progress);
	}
}
