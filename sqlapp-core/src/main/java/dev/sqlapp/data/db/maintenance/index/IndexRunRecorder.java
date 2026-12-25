package dev.sqlapp.data.db.maintenance.index;

import java.io.IOException;
import java.util.List;

import dev.sqlapp.data.db.maintenance.MaintenanceRun;
import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * Keeps the record of an index apply. A start record that cannot be written
 * stops the table before any operation.
 */
public interface IndexRunRecorder {

	void start(MaintenanceRun run) throws IOException;

	/** Before the first operation on the table, with the live decisions. */
	void tableStarted(MaintenanceRun run, String policyId, TableIdentity table, List<IndexPlanItem> items)
			throws IOException;

	/** After the last operation on the table. */
	void tableFinished(MaintenanceRun run, String policyId, TableIdentity table, List<IndexItemResult> results)
			throws IOException;

	void finish(IndexApplyResult result) throws IOException;
}
