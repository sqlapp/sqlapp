/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.informix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import dev.sqlapp.data.db.dialect.informix.purge.InformixRowPurgeSupport;
import dev.sqlapp.data.db.dialect.test.DriverManagerDataSource;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicyResult;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport.FailureKind;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableResult;

/**
 * Row purge through the plan and apply commands on Informix 14.10, in a logged
 * database of a disposable container: the batches by {@code rowid}, and by a key
 * of one or two columns on fragmented tables, filters, the refusal of
 * {@code skipLocked} and of raw tables, foreign keys, concurrent updates and
 * runs in this JVM, triggers, and the lock and statement timeouts of a waiting
 * batch. See {@code docs/gradle-plugin/row-purge.md}.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class InformixRowPurgeTest {

	private static final String ENVIRONMENT = "for candidate in /opt/ibm/informix /opt/ibm/informix/v*; do "
			+ "if [ -x \"$candidate/bin/dbaccess\" ]; then export INFORMIXDIR=\"$candidate\"; break; fi; done; "
			+ "test -n \"$INFORMIXDIR\" || exit 1; "
			+ "export INFORMIXSERVER=informix LD_LIBRARY_PATH=\"$INFORMIXDIR/lib:$INFORMIXDIR/lib/esql\"; ";

	private final GenericContainer<?> informix = ReusableTestcontainers
			.configure(new GenericContainer<>(DockerImageName.parse(System.getProperty("sqlapp.test.informix.image",
					"icr.io/informix/informix-developer-database:14.10.FC9W1DE"))).withEnv("LICENSE", "accept")
					.withEnv("STORAGE", "local").withEnv("SIZE", "small").withExposedPorts(9088)
					.waitingFor(Wait
							.forSuccessfulCommand("sh -c '" + ENVIRONMENT
									+ "\"$INFORMIXDIR/bin/dbaccess\" sysmaster - </dev/null'")
							.withStartupTimeout(Duration.ofMinutes(3))));

	private static final String OPTIONS = ":INFORMIXSERVER=informix;DELIMIDENT=Y";

	@TempDir
	Path directory;

	private String endpoint;

	private String database;

	private DataSource dataSource;

	private int tables;

	private RowPurgeDockerScenarios db;

	@BeforeAll
	void start() throws Exception {
		ReusableTestcontainers.start(informix);
		endpoint = "jdbc:informix-sqli://" + informix.getHost() + ":" + informix.getMappedPort(9088) + "/";
		database = "ifxrp_" + Long.toUnsignedString(System.nanoTime(), 36);
		SQLException last = null;
		for (int attempt = 0; attempt < 60; attempt++) {
			try (Connection setup = DriverManager.getConnection(endpoint + "sysmaster" + OPTIONS, "informix",
					"in4mix"); Statement statement = setup.createStatement()) {
				statement.execute("CREATE DATABASE " + database + " WITH LOG");
				last = null;
				break;
			} catch (SQLException e) {
				last = e;
				Thread.sleep(2000);
			}
		}
		if (last != null) {
			throw last;
		}
		dataSource = new DriverManagerDataSource(endpoint + database + OPTIONS, "informix", "in4mix");
	}

	@AfterAll
	void stop() throws Exception {
		try {
			if (database != null) {
				try (Connection cleanup = DriverManager.getConnection(endpoint + "sysmaster" + OPTIONS, "informix",
						"in4mix"); Statement statement = cleanup.createStatement()) {
					statement.execute("DROP DATABASE " + database);
				}
			}
		} finally {
			ReusableTestcontainers.stop(informix);
		}
	}

	@BeforeEach
	void scenarios() {
		db = new RowPurgeDockerScenarios(dataSource, directory, false);
	}

	/** A table with 25 expired rows, 20 of them closed, and 5 current rows. */
	private String table(String definition) throws SQLException {
		String table = "purge_" + ++tables;
		db.execute(definition.replace("%t", table).split(";\\s*"));
		db.insertRows("informix." + table);
		return "informix." + table;
	}

	private static final String COLUMNS = "id INT8 NOT NULL, created_at DATETIME YEAR TO FRACTION(3) NOT NULL, "
			+ "status VARCHAR(20) NOT NULL";

	private String regular() throws SQLException {
		return table("CREATE TABLE %t (" + COLUMNS + ", PRIMARY KEY (id)); CREATE INDEX %t_created ON %t (created_at)");
	}

	private String keyless() throws SQLException {
		return table("CREATE TABLE %t (" + COLUMNS + "); CREATE INDEX %t_created ON %t (created_at)");
	}

	/** A table fragmented by expression, with a key of {@code keys}. */
	private String fragmented(String keys) throws SQLException {
		return table("CREATE TABLE %t (" + COLUMNS + ", PRIMARY KEY (" + keys + ")) FRAGMENT BY EXPRESSION "
				+ "PARTITION p_low (id <= 12) IN rootdbs, PARTITION p_high REMAINDER IN rootdbs; "
				+ "CREATE INDEX %t_created ON %t (created_at)");
	}

	@Test
	void deletesTheApprovedRowsOfATableByRowid() throws Exception {
		String table = regular();
		RowPurgePolicyResult planned = db.assertApprovedBatches(table, table, "WHERE rowid IN (SELECT x.r FROM");
		assertEquals(InformixRowPurgeSupport.ROWID_STRATEGY.id(), planned.plan().target().batchStrategy());
		assertTrue(planned.issues().stream()
				.anyMatch(i -> i.code() == RowPurgePlanIssue.Code.IN_JVM_RUN_LOCK && !i.isError()),
				planned.issues().toString());
		assertFalse(planned.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.MISSING_INDEX),
				planned.issues().toString());
	}

	@Test
	void deletesTheApprovedRowsOfATableWithoutAKey() throws Exception {
		String table = keyless();
		RowPurgePolicyResult planned = db.assertApprovedBatches(table, table, "WHERE rowid IN (SELECT x.r FROM");
		assertEquals(List.of(), planned.plan().target().rowIdentityColumns());
	}

	/** A fragmented table has no {@code rowid}: its batches use the key. */
	@Test
	void deletesTheApprovedRowsOfAFragmentedTableByItsKey() throws Exception {
		String table = fragmented("id");
		RowPurgePolicyResult planned = db.assertApprovedBatches(table, table, "WHERE \"id\" IN (SELECT x.\"id\" FROM");
		assertEquals(InformixRowPurgeSupport.KEY_STRATEGY.id(), planned.plan().target().batchStrategy());
	}

	@Test
	void deletesTheApprovedRowsOfAFragmentedTableByAKeyOfTwoColumns() throws Exception {
		String table = fragmented("id, created_at");
		RowPurgePolicyResult planned = db.assertApprovedBatches(table, table, "WHERE EXISTS (SELECT 1 FROM");
		assertEquals(List.of("id", "created_at"), planned.plan().target().rowIdentityColumns());
	}

	@Test
	void deletesTheFilteredRows() throws Exception {
		String table = regular();
		db.assertFilteredDelete(table, table);
	}

	@Test
	void deletesTheFilteredRowsOfAFragmentedTable() throws Exception {
		String table = fragmented("id");
		db.assertFilteredDelete(table, table);
	}

	@Test
	void refusesAFragmentedTableWithoutAKey() throws Exception {
		String table = table("CREATE TABLE %t (" + COLUMNS + ") FRAGMENT BY EXPRESSION "
				+ "PARTITION p_low (id <= 12) IN rootdbs, PARTITION p_high REMAINDER IN rootdbs; "
				+ "CREATE INDEX %t_created ON %t (created_at)");
		db.assertRefused(table, table, "", RowPurgePlanIssue.Code.NO_UNIQUE_KEY);
	}

	@Test
	void refusesSkipLocked() throws Exception {
		String table = regular();
		db.assertRefused(table, table, "    skipLocked: true\n", RowPurgePlanIssue.Code.UNSUPPORTED_OPTION);
	}

	@Test
	void refusesARawTable() throws Exception {
		String table = table("CREATE RAW TABLE %t (" + COLUMNS + "); CREATE INDEX %t_created ON %t (created_at)");
		db.assertRefused(table, table, "", RowPurgePlanIssue.Code.UNSUPPORTED);
	}

	@Test
	void refusesATableReferencedByAForeignKey() throws Exception {
		String parent = regular();
		db.execute("CREATE TABLE " + parent + "_child (id INT8 PRIMARY KEY, parent_id INT8 REFERENCES " + parent
				+ " (id))");
		RowPurgePolicyResult result = db.assertRefused(parent, parent, "",
				RowPurgePlanIssue.Code.REFERENCED_BY_FOREIGN_KEY);
		assertEquals(RowPurgePolicyResult.Status.VALIDATION_FAILED, result.status());
	}

	@Test
	void aConcurrentUpdateThatEndsTheMatchKeepsTheRow() throws Exception {
		db.assertConcurrentUpdatesKeepTheRows(this::regular, table -> table);
	}

	@Test
	void aConcurrentUpdateThatEndsTheMatchKeepsTheRowOfAFragmentedTable() throws Exception {
		db.assertConcurrentUpdatesKeepTheRows(() -> fragmented("id"), table -> table);
	}

	@Test
	void inspectionQueriesDoNotGrowPerTable() throws Exception {
		db.assertInspectionQueriesDoNotGrowPerTable("informix",
				List.of(regular(), regular(), regular()).stream().map(t -> t.substring("informix.".length())).toList());
	}

	/**
	 * The JDBC query timeout ends a statement only after its lock wait, so the
	 * lock mode of the batch waits at most the statement timeout: a batch waiting
	 * longer than {@code statementTimeout}, within a {@code lockTimeout} of 60
	 * seconds, stops as a lock timeout.
	 */
	@Test
	void aStatementTimeoutStopsABatchWaitingForARowLock() throws Exception {
		assertTheWaitStops(Duration.ofSeconds(60), Duration.ofSeconds(2));
	}

	/** The lock timeout is {@code SET LOCK MODE TO WAIT}, in whole seconds. */
	@Test
	void aLockTimeoutStopsABatchWaitingForARowLock() throws Exception {
		assertTheWaitStops(Duration.ofSeconds(1), Duration.ofSeconds(60));
	}

	private void assertTheWaitStops(Duration lockTimeout, Duration statementTimeout) throws Exception {
		String table = regular();
		File policies = db.policies(table, "");
		// the first catalog queries are left out of the timed apply
		assertEquals(RowPurgePolicyResult.Status.CHANGES, db.plan(policies, null).status());
		try (Connection holder = dataSource.getConnection()) {
			holder.setAutoCommit(false);
			try (PreparedStatement update = holder
					.prepareStatement("UPDATE " + table + " SET status = 'CLOSED' WHERE id = 1")) {
				assertEquals(1, update.executeUpdate());
			}
			long started = System.nanoTime();
			RowPurgeTableResult result = db.apply(policies, null, lockTimeout, statementTimeout, true);
			long seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started);
			holder.rollback();
			assertEquals(FailureKind.LOCK_TIMEOUT, result.failureKind(),
					result.status() + " " + result.sqlState() + " " + result.message());
			assertTrue(seconds < 30, "stopped after " + seconds + " seconds");
			assertEquals(1, db.count(table + " WHERE id = 1"));
		}
	}

	@Test
	void aRestrictingForeignKeyFailsTheBatchInEachRun() throws Exception {
		String parent = regular();
		db.execute("CREATE TABLE " + parent + "_child (id INT8 PRIMARY KEY, parent_id INT8 REFERENCES " + parent
				+ " (id))");
		db.assertRestrictedReferenceFailsTheBatch(parent, parent, parent + "_child");
	}

	@Test
	void aCascadingForeignKeyDeletesTheChildren() throws Exception {
		String parent = regular();
		db.execute("CREATE TABLE " + parent + "_child (id INT8 PRIMARY KEY, parent_id INT8 REFERENCES " + parent
				+ " (id) ON DELETE CASCADE)");
		db.assertCascadeDeletesTheChildren(parent, parent, parent + "_child");
	}

	@Test
	void aConcurrentRunOfTheSameTableIsDeferred() throws Exception {
		String table = regular();
		db.assertConcurrentRunIsDeferred(table, table);
	}

	@Test
	void theEffectsOfADeleteTriggerAreOutsideTheCounts() throws Exception {
		String table = regular();
		db.execute("CREATE TABLE " + table + "_audit (id INT8)",
				"CREATE TRIGGER " + table + "_deleted DELETE ON " + table + " REFERENCING OLD AS o FOR EACH ROW "
						+ "(INSERT INTO " + table + "_audit (id) VALUES (o.id))");
		db.assertTriggerEffectsAreOutsideTheCounts(table, table, table + "_audit");
	}
}
