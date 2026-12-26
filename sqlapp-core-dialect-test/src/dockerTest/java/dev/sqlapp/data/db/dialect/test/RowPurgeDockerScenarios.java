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
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.maintenance.MaintenanceOperation;
import dev.sqlapp.data.db.maintenance.purge.CountMode;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicyResult;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport.FailureKind;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableResult;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Table;

/**
 * Row purge scenarios through the plan and apply commands, shared by the Docker
 * tests of the dialects. A test table has the columns {@code id},
 * {@code created_at} and {@code status} and holds 25 expired rows, 20 of them
 * {@code CLOSED}, and 5 current {@code CLOSED} rows.
 *
 * @param dataSource the database
 * @param directory  a directory for policy and plan files
 * @param upperCase  whether unquoted names are upper case in the catalog
 * @param policyLines lines added to every policy, such as
 *                    {@code requireIndex: false} on a database without range
 *                    indexes
 */
public record RowPurgeDockerScenarios(DataSource dataSource, Path directory, boolean upperCase, String policyLines) {

	public RowPurgeDockerScenarios(DataSource dataSource, Path directory, boolean upperCase) {
		this(dataSource, directory, upperCase, "");
	}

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
				""".formatted(table, name("created_at")) + policyLines + extra, StandardCharsets.UTF_8);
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
		return apply(policies, approved, null);
	}

	/**
	 * @param lockTimeout the lock timeout of the run, or {@code null} for the
	 *                    default
	 */
	public RowPurgeTableResult apply(File policies, File approved, Duration lockTimeout) throws Exception {
		return apply(policies, approved, lockTimeout, null, false);
	}

	/**
	 * @param statementTimeout the statement timeout of the run, or {@code null}
	 *                         for the default
	 * @param failing          whether the run is expected to fail: the result of
	 *                         the table is returned instead of the exception
	 */
	public RowPurgeTableResult apply(File policies, File approved, Duration lockTimeout, Duration statementTimeout,
			boolean failing) throws Exception {
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		if (lockTimeout != null) {
			command.setLockTimeout(lockTimeout);
		}
		if (statementTimeout != null) {
			command.setStatementTimeout(statementTimeout);
		}
		command.setDataSource(dataSource);
		command.setCloseDataSource(false);
		command.setPolicyFile(policies);
		command.setApprovedPlanFile(approved);
		command.setRunDirectory(Files.createTempDirectory(directory, "runs").toFile());
		command.setAllowedOperations(Set.of(MaintenanceOperation.ROW_DELETE));
		try {
			command.run();
		} catch (CommandException e) {
			if (!failing || command.getRowPurgeResult() == null) {
				throw e;
			}
		}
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

	/**
	 * Another transaction changes the expired row {@code id = 1} so that it no
	 * longer matches, and commits while the purge waits for its row lock. The
	 * purge must not delete it: the predicate is checked on the current row, not
	 * only on the version that the batch first read.
	 *
	 * @param table    the table in SQL
	 * @param policy   the table as the policy names it
	 * @param extra    further lines of the policy
	 * @param column   the column that the other transaction changes
	 * @param value    the new value, which makes the row no longer match
	 * @param expected the rows deleted by the purge
	 * @return whether the purge was still waiting when the other transaction
	 *         committed
	 */
	public boolean assertConcurrentUpdateKeepsTheRow(String table, String policy, String extra, String column,
			Object value, long expected) throws Exception {
		File policies = policies(policy, extra);
		ExecutorService executor = Executors.newSingleThreadExecutor();
		try (Connection holder = dataSource.getConnection()) {
			holder.setAutoCommit(false);
			try (PreparedStatement update = holder
					.prepareStatement("UPDATE " + table + " SET " + name(column) + " = ? WHERE id = 1")) {
				update.setObject(1, value);
				assertEquals(1, update.executeUpdate());
			}
			Future<RowPurgeTableResult> purge = executor.submit(() -> apply(policies, null, Duration.ofSeconds(60)));
			// the purge reaches the locked row long before this
			Thread.sleep(3000);
			boolean waiting = !purge.isDone();
			holder.commit();
			RowPurgeTableResult result = purge.get(2, TimeUnit.MINUTES);
			assertEquals(RowPurgeTableResult.Status.APPLIED, result.status(), result.message());
			assertEquals(1, count(table + " WHERE id = 1"), "the changed row is kept");
			assertEquals(expected, result.deletedRows());
			assertEquals(30 - expected, count(table));
			return waiting;
		} finally {
			executor.shutdownNow();
		}
	}

	/**
	 * {@link #assertConcurrentUpdateKeepsTheRow} for a change of the expiry
	 * column to now and, on a second table, of {@code status} out of the
	 * {@code CLOSED} filter.
	 *
	 * @param tables  makes a new test table with the rows and returns its name in
	 *                SQL
	 * @param policy  the name of the policy of a table in SQL
	 */
	public void assertConcurrentUpdatesKeepTheRows(TableFactory tables, java.util.function.UnaryOperator<String> policy)
			throws Exception {
		String expiry = tables.create();
		boolean waited = assertConcurrentUpdateKeepsTheRow(expiry, policy.apply(expiry), "", "created_at",
				Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC).withNano(0)), 24);
		String filtered = tables.create();
		waited &= assertConcurrentUpdateKeepsTheRow(filtered, policy.apply(filtered), closedFilter(), "status", "OPEN",
				19);
		assertTrue(waited, "the purge waited for the row lock of the other transaction");
	}

	/** Makes a test table with its rows. */
	@FunctionalInterface
	public interface TableFactory {
		String create() throws Exception;
	}

	/**
	 * Inspects 1, 3 and 301 tables, 298 of them missing, with
	 * {@link RowPurgeSupport#inspect} of the dialect, and counts the executed
	 * SQL: 3 tables need no more queries than 1, and 301 tables, over the chunk
	 * of 300 names, at most twice as many.
	 *
	 * @param schema the schema of the tables, as the catalog has it
	 * @param tables three existing tables
	 */
	public void assertInspectionQueriesDoNotGrowPerTable(String schema, List<String> tables) throws Exception {
		List<Table> existing = new ArrayList<>();
		for (String name : tables) {
			existing.add(table(schema, name));
		}
		List<Table> many = new ArrayList<>(existing);
		for (int i = 0; many.size() < 301; i++) {
			many.add(table(schema, name("missing_" + i)));
		}
		int one = inspectionQueries(existing.subList(0, 1), 1);
		int three = inspectionQueries(existing, 3);
		int all = inspectionQueries(many, 3);
		assertTrue(one > 0, "queries for one table");
		assertEquals(one, three, "queries for three tables");
		assertTrue(all <= 2 * one, all + " queries for 301 tables, " + one + " for one");
	}

	private static Table table(String schema, String name) {
		Table table = new Table(name);
		table.setSchemaName(schema);
		return table;
	}

	/** @return the queries of inspecting {@code tables}, of which {@code found} exist */
	private int inspectionQueries(List<Table> tables, int found) throws Exception {
		AtomicInteger count = new AtomicInteger();
		try (Connection connection = dataSource.getConnection()) {
			RowPurgeSupport support = DialectResolver.getInstance().getDialect(connection).createRowPurgeSupport();
			List<RowPurgeSupport.Inspection> inspections = support
					.inspect(CountingJdbc.wrap(connection, sql -> true, count), tables);
			assertEquals(found, inspections.size(), "inspected tables of " + tables.size());
		}
		return count.get();
	}

	/**
	 * Another transaction locks the expired row {@code id = 1}; the batch that
	 * reaches it waits longer than {@code statementTimeout} of 2 seconds, within
	 * a {@code lockTimeout} of 60 seconds, and must fail as a statement timeout.
	 * The row is kept. A plan runs first, so that the timed apply does not
	 * include the first catalog queries of a database that has just started:
	 * those took a minute on Oracle 23ai Free.
	 */
	public RowPurgeTableResult assertStatementTimeoutStopsTheBatch(String table, String policy) throws Exception {
		File policies = policies(policy, "");
		RowPurgePolicyResult planned = plan(policies, null);
		assertEquals(RowPurgePolicyResult.Status.CHANGES, planned.status(), planned.issues().toString());
		try (Connection holder = dataSource.getConnection()) {
			holder.setAutoCommit(false);
			try (PreparedStatement update = holder
					.prepareStatement("UPDATE " + table + " SET " + name("status") + " = ? WHERE id = 1")) {
				update.setString(1, "CLOSED");
				assertEquals(1, update.executeUpdate());
			}
			long started = System.nanoTime();
			RowPurgeTableResult result = apply(policies, null, Duration.ofSeconds(60), Duration.ofSeconds(2), true);
			long seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started);
			holder.rollback();
			assertEquals(FailureKind.STATEMENT_TIMEOUT, result.failureKind(),
					result.status() + " " + result.sqlState() + " " + result.message());
			assertTrue(seconds < 30, "stopped after " + seconds + " seconds");
			assertEquals(1, count(table + " WHERE id = 1"));
			return result;
		}
	}

	/**
	 * With {@code foreignKeyPolicy: ALLOW_RESTRICT}, a row of {@code child}
	 * references the expired row {@code id = 1}: the plan warns, and the batch
	 * that reaches the row fails as a constraint violation in each of two runs,
	 * keeping the row.
	 *
	 * @param child a table {@code (id, parent_id)} whose foreign key to
	 *              {@code table} has no delete action
	 */
	public void assertRestrictedReferenceFailsTheBatch(String table, String policy, String child) throws Exception {
		insertChildren(child, 1);
		File policies = policies(policy, "    foreignKeyPolicy: ALLOW_RESTRICT\n");
		RowPurgePolicyResult planned = plan(policies, null);
		assertEquals(RowPurgePolicyResult.Status.CHANGES, planned.status(), planned.issues().toString());
		assertTrue(planned.issues().stream().anyMatch(i -> !i.isError()), "a warning " + planned.issues());
		for (int run = 1; run <= 2; run++) {
			RowPurgeTableResult result = apply(policies, null, null, null, true);
			assertEquals(FailureKind.CONSTRAINT, result.failureKind(),
					"run " + run + ": " + result.status() + " " + result.sqlState() + " " + result.message());
			assertEquals(1, count(table + " WHERE id = 1"));
		}
		assertEquals(1, count(child));
	}

	/**
	 * With {@code foreignKeyPolicy: ALLOW_CASCADE}, rows of {@code child}
	 * reference the expired rows 1 to 5 with a cascading delete: the plan warns,
	 * the run deletes the 25 expired rows and the database deletes the children,
	 * which the row counts leave out.
	 *
	 * @param child a table {@code (id, parent_id)} whose foreign key to
	 *              {@code table} cascades deletes
	 */
	public void assertCascadeDeletesTheChildren(String table, String policy, String child) throws Exception {
		insertChildren(child, 5);
		File policies = policies(policy, "    foreignKeyPolicy: ALLOW_CASCADE\n");
		RowPurgePolicyResult planned = plan(policies, null);
		assertEquals(RowPurgePolicyResult.Status.CHANGES, planned.status(), planned.issues().toString());
		assertTrue(planned.issues().stream().anyMatch(i -> !i.isError()), "a warning " + planned.issues());
		RowPurgeTableResult result = apply(policies, null);
		assertEquals(RowPurgeTableResult.Status.APPLIED, result.status(), result.message());
		assertEquals(25, result.deletedRows());
		assertEquals(5, count(table));
		assertEquals(0, count(child));
	}

	/** Rows {@code 1..n} of {@code child}, row {@code i} referencing {@code id = i}. */
	private void insertChildren(String child, int n) throws SQLException {
		try (Connection connection = dataSource.getConnection();
				PreparedStatement statement = connection
						.prepareStatement("INSERT INTO " + child + " (id, parent_id) VALUES (?, ?)")) {
			for (int id = 1; id <= n; id++) {
				statement.setLong(1, id);
				statement.setLong(2, id);
				statement.addBatch();
			}
			statement.executeBatch();
			if (!connection.getAutoCommit()) {
				connection.commit();
			}
		}
	}

	/**
	 * Run A waits for the row lock of {@code id = 1}, which another transaction
	 * holds, and so keeps the run lock of the table. Run B of the same policy
	 * must be deferred as concurrent without deleting anything. When the other
	 * transaction ends, run A deletes the 25 expired rows.
	 */
	public void assertConcurrentRunIsDeferred(String table, String policy) throws Exception {
		File policies = policies(policy, "");
		ExecutorService executor = Executors.newSingleThreadExecutor();
		try (Connection holder = dataSource.getConnection()) {
			holder.setAutoCommit(false);
			try (PreparedStatement update = holder
					.prepareStatement("UPDATE " + table + " SET " + name("status") + " = ? WHERE id = 1")) {
				update.setString(1, "CLOSED");
				assertEquals(1, update.executeUpdate());
			}
			Future<RowPurgeTableResult> first = executor.submit(() -> apply(policies, null, Duration.ofSeconds(60)));
			Thread.sleep(3000);
			assertTrue(!first.isDone(), "run A waits for the row lock");
			RowPurgeTableResult second = apply(policies, null, null, null, true);
			assertEquals(RowPurgeTableResult.Status.DEFERRED_CONCURRENT, second.status(), second.message());
			assertEquals(0, second.deletedRows());
			holder.rollback();
			RowPurgeTableResult result = first.get(2, TimeUnit.MINUTES);
			assertEquals(RowPurgeTableResult.Status.APPLIED, result.status(), result.message());
			assertEquals(25, result.deletedRows());
			assertEquals(5, count(table));
		} finally {
			executor.shutdownNow();
		}
	}

	/**
	 * {@code table} has a {@code DELETE} trigger that writes the id of each
	 * deleted row to {@code audit}: the plan warns with
	 * {@code DELETE_TRIGGER_PRESENT}, the run deletes the 25 expired rows, and
	 * the rows that the trigger writes are outside the counts.
	 */
	public void assertTriggerEffectsAreOutsideTheCounts(String table, String policy, String audit) throws Exception {
		File policies = policies(policy, "");
		RowPurgePolicyResult planned = plan(policies, null);
		assertEquals(RowPurgePolicyResult.Status.CHANGES, planned.status(), planned.issues().toString());
		assertTrue(planned.issues().stream()
				.anyMatch(i -> i.code() == RowPurgePlanIssue.Code.DELETE_TRIGGER_PRESENT && !i.isError()),
				planned.issues().toString());
		RowPurgeTableResult result = apply(policies, null);
		assertEquals(RowPurgeTableResult.Status.APPLIED, result.status(), result.message());
		assertEquals(25, result.deletedRows());
		assertEquals(5, count(table));
		assertEquals(25, count(audit));
	}
}
