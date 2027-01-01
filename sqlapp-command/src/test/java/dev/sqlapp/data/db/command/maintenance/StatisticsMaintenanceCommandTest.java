package dev.sqlapp.data.db.command.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.Duration;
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
import dev.sqlapp.data.db.maintenance.statistics.StatisticsApplyResult;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsApprovedPlan;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsItemResult;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsMeasurement;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPlanItem;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPlanner;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPolicy;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPolicyResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The {@code statistics} section of the plan and apply commands, the approved
 * plan and the records. SQL Server itself is covered by the dialect tests; H2
 * has no statistics maintenance.
 */
class StatisticsMaintenanceCommandTest {

	private static final JsonMapper MAPPER = JsonMapper.builder().build();

	private static final DatabaseIdentity DATABASE = new DatabaseIdentity("server", "db-1", "sales");

	private static final TableIdentity ORDERS = new TableIdentity(100, "dbo", "orders");

	@TempDir
	Path directory;

	private JdbcDataSource dataSource() {
		JdbcDataSource dataSource = new JdbcDataSource();
		dataSource.setURL("jdbc:h2:mem:statistics_command_" + UUID.randomUUID());
		return dataSource;
	}

	private File policies(String yaml) throws Exception {
		return Files.writeString(directory.resolve("maintenance.yaml"), yaml).toFile();
	}

	@Test
	void planOnADatabaseWithoutStatisticsMaintenanceIsUnsupported() throws Exception {
		File output = directory.resolve("plan.json").toFile();
		PlanMaintenanceCommand command = new PlanMaintenanceCommand();
		command.setDataSource(dataSource());
		command.setPolicyFile(policies("statistics:\n  - id: all\n"));
		command.setOutputFile(output);
		CommandException e = assertThrows(CommandException.class, command::run);
		assertTrue(e.getMessage().contains("Statistics maintenance plan has problems: [all=UNSUPPORTED]"),
				e.getMessage());
		assertEquals("UNSUPPORTED", MAPPER.readTree(output).path("kinds").path("statistics").path("policies").get(0)
				.path("status").asString());
	}

	@Test
	void applyOnADatabaseWithoutStatisticsMaintenanceReportsItWithoutFailing() throws Exception {
		File output = directory.resolve("summary.json").toFile();
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setDataSource(dataSource());
		command.setPolicyFile(policies("statistics:\n  - id: all\n"));
		command.setOutputFile(output);
		command.run();
		assertEquals(StatisticsItemResult.Status.UNSUPPORTED,
				command.getStatisticsResult().results().getFirst().status());
		assertTrue(MAPPER.readTree(output).path("attentionReasons").toString().contains("statistics:all=UNSUPPORTED"));
	}

	@Test
	void disabledPoliciesAreNotApplied() throws Exception {
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setDataSource(dataSource());
		command.setPolicyFile(policies("statistics:\n  - { id: all, enabled: false }\n"));
		command.run();
		assertEquals(null, command.getStatisticsResult());
	}

	private static StatisticsPolicyResult plan(StatisticsPolicy policy) {
		LocalDateTime updated = LocalDateTime.of(2026, 12, 25, 1, 0);
		return StatisticsPlanner.plan(policy, List.of(ORDERS),
				List.of(new StatisticsMeasurement("dbo", "orders", 100, "ix_a", 2, 1000, 1000L, 5000L, updated,
						Duration.ZERO, true, null, null),
						new StatisticsMeasurement("dbo", "orders", 100, "ix_b", 3, 1000, 1000L, 0L, updated,
								Duration.ZERO, false, null, null)),
				List.of());
	}

	@Test
	void theApprovedPlanHasOnlyTheUpdates() throws Exception {
		StatisticsPolicyResult result = plan(new StatisticsPolicy("all", null, null, 1000, 0.1, null,
				StatisticsPolicy.Sample.percent(20), null));
		JsonNode node = MAPPER
				.readTree(MAPPER.writeValueAsString(StatisticsPlanReport.toMap(List.of(result), DATABASE)));
		StatisticsApprovedPlan approved = StatisticsPlanReport.readApproved(node);
		assertTrue(approved.database().isSameAs(DATABASE));
		assertEquals(Map.of("all", new StatisticsApprovedPlan.Policy("20", Set.of("dbo.orders.ix_a"))),
				approved.policies());
		assertTrue(StatisticsPlanReport.toText(List.of(result))
				.contains("UPDATE dbo.orders.ix_a: modifications 5000 >= 1000"));
		assertThrows(CommandException.class, () -> StatisticsPlanReport.readApproved(MAPPER.readTree("{}")));
	}

	@Test
	void theRecordOfATableIsWrittenBeforeAndAfterItsUpdates() throws Exception {
		Path runs = directory.resolve("runs");
		StatisticsPlanItem item = plan(new StatisticsPolicy("all")).items().getFirst();
		MaintenanceRun run = new MaintenanceRun("run-1", Instant.now(), Instant.now(), DATABASE);
		MaintenanceRunFiles files = new MaintenanceRunFiles(runs);
		FileStatisticsRecorder recorder = new FileStatisticsRecorder(files);
		recorder.start(run);
		recorder.tableStarted(run, "all", ORDERS, List.of(item));
		Path record = files.getRunDirectory().resolve("statistics-100.json");
		assertEquals("STARTED", MAPPER.readTree(record.toFile()).path("status").asString());
		StatisticsItemResult applied = new StatisticsItemResult("all", ORDERS, item,
				StatisticsItemResult.Status.APPLIED, "UPDATE STATISTICS ...", 10, null, null);
		recorder.tableFinished(run, "all", ORDERS, List.of(applied));
		recorder.finish(new StatisticsApplyResult(run, List.of(applied), false));
		files.finish(true);

		JsonNode finished = MAPPER.readTree(record.toFile());
		assertEquals("FINISHED", finished.path("status").asString());
		assertEquals("dbo.orders", finished.path("results").get(0).path("table").asString());
		assertTrue(MAPPER.readTree(files.getRunDirectory().resolve("run.json").toFile()).path("statistics")
				.path("successful").asBoolean());
	}
}
