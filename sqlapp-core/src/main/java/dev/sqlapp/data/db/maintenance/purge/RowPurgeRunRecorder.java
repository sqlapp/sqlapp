package dev.sqlapp.data.db.maintenance.purge;

import java.io.IOException;

import dev.sqlapp.data.db.maintenance.MaintenanceRun;
import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * Keeps the record of a row purge apply. A start record that cannot be written
 * stops the deletion before its first batch; a result that cannot be written is
 * reported apart from the rows deleted.
 */
public interface RowPurgeRunRecorder {

	/** Records that the run started. Nothing is deleted when it fails. */
	void start(MaintenanceRun run) throws IOException;

	/**
	 * Records that the batches of a table are about to run, with the plan under the
	 * run lock and the cutoff they delete with. No batch runs when it fails.
	 */
	void tableStarted(MaintenanceRun run, RowPurgePolicyResult plan, TableIdentity table,
			RowPurgeCutoff effectiveCutoff, RowPurgeCutoff approvedCutoff) throws IOException;

	/** Records the result of a table. */
	void tableFinished(MaintenanceRun run, RowPurgeTableResult result) throws IOException;

	/** Records the result of the run. */
	void finish(RowPurgeApplyResult result) throws IOException;
}
