/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oracle;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Properties;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.Container;
import org.testcontainers.containers.GenericContainer;

import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;

/**
 * Row purge through the plan and apply commands on Oracle Database:
 * {@code DELETE ... AND ROWNUM <= ?} on regular and partitioned tables with a
 * {@code DATE} expiry column, the refusal of referenced tables, the protection
 * of rows that a concurrent transaction changes, inspection query counts and
 * restricting and cascading foreign keys, the statement timeout, concurrent
 * runs of a table and {@code DELETE} triggers. A subclass names the database,
 * started with {@link #allowOutOfBandBreaks(GenericContainer)} and connected
 * with {@link #inBandBreaks()}, so that a query timeout can cancel a batch that
 * waits for a row lock. See {@code docs/gradle-plugin/row-purge.md}.
 */
abstract class AbstractOracleRowPurgeDockerTest {

	private static int tables;

	@TempDir
	Path directory;

	private RowPurgeDockerScenarios db;

	private String schema;

	/** @return the database, which the subclass has started */
	protected abstract DataSource dataSource() throws SQLException;

	/** @return the schema of the user of {@link #dataSource()} */
	protected abstract String schema();

	@BeforeEach
	void scenarios() throws SQLException {
		db = new RowPurgeDockerScenarios(dataSource(), directory, true);
		schema = schema();
	}

	/** A table with a name of its own, also in a reused container. */
	private String table(String... definition) throws SQLException {
		String table = "RP_" + System.nanoTime() % 1_000_000_000L + "_" + ++tables;
		String[] sql = new String[definition.length];
		for (int i = 0; i < sql.length; i++) {
			sql[i] = definition[i].replace("%t", table);
		}
		db.execute(sql);
		db.insertRows(table);
		return table;
	}

	@Test
	void deletesTheApprovedRowsOfADateColumnInBatchesOfRownum() throws Exception {
		String table = table("CREATE TABLE %t (id NUMBER(19) PRIMARY KEY, created_at DATE NOT NULL, "
				+ "status VARCHAR2(10) NOT NULL)", "CREATE INDEX %t_C ON %t (created_at)");
		db.assertApprovedBatches(table, schema + "." + table, "\"CREATED_AT\" < CAST(? AS DATE)");
	}

	@Test
	void deletesFromAPartitionedTable() throws Exception {
		String table = table("CREATE TABLE %t (id NUMBER(19) NOT NULL, created_at TIMESTAMP NOT NULL, "
				+ "status VARCHAR2(10) NOT NULL, CONSTRAINT %t_PK PRIMARY KEY (id, created_at)) "
				+ "PARTITION BY RANGE (created_at) (PARTITION P2020 VALUES LESS THAN (TIMESTAMP '2021-01-01 00:00:00'), "
				+ "PARTITION PMAX VALUES LESS THAN (MAXVALUE))", "CREATE INDEX %t_C ON %t (created_at) LOCAL");
		db.assertFilteredDelete(table, schema + "." + table);
	}

	@Test
	void refusesAReferencedTable() throws Exception {
		String table = table(
				"CREATE TABLE %t (id NUMBER(19) PRIMARY KEY, created_at TIMESTAMP NOT NULL, "
						+ "status VARCHAR2(10) NOT NULL)",
				"CREATE INDEX %t_C ON %t (created_at)",
				"CREATE TABLE %t_K (id NUMBER(19) PRIMARY KEY, parent_id NUMBER(19) REFERENCES %t (id))");
		db.assertRefused(table, schema + "." + table, "", RowPurgePlanIssue.Code.REFERENCED_BY_FOREIGN_KEY);
	}

	@Test
	void aConcurrentUpdateThatEndsTheMatchKeepsTheRow() throws Exception {
		db.assertConcurrentUpdatesKeepTheRows(() -> table("CREATE TABLE %t (id NUMBER(19) PRIMARY KEY, "
				+ "created_at DATE NOT NULL, status VARCHAR2(10) NOT NULL)", "CREATE INDEX %t_C ON %t (created_at)"),
				table -> schema + "." + table);
	}

	private String regular(String... more) throws SQLException {
		String[] definition = new String[2 + more.length];
		definition[0] = "CREATE TABLE %t (id NUMBER(19) PRIMARY KEY, created_at TIMESTAMP NOT NULL, "
				+ "status VARCHAR2(10) NOT NULL)";
		definition[1] = "CREATE INDEX %t_C ON %t (created_at)";
		System.arraycopy(more, 0, definition, 2, more.length);
		return table(definition);
	}

	@Test
	void inspectionQueriesDoNotGrowPerTable() throws Exception {
		db.assertInspectionQueriesDoNotGrowPerTable(schema, List.of(regular(), regular(), regular()));
	}

	@Test
	void aRestrictingForeignKeyFailsTheBatchInEachRun() throws Exception {
		String table = regular("CREATE TABLE %t_K (id NUMBER(19) PRIMARY KEY, parent_id NUMBER(19) REFERENCES %t (id))");
		db.assertRestrictedReferenceFailsTheBatch(table, schema + "." + table, table + "_K");
	}

	@Test
	void aCascadingForeignKeyDeletesTheChildren() throws Exception {
		String table = regular("CREATE TABLE %t_K (id NUMBER(19) PRIMARY KEY, parent_id NUMBER(19) REFERENCES %t (id) "
				+ "ON DELETE CASCADE)");
		db.assertCascadeDeletesTheChildren(table, schema + "." + table, table + "_K");
	}

	/**
	 * Removes {@code DISABLE_OOB=ON} and {@code BREAK_POLL_SKIP} from the
	 * {@code sqlnet.ora} of the server, which the gvenzl Oracle Free image sets.
	 * With them the server notices a cancel only while it polls, as a query that
	 * reads rows does: a session that sleeps or waits for a row lock was not
	 * cancelled at all. A new connection reads the file again.
	 *
	 * @param oracle the started container
	 */
	protected static void allowOutOfBandBreaks(GenericContainer<?> oracle) throws Exception {
		Container.ExecResult result = oracle.execInContainer("bash", "-c",
				"sed -i '/^DISABLE_OOB/d;/^BREAK_POLL_SKIP/d' \"$ORACLE_HOME/network/admin/sqlnet.ora\"");
		if (result.getExitCode() != 0) {
			throw new IllegalStateException("sqlnet.ora was not changed: " + result.getStderr());
		}
	}

	/**
	 * Connection properties that send the cancel of a statement in band. The
	 * driver sends it out of band by default, as TCP urgent data, which the Docker
	 * port forwarding of Windows drops: the query timeout then cancelled nothing.
	 *
	 * @return {@code oracle.net.disableOob=true}
	 */
	protected static Properties inBandBreaks() {
		Properties properties = new Properties();
		properties.setProperty("oracle.net.disableOob", "true");
		return properties;
	}

	@Test
	void aStatementTimeoutStopsABatchWaitingForARowLock() throws Exception {
		String table = regular();
		db.assertStatementTimeoutStopsTheBatch(table, schema + "." + table);
	}

	@Test
	void aConcurrentRunOfTheSameTableIsDeferred() throws Exception {
		String table = regular();
		db.assertConcurrentRunIsDeferred(table, schema + "." + table);
	}

	@Test
	void theEffectsOfADeleteTriggerAreOutsideTheCounts() throws Exception {
		String table = regular("CREATE TABLE %t_A (id NUMBER(19))", "CREATE TRIGGER %t_T AFTER DELETE ON %t FOR EACH ROW "
				+ "BEGIN INSERT INTO %t_A (id) VALUES (:OLD.id); END;");
		db.assertTriggerEffectsAreOutsideTheCounts(table, schema + "." + table, table + "_A");
	}
}
