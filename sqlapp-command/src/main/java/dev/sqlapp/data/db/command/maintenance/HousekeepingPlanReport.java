package dev.sqlapp.data.db.command.maintenance;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingApplyResult;
import dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingPlanResult;
import dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingPlanResult.Entry;

/**
 * Formats housekeeping plan and apply results for JSON and console output.
 */
final class HousekeepingPlanReport {

	private HousekeepingPlanReport() {
	}

	static Map<String, Object> toMap(final HousekeepingPlanResult result) {
		final Map<String, Object> map = new LinkedHashMap<>();
		map.put("baseTime", result.baseTime().toString());
		map.put("cutoff", result.cutoff().toString());
		map.put("deleteCount", result.toDelete().size());
		map.put("keepCount", result.toKeep().size());
		map.put("entries", result.entries().stream().map(HousekeepingPlanReport::entryMap).toList());
		if (!result.problems().isEmpty()) {
			map.put("problems", result.problems());
		}
		return map;
	}

	static Map<String, Object> toApplyMap(final HousekeepingApplyResult result) {
		final Map<String, Object> map = new LinkedHashMap<>();
		map.put("status", result.status().name());
		map.put("deletedDirectories", result.deletedDirectories());
		map.put("keptCount", result.keptDirectories().size());
		if (!result.failedDirectories().isEmpty()) {
			map.put("failedDirectories", result.failedDirectories());
		}
		if (!result.problems().isEmpty()) {
			map.put("problems", result.problems());
		}
		return map;
	}

	static String toText(final HousekeepingPlanResult result) {
		final StringBuilder builder = new StringBuilder();
		builder.append("Housekeeping plan at ").append(result.baseTime()).append(" (cutoff ")
				.append(result.cutoff()).append("): delete ").append(result.toDelete().size()).append(", keep ")
				.append(result.toKeep().size()).append('\n');
		for (final Entry entry : result.entries()) {
			builder.append('[').append(entry.action()).append("] ").append(entry.directoryName());
			if (entry.keepReason() != null) {
				builder.append(" (").append(entry.keepReason()).append(')');
			}
			builder.append('\n');
		}
		for (final String problem : result.problems()) {
			builder.append("[WARN] ").append(problem).append('\n');
		}
		return builder.toString();
	}

	static String toApplyText(final HousekeepingApplyResult result) {
		final StringBuilder builder = new StringBuilder();
		builder.append("Housekeeping [").append(result.status()).append("]: deleted ")
				.append(result.deletedDirectories().size()).append(", kept ").append(result.keptDirectories().size());
		if (!result.failedDirectories().isEmpty()) {
			builder.append(", failed ").append(result.failedDirectories().size());
		}
		builder.append('\n');
		for (final String deleted : result.deletedDirectories()) {
			builder.append("  deleted ").append(deleted).append('\n');
		}
		for (final String failed : result.failedDirectories()) {
			builder.append("  failed ").append(failed).append('\n');
		}
		for (final String problem : result.problems()) {
			builder.append("  [WARN] ").append(problem).append('\n');
		}
		return builder.toString();
	}

	private static Map<String, Object> entryMap(final Entry entry) {
		final Map<String, Object> map = new LinkedHashMap<>();
		map.put("directory", entry.directoryName());
		if (entry.startedAt() != null) {
			map.put("startedAt", entry.startedAt().toString());
		}
		map.put("action", entry.action().name());
		if (entry.keepReason() != null) {
			map.put("keepReason", entry.keepReason().name());
		}
		return map;
	}
}
