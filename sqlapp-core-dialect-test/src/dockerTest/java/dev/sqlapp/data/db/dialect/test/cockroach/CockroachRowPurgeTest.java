/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.cockroach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import dev.sqlapp.data.db.dialect.cockroach.purge.CockroachRowPurgeSupport;
import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicyResult;

/**
 * Row purge through the plan and apply commands on CockroachDB 25.4: the batch
 * by {@code DELETE ... LIMIT ?} with and without a key, approval, the refusal of
 * {@code skipLocked} and of hash-sharded expiry indexes, foreign keys,
 * concurrent updates and runs in this JVM, the timeouts of a waiting batch and
 * the {@code IN_JVM_RUN_LOCK} warning. See
 * {@code docs/gradle-plugin/row-purge.md}.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CockroachRowPurgeTest {

	@TempDir
	Path directory;

	private GenericContainer<?> database;

	private PGSimpleDataSource dataSource;

	private int tables;

	private RowPurgeDockerScenarios db;

	protected String image() {
		return "cockroachdb/cockroach:v25.4.24";
	}

	@BeforeAll
	void start() throws Exception {
		database = new GenericContainer<>(DockerImageName.parse(image()))
				.withCreateContainerCmdModifier(cmd -> cmd.withEntrypoint("/cockroach/cockroach"))
				.withExposedPorts(26257)
				.withCommand("start-single-node", "--insecure", "--listen-addr=0.0.0.0:26257",
						"--store=type=mem,size=0.25", "--cache=64MiB", "--max-sql-memory=256MiB")
				.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(3)));
		database.start();
		dataSource = new PGSimpleDataSource();
		dataSource.setUrl("jdbc:postgresql://" + database.getHost() + ":" + database.getMappedPort(26257)
				+ "/defaultdb?sslmode=disable&connectTimeout=5&socketTimeout=120");
		dataSource.setUser("root");
		SQLException last = null;
		for (int attempt = 0; attempt < 60; attempt++) {
			try (Connection connection = dataSource.getConnection();
					Statement statement = connection.createStatement()) {
				statement.execute("SELECT 1");
				return;
			} catch (SQLException e) {
				last = e;
				Thread.sleep(1000);
			}
		}
		throw new IllegalStateException("CockroachDB did not become ready", last);
	}

	@AfterAll
	void stop() {
		if (database != null) {
			database.stop();
		}
	}

	@BeforeEach
	void scenarios() {
		db = new RowPurgeDockerScenarios((DataSource) dataSource, directory, false);
	}

	/** A table with 25 expired rows, 20 of them closed, and 5 current rows. */
	private String table(String definition) throws SQLException {
		String table = "purge_" + ++tables;
		db.execute(definition.replace("%t", table).split(";\\s*"));
		db.insertRows("public." + table);
		return table;
	}

	private String regular() throws SQLException {
		return table("CREATE TABLE public.%t (id INT8 PRIMARY KEY, created_at TIMESTAMP NOT NULL, "
				+ "status STRING NOT NULL); CREATE INDEX %t_created ON public.%t (created_at)");
	}

	/** Without a primary key, CockroachDB keys the rows by a hidden {@code rowid}. */
	private String keyless() throws SQLException {
		return table("CREATE TABLE public.%t (id INT8, created_at TIMESTAMP NOT NULL, status STRING NOT NULL); "
				+ "CREATE INDEX %t_created ON public.%t (created_at)");
	}

	@Test
	void deletesTheApprovedRowsOfARegularTableInBatches() throws Exception {
		String table = regular();
		RowPurgePolicyResult planned = db.assertApprovedBatches("public." + table, "public." + table,
				"WHERE \"created_at\" < ? LIMIT ?");
		assertEquals(CockroachRowPurgeSupport.LIMIT_STRATEGY.id(), planned.plan().target().batchStrategy());
		assertTrue(planned.issues().stream()
				.anyMatch(i -> i.code() == RowPurgePlanIssue.Code.IN_JVM_RUN_LOCK && !i.isError()),
				planned.issues().toString());
		assertFalse(planned.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.MISSING_INDEX),
				planned.issues().toString());
	}

	@Test
	void deletesTheApprovedRowsOfATableWithoutAKeyInBatches() throws Exception {
		String table = keyless();
		RowPurgePolicyResult planned = db.assertApprovedBatches("public." + table, "public." + table, "LIMIT ?");
		assertEquals(List.of(), planned.plan().target().rowIdentityColumns());
	}

	@Test
	void deletesTheFilteredRows() throws Exception {
		String table = regular();
		db.assertFilteredDelete("public." + table, "public." + table);
	}

	@Test
	void refusesSkipLocked() throws Exception {
		String table = regular();
		db.assertRefused("public." + table, "public." + table, "    skipLocked: true\n",
				RowPurgePlanIssue.Code.UNSUPPORTED_OPTION);
	}

	/** The first key column of a hash-sharded index is its hidden shard column. */
	@Test
	void aHashShardedIndexIsNotARangeIndex() throws Exception {
		String table = table("CREATE TABLE public.%t (id INT8 PRIMARY KEY, created_at TIMESTAMP NOT NULL, "
				+ "status STRING NOT NULL); CREATE INDEX %t_created ON public.%t (created_at) USING HASH");
		db.assertRefused("public." + table, "public." + table, "", RowPurgePlanIssue.Code.MISSING_INDEX);
	}

	@Test
	void refusesATableReferencedByAForeignKey() throws Exception {
		String parent = regular();
		db.execute("CREATE TABLE public." + parent + "_child (id INT8 PRIMARY KEY, parent_id INT8 REFERENCES public."
				+ parent + " (id))");
		RowPurgePolicyResult result = db.assertRefused("public." + parent, "public." + parent, "",
				RowPurgePlanIssue.Code.REFERENCED_BY_FOREIGN_KEY);
		assertEquals(RowPurgePolicyResult.Status.VALIDATION_FAILED, result.status());
	}

	@Test
	void aConcurrentUpdateThatEndsTheMatchKeepsTheRow() throws Exception {
		db.assertConcurrentUpdatesKeepTheRows(() -> "public." + regular(), table -> table);
	}

	@Test
	void inspectionQueriesDoNotGrowPerTable() throws Exception {
		db.assertInspectionQueriesDoNotGrowPerTable("public", List.of(regular(), regular(), regular()));
	}

	@Test
	void aStatementTimeoutStopsABatchWaitingForARowLock() throws Exception {
		String table = "public." + regular();
		db.assertStatementTimeoutStopsTheBatch(table, table);
	}

	@Test
	void aRestrictingForeignKeyFailsTheBatchInEachRun() throws Exception {
		String parent = "public." + regular();
		db.execute("CREATE TABLE " + parent + "_child (id INT8 PRIMARY KEY, parent_id INT8 REFERENCES " + parent
				+ " (id))");
		db.assertRestrictedReferenceFailsTheBatch(parent, parent, parent + "_child");
	}

	@Test
	void aCascadingForeignKeyDeletesTheChildren() throws Exception {
		String parent = "public." + regular();
		db.execute("CREATE TABLE " + parent + "_child (id INT8 PRIMARY KEY, parent_id INT8 REFERENCES " + parent
				+ " (id) ON DELETE CASCADE)");
		db.assertCascadeDeletesTheChildren(parent, parent, parent + "_child");
	}

	/** The run lock in this JVM keeps a second run of the same table out. */
	@Test
	void aConcurrentRunOfTheSameTableIsDeferred() throws Exception {
		String table = "public." + regular();
		db.assertConcurrentRunIsDeferred(table, table);
	}
}
