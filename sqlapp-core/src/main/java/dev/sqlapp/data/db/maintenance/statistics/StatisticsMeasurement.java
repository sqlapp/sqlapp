package dev.sqlapp.data.db.maintenance.statistics;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * The state of one statistics object, read by the dialect.
 *
 * @param schemaName         schema of the table
 * @param tableName          table
 * @param tableId            ID of the table
 * @param name               name of the statistics, or {@code null} when the
 *                           database updates all statistics of a table together
 * @param statisticsId       ID of the statistics in the table
 * @param tableRows          rows of the table now, or -1 when unknown
 * @param rows               rows of the table at the last update, or
 *                           {@code null} when never updated
 * @param modifications      rows modified since the last update, {@code null} when
 *                           never updated, or -1 when the database knows only that
 *                           all rows may have been replaced
 * @param lastUpdated        last update in the time of the server, or
 *                           {@code null} when never updated
 * @param age                time since the last update by the clock of the
 *                           server, or {@code null} when never updated
 * @param autoUpdateDisabled the server does not update them by itself; an update
 *                           keeps this setting
 * @param exclusion          why they are never maintained, or {@code null}
 * @param problem            why they cannot be measured, or {@code null}
 */
public record StatisticsMeasurement(String schemaName, String tableName, long tableId, String name, int statisticsId,
		long tableRows, Long rows, Long modifications, LocalDateTime lastUpdated, Duration age,
		boolean autoUpdateDisabled, String exclusion, String problem) {

	public StatisticsMeasurement {
		Objects.requireNonNull(tableName, "tableName");
	}

	/** @return the key in plans: {@code schema.table.statistics}, or {@code schema.table} without a name */
	public String key() {
		return schemaName + "." + tableName + (name == null ? "" : "." + name);
	}
}
