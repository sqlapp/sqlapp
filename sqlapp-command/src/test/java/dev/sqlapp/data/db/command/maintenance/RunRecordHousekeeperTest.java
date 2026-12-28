package dev.sqlapp.data.db.command.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingApplyResult;
import dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingPlanResult;
import dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingPlanResult.Action;
import dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingPlanResult.KeepReason;
import dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingPolicy;
import dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingPolicy.Keep;
import dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingPolicy.RunRecords;

class RunRecordHousekeeperTest {

	@TempDir
	Path runsDir;

	private static final Instant BASE = Instant.parse("2026-12-26T00:00:00Z");

	@Test
	void keepsNewerLatestIncompleteUnreadableActiveDetachAndPausedRebuild() throws Exception {
		// 1. Old finished run -> DELETE
		writeRun("20260101T000000Z-old-1", "2026-01-01T00:00:00Z", "FINISHED");
		// 2. Old incomplete run -> KEEP (INCOMPLETE_RUN)
		writeRun("20260102T000000Z-incomplete", "2026-01-02T00:00:00Z", "STARTED");
		// 3. Unreadable run.json -> KEEP (UNREADABLE_RECORD)
		Path bad = Files.createDirectory(runsDir.resolve("20260103T000000Z-bad"));
		Files.writeString(bad.resolve("run.json"), "{not-json", StandardCharsets.UTF_8);
		// 4. Old run with active detached table (not dropped yet) -> KEEP (ACTIVE_DETACHED_TABLE)
		Path activeDetach = writeRun("20260104T000000Z-detach-active", "2026-01-04T00:00:00Z", "FINISHED");
		Files.writeString(activeDetach.resolve("events.json"), """
				{
				  "expiry": {
				    "parentId": 100,
				    "status": "APPLIED",
				    "targets": [{"id": 201, "schemaName": "public", "name": "events_p202501"}]
				  }
				}
				""", StandardCharsets.UTF_8);
		// 5. Old run with detached table that IS dropped later -> DELETE
		Path droppedDetach = writeRun("20260105T000000Z-detach-dropped", "2026-01-05T00:00:00Z", "FINISHED");
		Files.writeString(droppedDetach.resolve("events.json"), """
				{
				  "expiry": {
				    "parentId": 100,
				    "status": "APPLIED",
				    "targets": [{"id": 202, "schemaName": "public", "name": "events_p202502"}]
				  }
				}
				""", StandardCharsets.UTF_8);
		// 6. Old run with unresolved paused index rebuild -> KEEP (PAUSED_INDEX_REBUILD)
		Path pausedIndex = writeRun("20260106T000000Z-paused-active", "2026-01-06T00:00:00Z", "FINISHED");
		Files.writeString(pausedIndex.resolve("indexes-300.json"), """
				{
				  "results": [
				    {"tableId": 300, "indexId": 1, "status": "DEFERRED_BUDGET", "pausedRebuild": {"startTime": "2026-01-06T00:05:00Z"}}
				  ]
				}
				""", StandardCharsets.UTF_8);
		// 7. Old run with paused index rebuild resolved by later run -> DELETE
		Path pausedResolved = writeRun("20260107T000000Z-paused-resolved", "2026-01-07T00:00:00Z", "FINISHED");
		Files.writeString(pausedResolved.resolve("indexes-301.json"), """
				{
				  "results": [
				    {"tableId": 301, "indexId": 2, "status": "DEFERRED_BUDGET", "pausedRebuild": {"startTime": "2026-01-07T00:05:00Z"}}
				  ]
				}
				""", StandardCharsets.UTF_8);
		// 8. Newer run within keep window that drops table 202 and completes index 301/2 -> KEEP (NEWER_THAN_KEEP / KEEP_LATEST)
		Path newer = writeRun("20261220T000000Z-recent", "2026-12-20T00:00:00Z", "FINISHED");
		Files.writeString(newer.resolve("events.json"), """
				{
				  "drop": {
				    "parentId": 100,
				    "status": "APPLIED",
				    "targets": [{"id": 202, "schemaName": "public", "name": "events_p202502"}]
				  }
				}
				""", StandardCharsets.UTF_8);
		Files.writeString(newer.resolve("indexes-301.json"), """
				{
				  "results": [
				    {"tableId": 301, "indexId": 2, "status": "APPLIED"}
				  ]
				}
				""", StandardCharsets.UTF_8);

		HousekeepingPolicy policy = new HousekeepingPolicy(new RunRecords(new Keep(30, Keep.Unit.DAYS), 1));
		HousekeepingPlanResult plan = RunRecordHousekeeper.plan(runsDir, policy, BASE);

		assertEquals(
				List.of("20260101T000000Z-old-1", "20260105T000000Z-detach-dropped",
						"20260107T000000Z-paused-resolved"),
				plan.toDelete().stream().map(HousekeepingPlanResult.Entry::directoryName).toList());
		assertEquals(KeepReason.INCOMPLETE_RUN, reasonOf(plan, "20260102T000000Z-incomplete"));
		assertEquals(KeepReason.UNREADABLE_RECORD, reasonOf(plan, "20260103T000000Z-bad"));
		assertEquals(KeepReason.ACTIVE_DETACHED_TABLE, reasonOf(plan, "20260104T000000Z-detach-active"));
		assertEquals(KeepReason.PAUSED_INDEX_REBUILD, reasonOf(plan, "20260106T000000Z-paused-active"));
		assertEquals(KeepReason.KEEP_LATEST, reasonOf(plan, "20261220T000000Z-recent"));

		// Without RUN_RECORD_DELETE -> NOT_ALLOWED, nothing deleted
		HousekeepingApplyResult blocked = RunRecordHousekeeper.apply(runsDir, plan, false);
		assertEquals(HousekeepingApplyResult.Status.NOT_ALLOWED, blocked.status());
		assertTrue(Files.isDirectory(runsDir.resolve("20260101T000000Z-old-1")));

		// With RUN_RECORD_DELETE -> deletes only eligible directories
		HousekeepingApplyResult applied = RunRecordHousekeeper.apply(runsDir, plan, true);
		assertEquals(HousekeepingApplyResult.Status.APPLIED, applied.status());
		assertEquals(3, applied.deletedDirectories().size());
		assertFalse(Files.exists(runsDir.resolve("20260101T000000Z-old-1")));
		assertFalse(Files.exists(runsDir.resolve("20260105T000000Z-detach-dropped")));
		assertFalse(Files.exists(runsDir.resolve("20260107T000000Z-paused-resolved")));
		assertTrue(Files.isDirectory(runsDir.resolve("20260102T000000Z-incomplete")));
		assertTrue(Files.isDirectory(runsDir.resolve("20260103T000000Z-bad")));
		assertTrue(Files.isDirectory(runsDir.resolve("20260104T000000Z-detach-active")));
		assertTrue(Files.isDirectory(runsDir.resolve("20260106T000000Z-paused-active")));
		assertTrue(Files.isDirectory(runsDir.resolve("20261220T000000Z-recent")));
	}

	private Path writeRun(String name, String startedAt, String status) throws Exception {
		Path dir = Files.createDirectory(runsDir.resolve(name));
		Files.writeString(dir.resolve("run.json"), """
				{
				  "runId": "%s",
				  "startedAt": "%s",
				  "baseTime": "%s",
				  "database": {"systemIdentifier": "sys1", "databaseId": "1", "databaseName": "app"},
				  "status": "%s"
				}
				""".formatted(name, startedAt, startedAt, status), StandardCharsets.UTF_8);
		return dir;
	}

	private static KeepReason reasonOf(HousekeepingPlanResult plan, String name) {
		return plan.entries().stream().filter(e -> e.directoryName().equals(name)).findFirst()
				.map(e -> {
					assertEquals(Action.KEEP, e.action());
					return e.keepReason();
				}).orElseThrow();
	}
}
