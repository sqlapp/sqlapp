package dev.sqlapp.data.db.maintenance;

import java.time.Instant;

/**
 * A run of database maintenance.
 *
 * @param runId     identifier of the run, unique for each run
 * @param startedAt time the run started
 * @param baseTime  time the policies are planned for
 * @param identity  database the run talks to
 */
public record MaintenanceRun(String runId, Instant startedAt, Instant baseTime, DatabaseIdentity identity) {
}
