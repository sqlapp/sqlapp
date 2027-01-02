package dev.sqlapp.data.db.command.maintenance;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.maintenance.MaintenanceRun;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsApplyResult;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsItemResult;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPlanItem;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsRunRecorder;

/**
 * Writes the records of a statistics maintenance apply into the run directory
 * of the maintenance apply: {@code statistics-<table id>.json} for each table
 * with stale statistics, written as {@code STARTED} with the decisions before
 * the first update and again with the results when the table ends, and a
 * {@code statistics} section in {@code run.json}.
 */
public class FileStatisticsRecorder implements StatisticsRunRecorder {

	/** Prefix of the files of statistics maintenance in a run directory. */
	public static final String PREFIX = "statistics-";

	private final MaintenanceRunFiles files;

	private final Map<Long, Map<String, Object>> tables = new LinkedHashMap<>();

	public FileStatisticsRecorder(MaintenanceRunFiles files) {
		this.files = files;
	}

	@Override
	public void start(MaintenanceRun run) throws IOException {
		files.start(run);
	}

	@Override
	public void tableStarted(MaintenanceRun run, String policyId, TableIdentity table, List<StatisticsPlanItem> items)
			throws IOException {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("kind", "statistics");
		map.put("runId", run.runId());
		map.put("policyId", policyId);
		map.put("status", "STARTED");
		map.put("table", table.schemaName() + "." + table.tableName());
		map.put("tableId", table.id());
		map.put("items", items.stream().map(StatisticsPlanReport::item).toList());
		tables.put(table.id(), map);
		files.write(fileName(table), map);
	}

	@Override
	public void tableFinished(MaintenanceRun run, String policyId, TableIdentity table,
			List<StatisticsItemResult> results) throws IOException {
		Map<String, Object> map = tables.get(table.id());
		if (map == null) {
			return;
		}
		map.put("status", "FINISHED");
		map.put("results", results.stream().map(StatisticsPlanReport::result).toList());
		files.write(fileName(table), map);
	}

	@Override
	public void finish(StatisticsApplyResult result) throws IOException {
		Map<String, Object> section = new LinkedHashMap<>();
		section.put("successful", result.isSuccessful());
		Map<String, Integer> summary = new LinkedHashMap<>();
		result.summary().forEach((k, v) -> summary.put(k.name(), v));
		section.put("summary", summary);
		section.put("results", result.results().stream().map(StatisticsPlanReport::result).toList());
		files.updateRun(Map.of("statistics", section));
	}

	/** Table IDs are numbers, so the name is safe, unlike a table name. */
	private static String fileName(TableIdentity table) {
		return PREFIX + table.id() + ".json";
	}
}
