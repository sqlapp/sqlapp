/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.tidb;

import static org.junit.jupiter.api.Assertions.*;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.db.maintenance.MaintenanceOperation;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiryResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionParentApplyResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult;

/**
 * TiDB partition maintenance through the plan and apply
 * commands on the shared disposable TiDB server: creating ahead
 * {@code RANGE COLUMNS} partitions, dropping expired partitions directly,
 * protecting NULL keys in the lowest partition, and rejecting unsupported
 * {@code MAXVALUE} splits and {@code DETACH}.
 */
class TiDbPartitionMaintenanceTest {
	private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyyMM");
	private static String database;
	private static DataSource dataSource;
	private static int tables;

	@TempDir
	Path directory;

	@BeforeAll
	static void start() throws SQLException {
		database = TiDbTestServer.createDatabase("sqlapp_tim_");
		dataSource = RowPurgeDockerScenarios.dataSource(() -> TiDbTestServer.maintenanceConnection(database,
				"connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true"));
	}

	@AfterAll
	static void stop() throws SQLException {
		TiDbTestServer.dropDatabase(database);
	}

	private static LocalDate thisMonth() {
		return LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
	}

	private static String partition(final String table, final LocalDate month) {
		return table + "_p" + MONTH.format(month);
	}

	private static String createRangeColumnsTable(final Connection connection, final LocalDate from,
			final LocalDate upTo, final boolean maxValue, final boolean nullableKey) throws SQLException {
		final String table = "ti_orders_" + (++tables);
		final List<String> partitions = new ArrayList<>();
		for (LocalDate month = from; month.isBefore(upTo); month = month.plusMonths(1)) {
			partitions.add("PARTITION " + partition(table, month) + " VALUES LESS THAN ('" + month.plusMonths(1) + "')");
		}
		if (maxValue) {
			partitions.add("PARTITION pmax VALUES LESS THAN (MAXVALUE)");
		}
		final String pk = nullableKey ? "" : ", PRIMARY KEY (id, created)";
		try (Statement statement = connection.createStatement()) {
			statement.execute("CREATE TABLE " + table + " (id bigint NOT NULL, created DATE "
					+ (nullableKey ? "NULL" : "NOT NULL") + ", note varchar(20)" + pk
					+ ") PARTITION BY RANGE COLUMNS(created) (" + String.join(", ", partitions) + ")");
		}
		return table;
	}

	private File policy(final String table, final int ahead, final String extra) throws Exception {
		final Path file = directory.resolve("policy-" + table + ".yaml");
		Files.writeString(file, """
				partitions:
				  - id: %s
				    table: %s.%s
				    interval: MONTH
				    timeZone: UTC
				    ahead: %d
				%s""".formatted(table, database, table, ahead, extra.indent(4)), StandardCharsets.UTF_8);
		return file.toFile();
	}

	private List<String> partitionsOf(final Connection connection, final String table) throws SQLException {
		final List<String> names = new ArrayList<>();
		try (PreparedStatement ps = connection.prepareStatement(
				"SELECT PARTITION_NAME FROM information_schema.PARTITIONS WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?"
						+ " AND PARTITION_NAME IS NOT NULL ORDER BY PARTITION_ORDINAL_POSITION")) {
			ps.setString(1, database);
			ps.setString(2, table);
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					names.add(rs.getString(1));
				}
			}
		}
		return names;
	}

	private CommandException planFailing(final File policyFile) {
		final PlanMaintenanceCommand command = new PlanMaintenanceCommand();
		command.setDataSource(dataSource);
		command.setPolicyFile(policyFile);
		command.setRunDirectory(directory.resolve("runs").toFile());
		return assertThrows(CommandException.class, command::run);
	}

	private PartitionPolicyResult plan(final File policyFile) {
		final PlanMaintenanceCommand command = new PlanMaintenanceCommand();
		command.setDataSource(dataSource);
		command.setPolicyFile(policyFile);
		command.setRunDirectory(directory.resolve("runs").toFile());
		command.run();
		return command.getPartitionResult().results().getFirst();
	}

	private PartitionParentApplyResult apply(final File policyFile, final Set<MaintenanceOperation> operations,
			final boolean expectFailure) {
		final ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setDataSource(dataSource);
		command.setPolicyFile(policyFile);
		command.setRunDirectory(directory.resolve("runs").toFile());
		command.setAllowedOperations(operations);
		command.setLockTimeout(Duration.ofSeconds(5));
		if (expectFailure) {
			assertThrows(CommandException.class, command::run);
		} else {
			command.run();
		}
		return command.getPartitionResult().results().getFirst();
	}

	@Test
	void createsAheadPartitionsAndIsIdempotentOnSecondRun() throws Exception {
		final LocalDate now = thisMonth();
		final String table;
		try (Connection connection = dataSource.getConnection()) {
			table = createRangeColumnsTable(connection, now, now.plusMonths(1), false, false);
		}
		final File policyFile = policy(table, 2, "");

		final PartitionPolicyResult planned = plan(policyFile);
		assertEquals(PartitionPolicyResult.Status.CHANGES, planned.status(), planned.issues().toString());
		assertEquals(2, planned.plan().creates().size(), planned.issues().toString());

		final PartitionParentApplyResult applied = apply(policyFile, Set.of(), false);
		assertEquals(PartitionParentApplyResult.Status.APPLIED, applied.status(), applied.message());
		assertEquals(2, applied.executedSql().size(), applied.executedSql().toString());
		assertTrue(applied.executedSql().stream().noneMatch(s -> s.contains("ALGORITHM=")),
				applied.executedSql().toString());

		try (Connection connection = dataSource.getConnection()) {
			assertEquals(List.of(partition(table, now), partition(table, now.plusMonths(1)),
					partition(table, now.plusMonths(2))), partitionsOf(connection, table));
		}

		// Second plan sees all partitions already present.
		final PartitionPolicyResult replanned = plan(policyFile);
		assertEquals(PartitionPolicyResult.Status.NO_CHANGE, replanned.status(), replanned.issues().toString());
	}

	@Test
	void dropsExpiredPartitionDirectly() throws Exception {
		final LocalDate now = thisMonth();
		final LocalDate expiredMonth = now.minusMonths(4);
		final String table;
		try (Connection connection = dataSource.getConnection()) {
			table = createRangeColumnsTable(connection, expiredMonth, now.plusMonths(1), false, false);
		}
		final File policyFile = policy(table, 0, """
				retention:
				  months: 2
				expiry:
				  action: DROP_PARTITION
				""");

		final PartitionPolicyResult planned = plan(policyFile);
		assertEquals(PartitionPolicyResult.Status.CHANGES, planned.status(), planned.issues().toString());
		assertFalse(planned.plan().expiries().isEmpty(), planned.issues().toString());

		final PartitionParentApplyResult applied = apply(policyFile, Set.of(MaintenanceOperation.PARTITION_DROP),
				false);
		assertEquals(PartitionExpiryResult.Status.APPLIED, applied.expiry().status(), applied.expiry().message());

		try (Connection connection = dataSource.getConnection()) {
			final List<String> remaining = partitionsOf(connection, table);
			assertFalse(remaining.contains(partition(table, expiredMonth)), remaining.toString());
			assertTrue(remaining.contains(partition(table, now)), remaining.toString());
		}
	}

	@Test
	void refusesToDropLowestPartitionWithNullKeyRows() throws Exception {
		final LocalDate now = thisMonth();
		final LocalDate expiredMonth = now.minusMonths(4);
		final String table;
		try (Connection connection = dataSource.getConnection()) {
			table = createRangeColumnsTable(connection, expiredMonth, now.plusMonths(1), false, true);
			try (Statement statement = connection.createStatement()) {
				statement.executeUpdate("INSERT INTO " + table + " (id, created, note) VALUES (1, NULL, 'keep')");
			}
		}
		final File policyFile = policy(table, 0, """
				retention:
				  months: 2
				expiry:
				  action: DROP_PARTITION
				""");

		final PartitionPolicyResult planned = plan(policyFile);
		assertTrue(planned.issues().stream()
				.anyMatch(i -> i.code() == PartitionPlanIssue.Code.NULL_KEY_IN_LOWEST_PARTITION),
				planned.issues().toString());

		apply(policyFile, Set.of(MaintenanceOperation.PARTITION_DROP), true);

		try (Connection connection = dataSource.getConnection()) {
			assertTrue(partitionsOf(connection, table).contains(partition(table, expiredMonth)),
					"Lowest partition holding a NULL key row must not be dropped");
		}
	}

	@Test
	void splitsMaxValueAndRefusesDetach() throws Exception {
		final LocalDate now = thisMonth();
		final String maxTable;
		final String detachTable;
		try (Connection connection = dataSource.getConnection()) {
			maxTable = createRangeColumnsTable(connection, now, now.plusMonths(1), true, false);
			detachTable = createRangeColumnsTable(connection, now.minusMonths(4), now.plusMonths(1), false, false);
		}
		final File maxPolicy = policy(maxTable, 1, "");
		apply(maxPolicy, Set.of(MaintenanceOperation.PARTITION_DEFAULT_ROW_MOVE), false);
		try (Connection connection = dataSource.getConnection()) {
			assertTrue(partitionsOf(connection, maxTable).contains(partition(maxTable, now.plusMonths(1))));
		}

		final CommandException detachError = planFailing(policy(detachTable, 0, """
				retention:
				  months: 2
				expiry:
				  action: DETACH
				  mode: NORMAL
				"""));
		assertTrue(detachError.getMessage().contains("unsupported 1"), detachError.getMessage());
	}
}
