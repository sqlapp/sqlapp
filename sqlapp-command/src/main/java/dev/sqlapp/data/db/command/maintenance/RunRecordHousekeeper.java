package dev.sqlapp.data.db.command.maintenance;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import dev.sqlapp.data.db.command.partition.FileRunRecorder;
import dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingApplyResult;
import dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingPlanResult;
import dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingPlanResult.Action;
import dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingPlanResult.Entry;
import dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingPlanResult.KeepReason;
import dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingPolicy;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiryResult;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Plans and applies local run-record housekeeping under {@code runDirectory}.
 */
public final class RunRecordHousekeeper {

	private static final JsonMapper MAPPER = JsonMapper.builder().build();

	private static final Set<String> DONE_STATUSES = Set.of(PartitionExpiryResult.Status.APPLIED.name(),
			PartitionExpiryResult.Status.VERIFIED_APPLIED.name());

	private static final Set<String> RESOLVED_INDEX_STATUSES = Set.of("APPLIED", "ABORTED");

	private RunRecordHousekeeper() {
	}

	/**
	 * Plans which run directories under {@code runsDirectory} can be deleted and
	 * which must be kept.
	 */
	public static HousekeepingPlanResult plan(final Path runsDirectory, final HousekeepingPolicy policy,
			final Instant baseTime) throws IOException {
		final Instant cutoff = policy.runRecords().keep().cutoff(baseTime);
		if (runsDirectory == null || !Files.isDirectory(runsDirectory)) {
			return new HousekeepingPlanResult(baseTime, cutoff, List.of(), List.of());
		}
		final List<Path> directories;
		try (Stream<Path> list = Files.list(runsDirectory)) {
			directories = list.filter(Files::isDirectory).sorted(Comparator.comparing(p -> p.getFileName().toString()))
					.toList();
		}
		final List<String> problems = new ArrayList<>();
		final List<ScannedRun> scanned = new ArrayList<>();
		for (final Path dir : directories) {
			scanned.add(scanRun(dir, problems));
		}

		// Sort chronologically (oldest first) for resolution tracking.
		scanned.sort(Comparator.comparing(ScannedRun::sortInstant).thenComparing(ScannedRun::name));

		// Latest N readable runs are always retained.
		final Set<String> latestNames = new HashSet<>();
		final int keepLatest = policy.runRecords().keepLatest();
		for (int i = scanned.size() - 1; i >= 0 && latestNames.size() < keepLatest; i--) {
			if (!scanned.get(i).unreadable()) {
				latestNames.add(scanned.get(i).name());
			}
		}

		// Track whether detached tables and paused index rebuilds are resolved by later runs.
		final Set<DetachedKey> droppedTables = new HashSet<>();
		final Map<IndexRebuildKey, Instant> resolvedRebuilds = new LinkedHashMap<>();
		for (final ScannedRun run : scanned) {
			droppedTables.addAll(run.droppedTables());
			for (final IndexRebuildKey resolved : run.resolvedRebuilds()) {
				resolvedRebuilds.merge(resolved, run.sortInstant(), (a, b) -> a.isAfter(b) ? a : b);
			}
		}

		final List<Entry> entries = new ArrayList<>();
		for (final ScannedRun run : scanned) {
			final KeepReason reason = keepReason(run, cutoff, latestNames, droppedTables, resolvedRebuilds);
			if (reason != null) {
				entries.add(new Entry(run.name(), run.startedAt(), Action.KEEP, reason));
			} else {
				entries.add(new Entry(run.name(), run.startedAt(), Action.DELETE, null));
			}
		}
		return new HousekeepingPlanResult(baseTime, cutoff, entries, problems);
	}

	/**
	 * Applies housekeeping according to {@code plan}. Oldest directories are
	 * deleted first. When {@code allowDelete} is {@code false} and deletions are
	 * planned, returns {@link HousekeepingApplyResult.Status#NOT_ALLOWED} without
	 * deleting anything.
	 */
	public static HousekeepingApplyResult apply(final Path runsDirectory, final HousekeepingPlanResult plan,
			final boolean allowDelete) {
		final List<Entry> toDelete = plan.toDelete();
		final List<String> kept = plan.toKeep().stream().map(Entry::directoryName).toList();
		if (toDelete.isEmpty()) {
			return new HousekeepingApplyResult(HousekeepingApplyResult.Status.NO_CHANGE, List.of(), kept, List.of(),
					plan.problems());
		}
		if (!allowDelete) {
			final List<String> allKept = plan.entries().stream().map(Entry::directoryName).toList();
			return new HousekeepingApplyResult(HousekeepingApplyResult.Status.NOT_ALLOWED, List.of(), allKept,
					List.of(), plan.problems());
		}
		final List<String> deleted = new ArrayList<>();
		final List<String> failed = new ArrayList<>();
		final List<String> problems = new ArrayList<>(plan.problems());
		for (final Entry entry : toDelete) {
			final Path target = runsDirectory.resolve(entry.directoryName());
			try {
				if (Files.exists(target)) {
					deleteRecursively(target);
				}
				deleted.add(entry.directoryName());
			} catch (final IOException e) {
				failed.add(entry.directoryName());
				problems.add("Failed to delete " + target + ": " + e.getMessage());
			}
		}
		final HousekeepingApplyResult.Status status = failed.isEmpty() ? HousekeepingApplyResult.Status.APPLIED
				: HousekeepingApplyResult.Status.FAILED;
		return new HousekeepingApplyResult(status, deleted, kept, failed, problems);
	}

	private static KeepReason keepReason(final ScannedRun run, final Instant cutoff, final Set<String> latestNames,
			final Set<DetachedKey> droppedTables, final Map<IndexRebuildKey, Instant> resolvedRebuilds) {
		if (run.unreadable()) {
			return KeepReason.UNREADABLE_RECORD;
		}
		if (!run.finished()) {
			return KeepReason.INCOMPLETE_RUN;
		}
		for (final DetachedKey detached : run.detachedTables()) {
			if (!droppedTables.contains(detached)) {
				return KeepReason.ACTIVE_DETACHED_TABLE;
			}
		}
		for (final PausedRebuild paused : run.pausedRebuilds()) {
			final Instant resolvedAt = resolvedRebuilds.get(paused.indexKey());
			if (resolvedAt == null || !resolvedAt.isAfter(run.sortInstant())) {
				return KeepReason.PAUSED_INDEX_REBUILD;
			}
		}
		if (latestNames.contains(run.name())) {
			return KeepReason.KEEP_LATEST;
		}
		if (run.startedAt() == null || !run.startedAt().isBefore(cutoff)) {
			return KeepReason.NEWER_THAN_KEEP;
		}
		return null;
	}

	private static ScannedRun scanRun(final Path dir, final List<String> problems) {
		final String name = dir.getFileName().toString();
		final Path runFile = dir.resolve("run.json");
		if (!Files.isRegularFile(runFile)) {
			problems.add(runFile + ": missing run.json");
			return ScannedRun.unreadable(name, fallbackInstant(dir));
		}
		final JsonNode runNode;
		try {
			runNode = MAPPER.readTree(Files.readString(runFile, StandardCharsets.UTF_8));
		} catch (final IOException | JacksonException e) {
			problems.add(runFile + ": " + e.getMessage());
			return ScannedRun.unreadable(name, fallbackInstant(dir));
		}
		final String startedAtText = runNode.path("startedAt").asString(null);
		Instant startedAt = null;
		if (startedAtText != null) {
			try {
				startedAt = Instant.parse(startedAtText);
			} catch (final DateTimeParseException e) {
				problems.add(runFile + ": invalid startedAt " + startedAtText);
				return ScannedRun.unreadable(name, fallbackInstant(dir));
			}
		}
		final boolean finished = "FINISHED".equals(runNode.path("status").asString(null));
		final String dbKey = databaseKey(runNode.path("database"));
		final Instant sortInstant = startedAt != null ? startedAt : fallbackInstant(dir);

		final List<DetachedKey> detachedTables = new ArrayList<>();
		final List<DetachedKey> droppedTables = new ArrayList<>();
		final List<PausedRebuild> pausedRebuilds = new ArrayList<>();
		final List<IndexRebuildKey> resolvedRebuilds = new ArrayList<>();
		boolean unreadable = false;

		final List<Path> jsonFiles;
		try (Stream<Path> list = Files.list(dir)) {
			jsonFiles = list.filter(f -> Files.isRegularFile(f) && f.getFileName().toString().endsWith(".json")
					&& !f.getFileName().toString().equals("run.json")).sorted().toList();
		} catch (final IOException e) {
			problems.add(dir + ": " + e.getMessage());
			return ScannedRun.unreadable(name, sortInstant);
		}

		for (final Path file : jsonFiles) {
			final String fileName = file.getFileName().toString();
			final JsonNode node;
			try {
				node = MAPPER.readTree(Files.readString(file, StandardCharsets.UTF_8));
			} catch (final IOException | JacksonException e) {
				problems.add(file + ": " + e.getMessage());
				unreadable = true;
				continue;
			}
			if (fileName.startsWith(FileIndexRecorder.PREFIX)) {
				collectIndexRecord(dbKey, node, pausedRebuilds, resolvedRebuilds);
			} else if (!fileName.startsWith("rowPurge-")) {
				collectPartitionRecord(dbKey, node, detachedTables, droppedTables);
			}
		}
		return new ScannedRun(name, startedAt, sortInstant, finished, unreadable, detachedTables, droppedTables,
				pausedRebuilds, resolvedRebuilds);
	}

	private static void collectIndexRecord(final String dbKey, final JsonNode node,
			final List<PausedRebuild> pausedRebuilds, final List<IndexRebuildKey> resolvedRebuilds) {
		for (final JsonNode result : node.path("results")) {
			if (!result.path("tableId").canConvertToLong() || !result.path("indexId").canConvertToInt()) {
				continue;
			}
			final IndexRebuildKey key = new IndexRebuildKey(dbKey, result.path("tableId").asLong(),
					result.path("indexId").asInt());
			final JsonNode paused = result.path("pausedRebuild");
			final String status = result.path("status").asString(null);
			if (paused.isObject()) {
				pausedRebuilds.add(new PausedRebuild(key, paused.path("startTime").asString("")));
			} else if (status != null && RESOLVED_INDEX_STATUSES.contains(status)) {
				resolvedRebuilds.add(key);
			}
		}
	}

	private static void collectPartitionRecord(final String dbKey, final JsonNode node,
			final List<DetachedKey> detachedTables, final List<DetachedKey> droppedTables) {
		collectDetaches(dbKey, node.path("expiry"), detachedTables);
		collectRecoveryDetach(dbKey, node.path("recovery"), detachedTables);
		collectDrops(dbKey, node.path("drop"), droppedTables);
	}

	private static void collectDetaches(final String dbKey, final JsonNode expiry,
			final List<DetachedKey> detachedTables) {
		if (!expiry.isObject() || !expiry.path("targets").isArray() || !expiry.path("parentId").canConvertToLong()) {
			return;
		}
		final long parentId = expiry.path("parentId").asLong();
		final String status = expiry.path("status").asString(null);
		final Map<Long, String> outcomes = outcomeStatuses(expiry.path("outcomes"));
		for (final JsonNode target : expiry.path("targets")) {
			final String targetKey = targetKey(target);
			if (targetKey == null) {
				continue;
			}
			final long id = target.path("id").asLong(0L);
			final String effective = outcomes.getOrDefault(id, status);
			if (effective == null || DONE_STATUSES.contains(effective) || "STARTED".equals(effective)
					|| "COMMIT_UNCERTAIN".equals(effective)) {
				detachedTables.add(new DetachedKey(dbKey, parentId, targetKey));
			}
		}
	}

	private static void collectRecoveryDetach(final String dbKey, final JsonNode recovery,
			final List<DetachedKey> detachedTables) {
		if (!recovery.isObject() || !recovery.path("target").isObject()
				|| !recovery.path("parentId").canConvertToLong()) {
			return;
		}
		final long parentId = recovery.path("parentId").asLong();
		final String status = recovery.path("status").asString(null);
		final String targetKey = targetKey(recovery.path("target"));
		if (targetKey != null && (status == null || DONE_STATUSES.contains(status) || "STARTED".equals(status)
				|| "COMMIT_UNCERTAIN".equals(status))) {
			detachedTables.add(new DetachedKey(dbKey, parentId, targetKey));
		}
	}

	private static void collectDrops(final String dbKey, final JsonNode drop, final List<DetachedKey> droppedTables) {
		if (!drop.isObject() || !drop.path("targets").isArray() || !drop.path("parentId").canConvertToLong()) {
			return;
		}
		final long parentId = drop.path("parentId").asLong();
		final String status = drop.path("status").asString(null);
		final Map<Long, String> outcomes = outcomeStatuses(drop.path("outcomes"));
		for (final JsonNode target : drop.path("targets")) {
			final String targetKey = targetKey(target);
			if (targetKey == null) {
				continue;
			}
			final long id = target.path("id").asLong(0L);
			final String effective = outcomes.getOrDefault(id, status);
			if (effective != null && DONE_STATUSES.contains(effective)) {
				droppedTables.add(new DetachedKey(dbKey, parentId, targetKey));
			}
		}
	}

	private static Map<Long, String> outcomeStatuses(final JsonNode outcomes) {
		final Map<Long, String> map = new LinkedHashMap<>();
		if (outcomes.isArray()) {
			for (final JsonNode outcome : outcomes) {
				if (outcome.path("id").canConvertToLong()) {
					map.put(outcome.path("id").asLong(), outcome.path("status").asString(null));
				}
			}
		}
		return map;
	}

	private static String targetKey(final JsonNode target) {
		if (target.path("id").canConvertToLong()) {
			final long id = target.path("id").asLong();
			if (id != 0L) {
				return "id:" + id;
			}
		}
		final String name = target.path("name").asString(null);
		if (name == null) {
			return null;
		}
		final String schema = target.path("schemaName").asString("");
		return "name:" + schema + "." + name;
	}

	private static String databaseKey(final JsonNode database) {
		return database.path("systemIdentifier").asString("") + "|" + database.path("databaseId").asString("") + "|"
				+ database.path("databaseName").asString("");
	}

	private static Instant fallbackInstant(final Path dir) {
		try {
			return Files.getLastModifiedTime(dir).toInstant();
		} catch (final IOException e) {
			return Instant.EPOCH;
		}
	}

	private static void deleteRecursively(final Path root) throws IOException {
		Files.walkFileTree(root, new SimpleFileVisitor<>() {
			@Override
			public FileVisitResult visitFile(final Path file, final BasicFileAttributes attrs) throws IOException {
				Files.deleteIfExists(file);
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult postVisitDirectory(final Path dir, final IOException exc) throws IOException {
				if (exc != null) {
					throw exc;
				}
				Files.deleteIfExists(dir);
				return FileVisitResult.CONTINUE;
			}
		});
	}

	private record DetachedKey(String databaseKey, long parentId, String targetKey) {
	}

	private record IndexRebuildKey(String databaseKey, long tableId, int indexId) {
	}

	private record PausedRebuild(IndexRebuildKey indexKey, String startTime) {
	}

	private record ScannedRun(String name, Instant startedAt, Instant sortInstant, boolean finished, boolean unreadable,
			List<DetachedKey> detachedTables, List<DetachedKey> droppedTables, List<PausedRebuild> pausedRebuilds,
			List<IndexRebuildKey> resolvedRebuilds) {

		private static ScannedRun unreadable(final String name, final Instant sortInstant) {
			return new ScannedRun(name, null, sortInstant, false, true, List.of(), List.of(), List.of(), List.of());
		}
	}
}
