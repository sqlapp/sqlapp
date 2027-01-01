package dev.sqlapp.data.db.maintenance.statistics;

import java.io.IOException;
import java.util.List;

import dev.sqlapp.data.db.maintenance.MaintenanceRun;
import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * Keeps the record of a statistics apply. A start record that cannot be written
 * stops the table before any update.
 */
public interface StatisticsRunRecorder {

	void start(MaintenanceRun run) throws IOException;

	/** Before the first update of the table, with the live decisions. */
	void tableStarted(MaintenanceRun run, String policyId, TableIdentity table, List<StatisticsPlanItem> items)
			throws IOException;

	/** After the last update of the table. */
	void tableFinished(MaintenanceRun run, String policyId, TableIdentity table, List<StatisticsItemResult> results)
			throws IOException;

	void finish(StatisticsApplyResult result) throws IOException;
}
