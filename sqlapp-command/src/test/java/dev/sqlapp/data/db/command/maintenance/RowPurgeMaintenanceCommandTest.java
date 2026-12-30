package dev.sqlapp.data.db.command.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.maintenance.MaintenanceOperation;
import dev.sqlapp.data.db.maintenance.purge.CountMode;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicyResult;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Plans and applies the {@code rowPurge} section on an in-memory H2 database.
 */
class RowPurgeMaintenanceCommandTest {

	private static final String POLICIES = """
			rowPurge:
			  - id: jobs-90d
			    table: PUBLIC.JOB_HISTORY
			    column: CREATED_AT
			    timeZone: UTC
			    retention: { days: 90 }
			    action: DELETE
			    batchSize: 3
			""";

	@TempDir
	Path directory;

	private JdbcDataSource dataSource;

	private Connection keepAlive;

	@BeforeEach
	void setUp() throws SQLException {
		dataSource = new JdbcDataSource();
		dataSource.setURL("jdbc:h2:mem:purge_command_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
		keepAlive = dataSource.getConnection();
		try (Statement statement = keepAlive.createStatement()) {
			statement.execute("CREATE TABLE JOB_HISTORY (ID BIGINT PRIMARY KEY, CREATED_AT TIMESTAMP NOT NULL)");
			statement.execute("CREATE INDEX IX_JOB_HISTORY_CREATED ON JOB_HISTORY (CREATED_AT)");
			for (int i = 1; i <= 8; i++) {
				statement.execute("INSERT INTO JOB_HISTORY VALUES (" + i + ", TIMESTAMP '2020-01-01 00:00:00')");
			}
			statement.execute("INSERT INTO JOB_HISTORY VALUES (9, CURRENT_TIMESTAMP)");
		}
	}

	@AfterEach
	void tearDown() throws SQLException {
		try (Statement statement = keepAlive.createStatement()) {
			statement.execute("SHUTDOWN");
		}
		keepAlive.close();
	}

	private File policies(String yaml) throws Exception {
		Path file = directory.resolve("maintenance.yaml");
		Files.writeString(file, yaml, StandardCharsets.UTF_8);
		return file.toFile();
	}

	private long rows() throws SQLException {
		try (Statement statement = keepAlive.createStatement();
				ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM JOB_HISTORY")) {
			rs.next();
			return rs.getLong(1);
		}
	}

	private PlanMaintenanceCommand plan(File policies, File output) {
		PlanMaintenanceCommand command = new PlanMaintenanceCommand();
		command.setDataSource(dataSource);
		command.setPolicyFile(policies);
		command.setOutputFile(output);
		command.setCountMode(CountMode.EXACT);
		command.run();
		return command;
	}

	private ApplyMaintenanceCommand apply(File policies, File approved, Set<MaintenanceOperation> operations) {
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setDataSource(dataSource);
		command.setPolicyFile(policies);
		command.setApprovedPlanFile(approved);
		command.setAllowedOperations(operations);
		return command;
	}

	@Test
	void plansTheRowsToDeleteAsASectionOfThePlan() throws Exception {
		File output = directory.resolve("build/plan.json").toFile();
		PlanMaintenanceCommand command = plan(policies(POLICIES), output);
		RowPurgePolicyResult result = command.getRowPurgeResults().getFirst();
		assertEquals(RowPurgePolicyResult.Status.CHANGES, result.status(), result.issues().toString());
		JsonNode section = JsonMapper.builder().build().readTree(output).path("kinds").path("rowPurge");
		assertEquals(1, section.path("formatVersion").asInt());
		JsonNode policy = section.path("policies").get(0);
		assertEquals("jobs-90d", policy.path("policy").path("id").asString());
		assertEquals(result.planId(), policy.path("planId").asString());
		assertEquals("TIMESTAMP", policy.path("cutoff").path("type").asString());
		assertEquals(8, policy.path("estimate").path("estimatedRows").asInt());
		assertEquals(3, policy.path("operation").path("batchSize").asInt());
		assertEquals(9, rows());
	}

	@Test
	void autoBatchSizeReportsAutoInPolicyAndResolvedSizeInOperation() throws Exception {
		File output = directory.resolve("build/plan-auto.json").toFile();
		String autoPolicies = POLICIES.replace("    batchSize: 3\n", "");
		plan(policies(autoPolicies), output);
		JsonNode policy = JsonMapper.builder().build().readTree(output).path("kinds").path("rowPurge").path("policies")
				.get(0);
		assertEquals("AUTO", policy.path("policy").path("batchSize").asString());
		assertEquals(1000, policy.path("operation").path("batchSize").asInt());
	}

	@Test
	void reportsButDoesNotDeleteWithoutRowDelete() throws Exception {
		ApplyMaintenanceCommand command = apply(policies(POLICIES), null, Set.of());
		command.run();
		assertEquals(RowPurgeTableResult.Status.NOT_ALLOWED,
				command.getRowPurgeResult().results().getFirst().status());
		assertEquals(9, rows());
	}

	@Test
	void deletesTheApprovedPlanAndRecordsIt() throws Exception {
		File policies = policies(POLICIES);
		File output = directory.resolve("build/plan.json").toFile();
		String planId = plan(policies, output).getRowPurgeResults().getFirst().planId();
		ApplyMaintenanceCommand command = apply(policies, output, Set.of(MaintenanceOperation.ROW_DELETE));
		command.run();
		RowPurgeTableResult result = command.getRowPurgeResult().results().getFirst();
		assertEquals(RowPurgeTableResult.Status.APPLIED, result.status(), result.message());
		assertEquals(8, result.deletedRows());
		assertEquals(planId, result.approvedPlanId());
		assertEquals(1, rows());
		Path run = command.getRunRecordDirectory();
		assertTrue(run.startsWith(directory.resolve("maintenance/runs")), run.toString());
		String record = Files.readString(run.resolve("rowPurge-" + planId + ".json"), StandardCharsets.UTF_8);
		assertTrue(record.contains("\"APPLIED\""), record);
		assertTrue(record.contains("\"kind\" : \"rowPurge\""), record);
		String summary = Files.readString(run.resolve("run.json"), StandardCharsets.UTF_8);
		assertTrue(summary.contains("\"FINISHED\""), summary);
		assertTrue(summary.contains("\"rowPurge\""), summary);
		assertFalse(summary.contains("jdbc:"), summary);
	}

	@Test
	void failsWhenThePolicyChangedAfterTheApproval() throws Exception {
		File output = directory.resolve("build/plan.json").toFile();
		plan(policies(POLICIES), output);
		File changed = policies(POLICIES.replace("batchSize: 3", "batchSize: 4"));
		ApplyMaintenanceCommand command = apply(changed, output, Set.of(MaintenanceOperation.ROW_DELETE));
		CommandException e = assertThrows(CommandException.class, command::run);
		assertTrue(e.getMessage().contains("jobs-90d=NOT_APPLIED"), e.getMessage());
		assertEquals(9, rows());
	}

	@Test
	void runsTheRowPurgeAfterAFailedKind() throws Exception {
		// the partitions of H2 cannot be maintained: that kind fails, row purge still runs
		File policies = policies("""
				partitions:
				  - id: events
				    table: PUBLIC.JOB_HISTORY
				    interval: MONTH
				    timeZone: UTC
				""" + POLICIES);
		ApplyMaintenanceCommand command = apply(policies, null, Set.of(MaintenanceOperation.ROW_DELETE));
		CommandException e = assertThrows(CommandException.class, command::run);
		assertTrue(e.getMessage().contains("Partition"), e.getMessage());
		assertEquals(RowPurgeTableResult.Status.APPLIED,
				command.getRowPurgeResult().results().getFirst().status());
		assertEquals(command.getPartitionResult().run().runId(), command.getRowPurgeResult().run().runId());
		assertEquals(1, rows());
		assertEquals(List.of("events"), command.getPartitionResult().results().stream().map(r -> r.policyId()).toList());
	}
}
