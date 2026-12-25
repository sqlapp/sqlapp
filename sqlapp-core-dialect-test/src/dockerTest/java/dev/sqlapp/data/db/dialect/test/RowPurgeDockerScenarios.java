/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Set;

import javax.sql.DataSource;

import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.maintenance.MaintenanceOperation;
import dev.sqlapp.data.db.maintenance.purge.CountMode;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicyResult;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableResult;

/**
 * Row purge scenarios through the plan and apply commands, shared by the Docker
 * tests of the dialects. A test table has the columns {@code id},
 * {@code created_at} and {@code status} and holds 25 expired rows, 20 of them
 * {@code CLOSED}, and 5 current {@code CLOSED} rows.
 *
 * @param dataSource the database
 * @param directory  a directory for policy and plan files
 * @param upperCase  whether unquoted names are upper case in the catalog
 */
public record RowPurgeDockerScenarios(DataSource dataSource, Path directory, boolean upperCase) {

	private String name(String name) {
		return upperCase ? name.toUpperCase(Locale.ROOT) : name;
	}

	/** Prepares each new connection, such as with a session setting. */
	@FunctionalInterface
	public interface SessionSetup {
		void prepare(Connection connection) throws SQLException;
	}

	/** Opens a connection. */
	@FunctionalInterface
	public interface Connector {
		Connection connect() throws SQLException;
	}

	/** A data source whose connections come from {@code connector}. */
	public static DataSource dataSource(Connector connector) {
		return (DataSource) Proxy.newProxyInstance(RowPurgeDockerScenarios.class.getClassLoader(),
				new Class<?>[] { DataSource.class }, (proxy, method, args) -> switch (method.getName()) {
				case "getConnection" -> connector.connect();
				case "isWrapperFor" -> false;
				case "getLoginTimeout" -> 0;
				case "toString" -> "connector data source";
				case "hashCode" -> System.identityHashCode(proxy);
				case "equals" -> proxy == args[0];
				default -> null;
				});
	}

	/** {@code dataSource} with {@code setup} run on each of its connections. */
	public static DataSource withSession(DataSource dataSource, SessionSetup setup) {
		return (DataSource) Proxy.newProxyInstance(RowPurgeDockerScenarios.class.getClassLoader(),
				new Class<?>[] { DataSource.class }, (proxy, method, args) -> {
					try {
						Object result = method.invoke(dataSource, args);
						if (result instanceof Connection connection) {
							setup.prepare(connection);
						}
						return result;
					} catch (InvocationTargetException e) {
						throw e.getCause();
					}
				});
	}

	/** Runs SQL statements on one connection. */
	public void execute(String... sql) throws SQLException {
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			for (String s : sql) {
				statement.execute(s);
			}
			if (!connection.getAutoCommit()) {
				connection.commit();
			}
		}
	}

	/** Inserts the 30 rows of a test table. */
	public void insertRows(String table) throws SQLException {
		LocalDateTime expired = LocalDateTime.of(2020, 1, 1, 0, 0);
		LocalDateTime current = LocalDateTime.now(ZoneOffset.UTC).withNano(0);
		try (Connection connection = dataSource.getConnection();
				PreparedStatement statement = connection
						.prepareStatement("INSERT INTO " + table + " (id, created_at, status) VALUES (?, ?, ?)")) {
			for (int id = 1; id <= 30; id++) {
				statement.setLong(1, id);
				statement.setTimestamp(2, Timestamp.valueOf(id <= 25 ? expired : current));
				statement.setString(3, id <= 20 || id > 25 ? "CLOSED" : "OPEN");
				statement.addBatch();
			}
			statement.executeBatch();
			if (!connection.getAutoCommit()) {
				connection.commit();
			}
		}
	}

	public long count(String table) throws SQLException {
		try (Connection connection = dataSource.getConnection();
				Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
			rs.next();
			return rs.getLong(1);
		}
	}

	/**
	 * @param table the table as the policy names it
	 * @param extra further lines of the policy, indented by four spaces
	 */
	public File policies(String table, String extra) throws Exception {
		Path file = Files.createTempFile(directory, "maintenance", ".yaml");
		Files.writeString(file, """
				rowPurge:
				  - id: jobs
				    table: %s
				    column: %s
				    timeZone: Asia/Tokyo
				    retention: { days: 90 }
				    action: DELETE
				    batchSize: 4
				""".formatted(table, name("created_at")) + extra, StandardCharsets.UTF_8);
		return file.toFile();
	}

	/** The policy lines of a filter on {@code status = 'CLOSED'}. */
	public String closedFilter() {
		return "    filters:\n      - column: " + name("status") + "\n        equals: CLOSED\n";
	}

	public RowPurgePolicyResult plan(File policies, File output) {
		PlanMaintenanceCommand command = new PlanMaintenanceCommand();
		command.setDataSource(dataSource);
		command.setCloseDataSource(false);
		command.setPolicyFile(policies);
		command.setOutputFile(output);
		command.setCountMode(CountMode.EXACT);
		command.setFailOnProblems(false);
		command.run();
		return command.getRowPurgeResults().getFirst();
	}

	public RowPurgeTableResult apply(File policies, File approved) throws Exception {
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setDataSource(dataSource);
		command.setCloseDataSource(false);
		command.setPolicyFile(policies);
		command.setApprovedPlanFile(approved);
		command.setRunDirectory(Files.createTempDirectory(directory, "runs").toFile());
		command.setAllowedOperations(Set.of(MaintenanceOperation.ROW_DELETE));
		command.run();
		return command.getRowPurgeResult().results().getFirst();
	}

	/**
	 * Plans the policy of {@code table} with {@code maxRowsPerRun: 10} and applies
	 * the approved plan: three batches of at most four rows delete 10 of the 25
	 * expired rows.
	 *
	 * @param table    the table in SQL
	 * @param policy   the table as the policy names it
	 * @param template a part of the planned SQL
	 * @return the plan
	 */
	public RowPurgePolicyResult assertApprovedBatches(String table, String policy, String template) throws Exception {
		File policies = policies(policy, "    maxRowsPerRun: 10\n");
		File output = Files.createTempFile(directory, "plan", ".json").toFile();
		RowPurgePolicyResult planned = plan(policies, output);
		assertEquals(RowPurgePolicyResult.Status.CHANGES, planned.status(), planned.issues().toString());
		assertEquals(25L, planned.estimate().estimatedRows());
		assertTrue(planned.sqlTemplate().contains(template), planned.sqlTemplate());
		RowPurgeTableResult result = apply(policies, output);
		assertEquals(RowPurgeTableResult.Status.APPLIED, result.status(), result.message());
		assertEquals(10, result.deletedRows());
		assertEquals(3, result.completedBatches());
		assertEquals(RowPurgeTableResult.StopReason.MAX_ROWS_REACHED, result.stopReason());
		assertEquals(20, count(table));
		return planned;
	}

	/** Deletes the 20 expired {@code CLOSED} rows without an approved plan. */
	public RowPurgeTableResult assertFilteredDelete(String table, String policy) throws Exception {
		RowPurgeTableResult result = apply(policies(policy, closedFilter()), null);
		assertEquals(RowPurgeTableResult.Status.APPLIED, result.status(), result.message());
		assertEquals(20, result.deletedRows());
		assertEquals(10, count(table));
		return result;
	}

	/** Asserts that planning fails with {@code code}. */
	public RowPurgePolicyResult assertRefused(String table, String policy, String extra, RowPurgePlanIssue.Code code)
			throws Exception {
		RowPurgePolicyResult result = plan(policies(policy, extra), null);
		assertTrue(result.status().isProblem(), result.status() + " " + result.issues());
		assertTrue(result.issues().stream().anyMatch(i -> i.code() == code), result.issues().toString());
		assertEquals(30, count(table));
		return result;
	}
}
