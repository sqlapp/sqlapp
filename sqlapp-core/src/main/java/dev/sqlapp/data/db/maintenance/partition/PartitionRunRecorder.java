package dev.sqlapp.data.db.maintenance.partition;

import java.io.IOException;
import java.util.List;

import dev.sqlapp.data.db.maintenance.MaintenanceRun;
import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * Keeps the record of an apply. A record that cannot be written stops the apply
 * before any DDL; a record that cannot be written after a commit is reported
 * apart from the result in the database.
 */
public interface PartitionRunRecorder {

	/**
	 * Records that the run started. Nothing is applied when it fails.
	 */
	void start(MaintenanceRun run) throws IOException;

	/**
	 * Records that the DDL of a table is about to run. The DDL does not run when it
	 * fails.
	 */
	void parentStarted(MaintenanceRun run, PartitionPolicyResult plan, TableIdentity parent) throws IOException;

	/**
	 * Records that the expiry operations of a table are about to run, with the
	 * tables they are for as found under the run lock. The DDL does not run when it
	 * fails.
	 */
	void expiryStarted(MaintenanceRun run, PartitionPolicyResult plan, TableIdentity parent, List<DetachTarget> targets)
			throws IOException;

	/**
	 * Records that a pending detach is about to be finished, with the start records
	 * it was matched with. The DDL does not run when it fails.
	 */
	void recoveryStarted(MaintenanceRun run, PartitionPolicyResult plan, TableIdentity parent, DetachTarget target,
			List<PartitionDetachRecords.StartedDetach> matched) throws IOException;

	/**
	 * A partition about to be detached, dropped or moved.
	 *
	 * @param schemaName schema of the partition
	 * @param name       partition name or identifier
	 * @param id         numeric identifier of the partition (PostgreSQL OID, or
	 *                   {@code 0} when not applicable)
	 * @param lower      typed lower bound, see
	 *                   {@link PartitionApprovedPlan#canonical}
	 * @param upper      typed upper bound
	 * @param snapshot   optional pre-execution partition snapshot (for example
	 *                   ClickHouse active part names and {@code max_block_number}),
	 *                   or {@code null}
	 */
	record DetachTarget(String schemaName, String name, long id, String lower, String upper, String snapshot) {
		public DetachTarget(String schemaName, String name, long id, String lower, String upper) {
			this(schemaName, name, id, lower, upper, null);
		}
	}

	/**
	 * Records that a detached table is about to be archived or dropped, after it
	 * was checked under the locks. The DDL does not run when it fails.
	 *
	 * @param result    result of the table so far: its creation, expiry and the
	 *                  finish of a pending detach, with the plan
	 * @param operation the archive or drop
	 */
	void retireStarted(MaintenanceRun run, PartitionParentApplyResult result, TableIdentity parent,
			PartitionRetirement.Operation operation) throws IOException;

	/**
	 * Records the result of a table, with its expiry operations.
	 */
	void parentFinished(MaintenanceRun run, PartitionParentApplyResult result) throws IOException;

	/**
	 * Records the result of the run.
	 */
	void finish(PartitionApplyResult result) throws IOException;
}
