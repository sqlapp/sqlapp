/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.postgres;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;
import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.maintenance.MaintenanceOperation;
import dev.sqlapp.data.db.maintenance.purge.CountMode;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicyResult;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableResult;

/**
 * Row purge through the plan and apply commands on PostgreSQL: regular and
 * partitioned tables, the key-based batch with {@code FOR UPDATE}, approval,
 * {@code SKIP LOCKED} and the checks of keys and foreign keys. See
 * {@code docs/gradle-plugin/row-purge.md}.
 */
class PostgresRowPurgeTest {

	@TempDir
	Path directory;

	private static PostgreSQLContainer db;

	private static PGSimpleDataSource dataSource;

	private static int tables;

	@BeforeAll
	static void start() {
		db = new PostgreSQLContainer("postgres:18.4").withDatabaseName("sqlapp_row_purge").withUsername("sqlapp_test")
				.withPassword(UUID.randomUUID().toString()).withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
						.withPortBindings(new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(5432))));
		db.start();
		dataSource = new PGSimpleDataSource();
		dataSource.setUrl(db.getJdbcUrl());
		dataSource.setUser(db.getUsername());
		dataSource.setPassword(db.getPassword());
	}

	@AfterAll
	static void stop() {
		if (db != null) {
			db.stop();
		}
	}

	private static void execute(String... sql) throws SQLException {
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			for (String s : sql) {
				statement.execute(s);
			}
		}
	}

	private static long count(String table) throws SQLException {
		try (Connection connection = dataSource.getConnection();
				Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT count(*) FROM public." + table)) {
			rs.next();
			return rs.getLong(1);
		}
	}

	/** A table with 25 expired rows, 20 of them closed, and 5 current rows. */
	private static String table(String definition) throws SQLException {
		String table = "purge_" + ++tables;
		execute(definition.replace("%t", table),
				"INSERT INTO public." + table + " (id, created_at, status) SELECT g, timestamp '2020-01-01', "
						+ "CASE WHEN g <= 20 THEN 'CLOSED' ELSE 'OPEN' END FROM generate_series(1, 25) g",
				"INSERT INTO public." + table + " (id, created_at, status) SELECT g, now(), 'CLOSED' "
						+ "FROM generate_series(26, 30) g");
		return table;
	}

	private static String regular() throws SQLException {
		return table("CREATE TABLE public.%t (id bigint PRIMARY KEY, created_at timestamp NOT NULL, "
				+ "status text NOT NULL); CREATE INDEX %t_created ON public.%t (created_at)");
	}

	private File policies(String table, String extra) throws Exception {
		Path file = directory.resolve("maintenance.yaml");
		Files.writeString(file, """
				rowPurge:
				  - id: jobs
				    table: public.%s
				    column: created_at
				    timeZone: Asia/Tokyo
				    retention: { days: 90 }
				    action: DELETE
				    batchSize: 4
				""".formatted(table) + extra, StandardCharsets.UTF_8);
		return file.toFile();
	}

	private PlanMaintenanceCommand plan(File policies, File output) {
		PlanMaintenanceCommand command = new PlanMaintenanceCommand();
		command.setDataSource(dataSource);
		command.setCloseDataSource(false);
		command.setPolicyFile(policies);
		command.setOutputFile(output);
		command.setCountMode(CountMode.EXACT);
		command.setFailOnProblems(false);
		command.run();
		return command;
	}

	private RowPurgeTableResult apply(File policies, File approved) {
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setDataSource(dataSource);
		command.setCloseDataSource(false);
		command.setPolicyFile(policies);
		command.setApprovedPlanFile(approved);
		command.setAllowedOperations(Set.of(MaintenanceOperation.ROW_DELETE));
		command.run();
		return command.getRowPurgeResult().results().getFirst();
	}

	@Test
	void deletesTheApprovedRowsOfARegularTableInBatches() throws Exception {
		String table = regular();
		File policies = policies(table, "    maxRowsPerRun: 10\n");
		File output = directory.resolve("plan.json").toFile();
		RowPurgePolicyResult planned = plan(policies, output).getRowPurgeResults().getFirst();
		assertEquals(RowPurgePolicyResult.Status.CHANGES, planned.status(), planned.issues().toString());
		assertEquals(25L, planned.estimate().estimatedRows());
		assertTrue(planned.sqlTemplate().contains("FOR UPDATE OF c"), planned.sqlTemplate());
		RowPurgeTableResult result = apply(policies, output);
		assertEquals(RowPurgeTableResult.Status.APPLIED, result.status(), result.message());
		assertEquals(10, result.deletedRows());
		assertEquals(3, result.completedBatches());
		assertEquals(RowPurgeTableResult.StopReason.MAX_ROWS_REACHED, result.stopReason());
		assertEquals(20, count(table));
	}

	@Test
	void deletesFromAPartitionedTable() throws Exception {
		String table = table("CREATE TABLE public.%t (id bigint, created_at timestamp NOT NULL, status text NOT NULL, "
				+ "PRIMARY KEY (id, created_at)) PARTITION BY RANGE (created_at); "
				+ "CREATE TABLE public.%t_old PARTITION OF public.%t FOR VALUES FROM ('2019-01-01') TO ('2021-01-01'); "
				+ "CREATE TABLE public.%t_new PARTITION OF public.%t DEFAULT; "
				+ "CREATE INDEX %t_created ON public.%t (created_at)");
		RowPurgeTableResult result = apply(
				policies(table, "    filters:\n      - column: status\n        equals: CLOSED\n"), null);
		assertEquals(RowPurgeTableResult.Status.APPLIED, result.status(), result.message());
		assertEquals(20, result.deletedRows());
		assertEquals(10, count(table));
	}

	@Test
	void skipsLockedRows() throws Exception {
		String table = regular();
		try (Connection holder = dataSource.getConnection(); Statement statement = holder.createStatement()) {
			holder.setAutoCommit(false);
			statement.execute("SELECT id FROM public." + table + " WHERE id <= 5 FOR UPDATE");
			RowPurgeTableResult result = apply(policies(table, "    skipLocked: true\n"), null);
			assertEquals(RowPurgeTableResult.Status.APPLIED, result.status(), result.message());
			assertEquals(20, result.deletedRows());
			assertEquals(RowPurgeTableResult.StopReason.NO_UNLOCKED_ROWS, result.stopReason());
			holder.rollback();
		}
		assertEquals(10, count(table));
	}

	@Test
	void refusesATableWithoutAKeyOrReferencedByAForeignKey() throws Exception {
		String keyless = table(
				"CREATE TABLE public.%t (id bigint, created_at timestamp NOT NULL, status text NOT NULL); "
						+ "CREATE INDEX %t_created ON public.%t (created_at)");
		RowPurgePolicyResult result = plan(policies(keyless, ""), null).getRowPurgeResults().getFirst();
		assertEquals(RowPurgePolicyResult.Status.VALIDATION_FAILED, result.status());
		assertTrue(result.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.NO_UNIQUE_KEY),
				result.issues().toString());

		String parent = regular();
		execute("CREATE TABLE public." + parent + "_child (id bigint PRIMARY KEY, parent_id bigint REFERENCES public."
				+ parent + " (id))");
		result = plan(policies(parent, ""), null).getRowPurgeResults().getFirst();
		assertEquals(RowPurgePolicyResult.Status.VALIDATION_FAILED, result.status());
		assertTrue(result.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.REFERENCED_BY_FOREIGN_KEY),
				result.issues().toString());
		assertEquals(30, count(parent));
	}
}
