package dev.sqlapp.data.db.command.maintenance;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.MaintenanceRun;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.index.IndexApplyOptions;
import dev.sqlapp.data.db.maintenance.index.IndexApplyResult;
import dev.sqlapp.data.db.maintenance.index.IndexItemResult;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexRunRecorder;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes the records of an index maintenance apply into the run directory of
 * the maintenance apply: {@code indexes-<table id>.json} for each table,
 * written as {@code STARTED} with the decided operations before the first
 * statement and again with the results when the table ends, and an
 * {@code indexes} section in {@code run.json}.
 * <p>
 * A resumable rebuild that pauses is recorded with the start time the server
 * gives it; {@link #ownPausedRebuilds} reads these back, so that a later run
 * resumes or aborts only the rebuilds that sqlapp started. A rebuild whose run
 * ended without a record of its pause, such as after a crash, is treated as not
 * started by sqlapp: it is reported and left alone.
 * </p>
 */
public class FileIndexRecorder implements IndexRunRecorder {

	/** Prefix of the files of index maintenance in a run directory. */
	public static final String PREFIX = "indexes-";

	private static final JsonMapper MAPPER = JsonMapper.builder().build();

	private final MaintenanceRunFiles files;

	private final Map<Long, Map<String, Object>> tables = new LinkedHashMap<>();

	public FileIndexRecorder(MaintenanceRunFiles files) {
		this.files = files;
	}

	@Override
	public void start(MaintenanceRun run) throws IOException {
		files.start(run);
	}

	@Override
	public void tableStarted(MaintenanceRun run, String policyId, TableIdentity table, List<IndexPlanItem> items)
			throws IOException {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("kind", "indexes");
		map.put("runId", run.runId());
		map.put("policyId", policyId);
		map.put("status", "STARTED");
		map.put("table", table.schemaName() + "." + table.tableName());
		map.put("tableId", table.id());
		map.put("items", items.stream().map(IndexPlanReport::item).toList());
		tables.put(table.id(), map);
		files.write(fileName(table), map);
	}

	@Override
	public void tableFinished(MaintenanceRun run, String policyId, TableIdentity table,
			List<IndexItemResult> results) throws IOException {
		Map<String, Object> map = tables.get(table.id());
		if (map == null) {
			return;
		}
		map.put("status", "FINISHED");
		map.put("results", results.stream().map(IndexPlanReport::result).toList());
		files.write(fileName(table), map);
	}

	@Override
	public void finish(IndexApplyResult result) throws IOException {
		Map<String, Object> section = new LinkedHashMap<>();
		section.put("successful", result.isSuccessful());
		Map<String, Integer> summary = new LinkedHashMap<>();
		result.summary().forEach((k, v) -> summary.put(k.name(), v));
		section.put("summary", summary);
		section.put("results", result.results().stream().map(IndexPlanReport::result).toList());
		files.updateRun(Map.of("indexes", section));
	}

	/** Table IDs are numbers, so the name is safe, unlike a table name. */
	private static String fileName(TableIdentity table) {
		return PREFIX + table.id() + ".json";
	}

	/**
	 * Reads the paused resumable rebuilds that earlier runs on the same database
	 * recorded, as {@link IndexApplyOptions#pausedKey} values.
	 *
	 * @param runsDirectory the runs directory; missing means none
	 * @param identity      the database
	 * @param problems      receives the files that cannot be read
	 */
	public static Set<String> ownPausedRebuilds(Path runsDirectory, DatabaseIdentity identity, List<String> problems)
			throws IOException {
		Set<String> keys = new HashSet<>();
		if (runsDirectory == null || !Files.isDirectory(runsDirectory) || identity.systemIdentifier() == null
				|| identity.databaseId() == null || identity.databaseName() == null) {
			return keys;
		}
		List<Path> runs;
		try (java.util.stream.Stream<Path> list = Files.list(runsDirectory)) {
			runs = list.filter(Files::isDirectory).sorted().toList();
		}
		for (Path run : runs) {
			Path runFile = run.resolve("run.json");
			if (!Files.isRegularFile(runFile)) {
				continue;
			}
			JsonNode database;
			try {
				database = MAPPER.readTree(Files.readString(runFile, StandardCharsets.UTF_8)).path("database");
			} catch (IOException | JacksonException e) {
				problems.add(runFile + ": " + e.getMessage());
				continue;
			}
			if (!identity.systemIdentifier().equals(database.path("systemIdentifier").asString(null))
					|| !identity.databaseId().equals(database.path("databaseId").asString(null))
					|| !identity.databaseName().equals(database.path("databaseName").asString(null))) {
				continue;
			}
			List<Path> records;
			try (java.util.stream.Stream<Path> list = Files.list(run)) {
				records = list.filter(f -> f.getFileName().toString().startsWith(PREFIX)
						&& f.getFileName().toString().endsWith(".json")).sorted().toList();
			}
			for (Path record : records) {
				try {
					JsonNode node = MAPPER.readTree(Files.readString(record, StandardCharsets.UTF_8));
					for (JsonNode result : node.path("results")) {
						JsonNode paused = result.path("pausedRebuild");
						if (paused.isObject() && result.path("tableId").canConvertToLong()
								&& result.path("indexId").canConvertToInt()) {
							keys.add(IndexApplyOptions.pausedKey(result.path("tableId").asLong(),
									result.path("indexId").asInt(),
									Instant.parse(paused.path("startTime").asString())));
						}
					}
				} catch (IOException | JacksonException | DateTimeParseException e) {
					problems.add(record + ": " + e.getMessage());
				}
			}
		}
		return keys;
	}

	/** @return the results to list: everything except unchanged and excluded indexes */
	static List<IndexItemResult> notable(List<IndexItemResult> results) {
		List<IndexItemResult> list = new ArrayList<>();
		for (IndexItemResult r : results) {
			if (r.status() != IndexItemResult.Status.NO_CHANGE && r.status() != IndexItemResult.Status.EXCLUDED) {
				list.add(r);
			}
		}
		return list;
	}
}
