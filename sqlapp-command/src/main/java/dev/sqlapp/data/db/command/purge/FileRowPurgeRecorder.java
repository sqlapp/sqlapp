package dev.sqlapp.data.db.command.purge;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.command.maintenance.MaintenanceRunFiles;
import dev.sqlapp.data.db.maintenance.MaintenanceRun;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeApplyResult;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeCutoff;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicyResult;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeRunRecorder;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableResult;

/**
 * Writes the records of a row purge apply into the run directory of the
 * maintenance apply: {@code rowPurge-<plan id>.json} for each table, written
 * as {@code STARTED} before the first batch and again when the table ends, and
 * a {@code rowPurge} section in {@code run.json}. The records hold no bind
 * value other than the cutoff, no password and no connection URL.
 */
public class FileRowPurgeRecorder implements RowPurgeRunRecorder {

	/** Prefix of the files of row purge in a run directory. */
	public static final String PREFIX = "rowPurge-";

	private final MaintenanceRunFiles files;

	private final Map<String, Map<String, Object>> tables = new LinkedHashMap<>();

	public FileRowPurgeRecorder(MaintenanceRunFiles files) {
		this.files = files;
	}

	@Override
	public void start(MaintenanceRun run) throws IOException {
		files.start(run);
	}

	@Override
	public void tableStarted(MaintenanceRun run, RowPurgePolicyResult plan, TableIdentity table,
			RowPurgeCutoff effectiveCutoff, RowPurgeCutoff approvedCutoff) throws IOException {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("kind", "rowPurge");
		map.put("runId", run.runId());
		map.put("policyId", plan.policy().id());
		map.put("status", "STARTED");
		map.put("planId", plan.planId());
		map.put("table", table(table));
		map.put("effectiveCutoff", RowPurgePlanReport.cutoff(effectiveCutoff));
		map.put("approvedCutoff", RowPurgePlanReport.cutoff(approvedCutoff));
		map.put("sqlTemplate", plan.sqlTemplate());
		tables.put(plan.policy().id(), map);
		map.put("file", fileName(plan.planId()));
		files.write(fileName(plan.planId()), map);
	}

	@Override
	public void tableFinished(MaintenanceRun run, RowPurgeTableResult result) throws IOException {
		Map<String, Object> map = tables.get(result.policyId());
		if (map == null) {
			// the table never started: its result is in run.json only
			return;
		}
		map.putAll(resultMap(result));
		files.write((String) map.get("file"), map);
	}

	@Override
	public void finish(RowPurgeApplyResult result) throws IOException {
		Map<String, Object> section = new LinkedHashMap<>();
		section.put("successful", result.isSuccessful());
		section.put("connectionState", result.connectionState().name());
		section.put("deletedRows", result.deletedRows());
		Map<String, Integer> summary = new LinkedHashMap<>();
		result.summary().forEach((k, v) -> summary.put(k.name(), v));
		section.put("summary", summary);
		List<Map<String, Object>> results = new ArrayList<>();
		for (RowPurgeTableResult table : result.results()) {
			results.add(resultMap(table));
		}
		section.put("results", results);
		files.updateRun(Map.of("rowPurge", section));
	}

	static Map<String, Object> resultMap(RowPurgeTableResult result) {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("policyId", result.policyId());
		map.put("status", result.status().name());
		map.put("table", table(result.table()));
		map.put("deletedRows", result.deletedRows());
		map.put("completedBatches", result.completedBatches());
		map.put("stopReason", result.stopReason() == null ? null : result.stopReason().name());
		map.put("deferredByLimit", result.deferredByLimit());
		map.put("remainingRowsMayExist", result.remainingRowsMayExist());
		map.put("elapsedMillis", result.elapsedMillis());
		map.put("liveCutoff", RowPurgePlanReport.cutoff(result.liveCutoff()));
		map.put("approvedCutoff", RowPurgePlanReport.cutoff(result.approvedCutoff()));
		map.put("effectiveCutoff", RowPurgePlanReport.cutoff(result.effectiveCutoff()));
		map.put("approvedPlanId", result.approvedPlanId());
		map.put("failureKind", result.failureKind() == null ? null : result.failureKind().name());
		map.put("sqlState", result.sqlState());
		map.put("message", result.message());
		List<Map<String, Object>> issues = new ArrayList<>();
		for (RowPurgePlanIssue issue : result.issues()) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("severity", issue.severity().name());
			m.put("code", issue.code().name());
			m.put("message", issue.message());
			issues.add(m);
		}
		map.put("issues", issues);
		return map;
	}

	private static Map<String, Object> table(TableIdentity table) {
		if (table == null) {
			return null;
		}
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("schema", table.schemaName());
		map.put("table", table.tableName());
		map.put("id", table.id());
		map.put("uid", table.uid());
		return map;
	}

	/** The plan ID is a hexadecimal hash, so it is a safe file name, unlike a policy ID. */
	private static String fileName(String planId) {
		return PREFIX + planId + ".json";
	}
}
