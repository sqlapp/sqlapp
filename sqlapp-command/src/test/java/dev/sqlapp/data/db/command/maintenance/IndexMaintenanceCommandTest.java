package dev.sqlapp.data.db.command.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.MaintenanceRun;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.index.IndexApplyOptions;
import dev.sqlapp.data.db.maintenance.index.IndexApplyResult;
import dev.sqlapp.data.db.maintenance.index.IndexApprovedPlan;
import dev.sqlapp.data.db.maintenance.index.IndexEnvironment;
import dev.sqlapp.data.db.maintenance.index.IndexItemResult;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.IndexKind;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.PausedRebuild;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem.Action;
import dev.sqlapp.data.db.maintenance.index.IndexPlanner;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy;
import dev.sqlapp.data.db.maintenance.index.IndexPolicyResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The {@code indexes} section of the plan and apply commands, the approved plan
 * and the records. SQL Server itself is covered by the dialect tests; H2 has no
 * index maintenance.
 */
class IndexMaintenanceCommandTest {

	private static final JsonMapper MAPPER = JsonMapper.builder().build();

	private static final DatabaseIdentity DATABASE = new DatabaseIdentity("server", "db-1", "sales");

	@TempDir
	Path directory;

	private JdbcDataSource dataSource() {
		JdbcDataSource dataSource = new JdbcDataSource();
		dataSource.setURL("jdbc:h2:mem:index_command_" + UUID.randomUUID());
		return dataSource;
	}

	private File policies() throws Exception {
		Path file = directory.resolve("maintenance.yaml");
		Files.writeString(file, "indexes:\n  - id: all\n", StandardCharsets.UTF_8);
		return file.toFile();
	}

	@Test
	void explicitRebuildYamlAndUnknownMetrics() throws Exception {
		Path file = directory.resolve("rebuild.yaml");
		Files.writeString(file, "indexes:\n  - id: selected\n    tables: [app.orders]\n    strategy: REBUILD\n");
		var errors = new ArrayList<String>();
		var tree = new tools.jackson.dataformat.yaml.YAMLMapper().readTree(file.toFile());
		var section = IndexPolicyFile.read(tree.get("indexes"), "indexes", errors);
		assertTrue(errors.isEmpty(), errors.toString());
		assertEquals(IndexPolicy.Strategy.REBUILD, section.enabled().getFirst().strategy());
		for (String setting : List.of("minPageCount: 1000", "reorganizeFrom: 10", "scanMode: LIMITED")) {
			errors.clear();
			var invalid = new tools.jackson.dataformat.yaml.YAMLMapper().readTree(
					"indexes:\n  - id: selected\n    tables: [app.orders]\n    strategy: REBUILD\n    " + setting + "\n");
			IndexPolicyFile.read(invalid.get("indexes"), "indexes", errors);
			assertTrue(errors.stream().anyMatch(e -> e.contains("cannot be used")), errors.toString());
		}
		var table = new IndexMeasurement("app", "orders", 1, null, 0, IndexKind.TABLE, 1, 1,
				false, 0, 0, null, 1, false, false, false, false, false, false, null, null);
		var item = new IndexPlanItem(table, Action.REBUILD, true, false, null, "explicit", List.of());
		var report = IndexPlanReport.item(item);
		assertEquals("TABLE", report.get("kind"));
		assertTrue(report.containsKey("fragmentation"));
		assertEquals(null, report.get("fragmentation"));
		assertEquals(null, report.get("pageCount"));
	}

	@Test
	void planOnADatabaseWithoutIndexMaintenanceIsUnsupported() throws Exception {
		File output = directory.resolve("plan.json").toFile();
		PlanMaintenanceCommand command = new PlanMaintenanceCommand();
		command.setDataSource(dataSource());
		command.setPolicyFile(policies());
		command.setOutputFile(output);
		CommandException e = assertThrows(CommandException.class, command::run);
		assertTrue(e.getMessage().contains("Index maintenance plan has problems: [all=UNSUPPORTED]"), e.getMessage());
		JsonNode section = MAPPER.readTree(output).path("kinds").path("indexes");
		assertEquals("UNSUPPORTED", section.path("policies").get(0).path("status").asString());
		assertEquals("UNSUPPORTED", section.path("policies").get(0).path("issues").get(0).path("code").asString());
	}

	@Test
	void applyOnADatabaseWithoutIndexMaintenanceReportsUnsupportedAndDoesNotFail() throws Exception {
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setDataSource(dataSource());
		command.setPolicyFile(policies());
		command.run();
		assertEquals(IndexItemResult.Status.UNSUPPORTED, command.getIndexResult().results().getFirst().status());
	}

	@Test
	void maxDurationMustBePositive() throws Exception {
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setDataSource(dataSource());
		command.setPolicyFile(policies());
		command.setMaxDuration(java.time.Duration.ZERO);
		assertThrows(CommandException.class, command::run);
	}

	static IndexMeasurement index(String name, int indexId) {
		return new IndexMeasurement("dbo", "orders", 100, name, indexId, IndexKind.NONCLUSTERED, 1, 1, true, 50,
				5000, null, 1, false, false, true, false, false, false, null, null);
	}

	@Test
	void theApprovedPlanIsReadBackFromThePlanSection() throws Exception {
		IndexEnvironment environment = new IndexEnvironment("SQL Server", 16, true, true, true, true, true);
		IndexPolicy policy = new IndexPolicy("all");
		IndexPolicyResult result = IndexPlanner.plan(policy, environment,
				List.of(new TableIdentity(100, "dbo", "orders")), List.of(index("ix_a", 2)), List.of());
		Map<String, Object> section = IndexPlanReport.toMap(List.of(result), DATABASE, environment);
		JsonNode node = MAPPER.readTree(MAPPER.writeValueAsString(section));
		IndexApprovedPlan approved = IndexPlanReport.readApproved(node);
		assertTrue(approved.database().isSameAs(DATABASE));
		assertEquals(Map.of("dbo.orders.ix_a#1", Action.REBUILD), approved.operations().get("all"));
		assertTrue(IndexPlanReport.toText(List.of(result)).contains("REBUILD online resumable dbo.orders.ix_a#1"));

		assertThrows(CommandException.class, () -> IndexPlanReport.readApproved(MAPPER.readTree("{}")));
	}

	@Test
	void pausedRebuildsOfEarlierRunsAreReadBackForTheSameDatabase() throws Exception {
		Path runs = directory.resolve("runs");
		PausedRebuild paused = new PausedRebuild(Instant.parse("2026-12-24T01:02:03.457Z"), 35);
		TableIdentity table = new TableIdentity(100, "dbo", "orders");
		IndexPlanItem item = new IndexPlanItem(index("ix_a", 2).withPaused(paused), Action.REBUILD, true, true, null,
				null, List.of());
		MaintenanceRun run = new MaintenanceRun("run-1", Instant.now(), Instant.now(), DATABASE);
		MaintenanceRunFiles files = new MaintenanceRunFiles(runs);
		FileIndexRecorder recorder = new FileIndexRecorder(files);
		recorder.start(run);
		recorder.tableStarted(run, "all", table, List.of(item));
		IndexItemResult deferred = new IndexItemResult("all", table, item, IndexItemResult.Status.DEFERRED_BUDGET,
				"ALTER INDEX ...", 10, null, "paused");
		recorder.tableFinished(run, "all", table, List.of(deferred));
		recorder.finish(new IndexApplyResult(run, List.of(deferred), false));
		files.finish(true);

		Path record = files.getRunDirectory().resolve("indexes-100.json");
		assertEquals("FINISHED", MAPPER.readTree(record.toFile()).path("status").asString());
		assertTrue(MAPPER.readTree(files.getRunDirectory().resolve("run.json").toFile()).path("indexes")
				.path("successful").asBoolean());

		List<String> problems = new ArrayList<>();
		assertEquals(Set.of(IndexApplyOptions.pausedKey(100, 2, paused.startTime())),
				FileIndexRecorder.ownPausedRebuilds(runs, DATABASE, problems));
		assertEquals(List.of(), problems);
		assertEquals(Set.of(), FileIndexRecorder.ownPausedRebuilds(runs,
				new DatabaseIdentity("other", "db-2", "sales"), problems));
		assertEquals(Set.of(), FileIndexRecorder.ownPausedRebuilds(runs, DatabaseIdentity.UNKNOWN, problems));
		assertEquals(Set.of(), FileIndexRecorder.ownPausedRebuilds(directory.resolve("missing"), DATABASE,
				problems));
	}
}
