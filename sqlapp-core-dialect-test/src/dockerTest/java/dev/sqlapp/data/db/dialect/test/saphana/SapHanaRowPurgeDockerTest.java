/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.saphana;

import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.DockerImageName;

import com.sap.db.jdbcext.DataSourceSAP;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;

/**
 * Row purge through the plan and apply commands on SAP HANA express 2.0: the
 * key-based batch on regular and partitioned tables, and the refusal of tables
 * without a unique key or referenced by a foreign key. See
 * {@code docs/gradle-plugin/row-purge.md}.
 */
class SapHanaRowPurgeDockerTest {

	private static final String PASSWORD = "HxeTest9xA";
	private static final String PASSWORD_JSON = "{\"master_password\":\"" + PASSWORD + "\"}";
	private static final GenericContainer<?> HANA = ReusableTestcontainers
			.configure(new GenericContainer<>(DockerImageName.parse("saplabs/hanaexpress:2.00.088.00.20251110.1"))
					.withCopyToContainer(Transferable.of(PASSWORD_JSON), "/hana/password.json")
					.withCommand("--passwords-url", "file:///hana/password.json", "--agree-to-sap-license",
							"--dont-check-system")
					.withExposedPorts(39041)
					.withCreateContainerCmdModifier(
							command -> command.withHostName("hxehost").getHostConfig().withShmSize(1L << 30))
					.waitingFor(
							Wait.forLogMessage(".*Startup finished.*", 1).withStartupTimeout(Duration.ofMinutes(30))));

	private static final String SCHEMA = "RP" + System.nanoTime() % 1_000_000L;

	private static DataSourceSAP dataSource;

	private static int tables;

	@TempDir
	Path directory;

	private RowPurgeDockerScenarios db;

	@BeforeAll
	static void start() throws SQLException {
		ReusableTestcontainers.start(HANA);
		dataSource = new DataSourceSAP();
		dataSource.setUrl("jdbc:sap://" + HANA.getHost() + ":" + HANA.getMappedPort(39041) + "/?databaseName=HXE");
		dataSource.setUser("SYSTEM");
		dataSource.setPassword(PASSWORD);
		new RowPurgeDockerScenarios(dataSource, null, true).execute("CREATE SCHEMA " + SCHEMA);
	}

	@AfterAll
	static void stop() {
		ReusableTestcontainers.stop(HANA);
	}

	@BeforeEach
	void scenarios() {
		db = new RowPurgeDockerScenarios(dataSource, directory, true);
	}

	private String table(String... definition) throws SQLException {
		String table = SCHEMA + ".PURGE_" + ++tables;
		String[] sql = new String[definition.length];
		for (int i = 0; i < sql.length; i++) {
			sql[i] = definition[i].replace("%t", table);
		}
		db.execute(sql);
		db.insertRows(table);
		return table;
	}

	@Test
	void deletesTheApprovedRowsInKeyBatches() throws Exception {
		String table = table("CREATE COLUMN TABLE %t (id BIGINT PRIMARY KEY, created_at TIMESTAMP NOT NULL, "
				+ "status NVARCHAR(10) NOT NULL)", "CREATE INDEX %t_C ON %t (created_at)");
		db.assertApprovedBatches(table, table, "LIMIT ?");
	}

	@Test
	void deletesFromAPartitionedTable() throws Exception {
		String table = table(
				"CREATE COLUMN TABLE %t (id BIGINT NOT NULL, created_at TIMESTAMP NOT NULL, "
						+ "status NVARCHAR(10) NOT NULL, PRIMARY KEY (id, created_at)) PARTITION BY RANGE (created_at) "
						+ "(PARTITION '2019-01-01' <= VALUES < '2021-01-01', PARTITION OTHERS)",
				"CREATE INDEX %t_C ON %t (created_at)");
		db.assertFilteredDelete(table, table);
	}

	@Test
	void refusesTablesWithoutAUniqueKeyOrReferencedByAForeignKey() throws Exception {
		String keyless = table(
				"CREATE COLUMN TABLE %t (id BIGINT, created_at TIMESTAMP NOT NULL, " + "status NVARCHAR(10) NOT NULL)",
				"CREATE INDEX %t_C ON %t (created_at)");
		db.assertRefused(keyless, keyless, "", RowPurgePlanIssue.Code.NO_UNIQUE_KEY);

		String parent = table(
				"CREATE COLUMN TABLE %t (id BIGINT PRIMARY KEY, created_at TIMESTAMP NOT NULL, "
						+ "status NVARCHAR(10) NOT NULL)",
				"CREATE INDEX %t_C ON %t (created_at)",
				"CREATE COLUMN TABLE %t_K (id BIGINT PRIMARY KEY, parent_id BIGINT REFERENCES %t (id))");
		db.assertRefused(parent, parent, "", RowPurgePlanIssue.Code.REFERENCED_BY_FOREIGN_KEY);
	}

	@Test
	void aConcurrentUpdateThatEndsTheMatchKeepsTheRow() throws Exception {
		db.assertConcurrentUpdatesKeepTheRows(() -> table("CREATE COLUMN TABLE %t (id BIGINT PRIMARY KEY, "
				+ "created_at TIMESTAMP NOT NULL, status NVARCHAR(10) NOT NULL)", "CREATE INDEX %t_C ON %t (created_at)"),
				table -> table);
	}

	private String regular(String... more) throws SQLException {
		String[] definition = new String[2 + more.length];
		definition[0] = "CREATE COLUMN TABLE %t (id BIGINT PRIMARY KEY, created_at TIMESTAMP NOT NULL, "
				+ "status NVARCHAR(10) NOT NULL)";
		definition[1] = "CREATE INDEX %t_C ON %t (created_at)";
		System.arraycopy(more, 0, definition, 2, more.length);
		return table(definition);
	}

	@Test
	void inspectionQueriesDoNotGrowPerTable() throws Exception {
		List<String> names = new ArrayList<>();
		for (int i = 0; i < 3; i++) {
			names.add(regular().substring(SCHEMA.length() + 1));
		}
		db.assertInspectionQueriesDoNotGrowPerTable(SCHEMA, names);
	}

	@Test
	void aStatementTimeoutStopsABatchWaitingForARowLock() throws Exception {
		String table = regular();
		db.assertStatementTimeoutStopsTheBatch(table, table);
	}

	@Test
	void aRestrictingForeignKeyFailsTheBatchInEachRun() throws Exception {
		String table = regular("CREATE COLUMN TABLE %t_K (id BIGINT PRIMARY KEY, parent_id BIGINT REFERENCES %t (id))");
		db.assertRestrictedReferenceFailsTheBatch(table, table, table + "_K");
	}

	@Test
	void aCascadingForeignKeyDeletesTheChildren() throws Exception {
		String table = regular("CREATE COLUMN TABLE %t_K (id BIGINT PRIMARY KEY, parent_id BIGINT REFERENCES %t (id) "
				+ "ON DELETE CASCADE)");
		db.assertCascadeDeletesTheChildren(table, table, table + "_K");
	}

	@Test
	void aConcurrentRunOfTheSameTableIsDeferred() throws Exception {
		String table = regular();
		db.assertConcurrentRunIsDeferred(table, table);
	}

	@Test
	void theEffectsOfADeleteTriggerAreOutsideTheCounts() throws Exception {
		String table = regular("CREATE COLUMN TABLE %t_A (id BIGINT)", "CREATE TRIGGER %t_T AFTER DELETE ON %t "
				+ "REFERENCING OLD ROW O FOR EACH ROW BEGIN INSERT INTO %t_A (id) VALUES (:O.ID); END");
		db.assertTriggerEffectsAreOutsideTheCounts(table, table, table + "_A");
	}
}
