/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.informix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.logging.Logger;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.maintenance.partition.PartitionParentApplyResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult;

/**
 * Real-engine verification of IBM Informix 14.10 empty-table partition
 * initialization ({@code ALTER FRAGMENT ON TABLE ... INIT FRAGMENT BY EXPRESSION}),
 * subsequent {@code ahead} creation, and non-empty guard.
 */
class InformixPartitionInitializeDockerTest {

	private static final String INFORMIX_ENVIRONMENT = "for candidate in /opt/ibm/informix /opt/ibm/informix/v*; do "
			+ "if [ -x \"$candidate/bin/dbaccess\" ]; then export INFORMIXDIR=\"$candidate\"; break; fi; done; "
			+ "test -n \"$INFORMIXDIR\" || exit 1; "
			+ "export INFORMIXSERVER=informix LD_LIBRARY_PATH=\"$INFORMIXDIR/lib:$INFORMIXDIR/lib/esql\"; ";

	private static final GenericContainer<?> INFORMIX = ReusableTestcontainers
			.configure(new GenericContainer<>(DockerImageName.parse(System.getProperty("sqlapp.test.informix.image",
					"icr.io/informix/informix-developer-database:14.10.FC9W1DE"))).withEnv("LICENSE", "accept")
					.withEnv("STORAGE", "local").withEnv("SIZE", "small").withExposedPorts(9088)
					.waitingFor(Wait
							.forSuccessfulCommand("sh -c '" + INFORMIX_ENVIRONMENT
									+ "\"$INFORMIXDIR/bin/dbaccess\" sysmaster - </dev/null'")
							.withStartupTimeout(Duration.ofMinutes(3))));

	@TempDir
	Path directory;

	@BeforeAll
	static void start() {
		ReusableTestcontainers.start(INFORMIX);
	}

	@AfterAll
	static void stop() {
		ReusableTestcontainers.stop(INFORMIX);
	}

	@Test
	void initializesEmptyTableWithInitFragmentByExpressionAndAddsAheadPeriod() throws Exception {
		String database = "ifxinit_" + Long.toUnsignedString(System.nanoTime(), 36);
		String endpoint = "jdbc:informix-sqli://localhost:" + INFORMIX.getMappedPort(9088) + "/";
		String options = ":INFORMIXSERVER=informix;DELIMIDENT=Y";
		try (Connection setup = DriverManager.getConnection(endpoint + "sysmaster" + options, "informix", "in4mix");
				Statement st = setup.createStatement()) {
			st.execute("CREATE DATABASE " + database + " WITH LOG");
		}
		String jdbcUrl = endpoint + database + options;
		DataSource ds = dataSource(jdbcUrl, "informix", "in4mix");

		LocalDate currentMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
		LocalDate startMonth = currentMonth.minusMonths(1);
		Instant baseTime = currentMonth.plusDays(10).atStartOfDay(ZoneOffset.UTC).toInstant();

		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
			st.execute("CREATE TABLE init_events ("
					+ "id BIGINT NOT NULL, created_at DATE NOT NULL, status VARCHAR(16), "
					+ "PRIMARY KEY (id, created_at))");
			st.execute("CREATE TABLE nonempty_events ("
					+ "id BIGINT NOT NULL, created_at DATE NOT NULL, "
					+ "PRIMARY KEY (id, created_at))");
			st.execute("INSERT INTO nonempty_events VALUES (1, MDY(6, 1, 2026))");
		}

		Path policy = directory.resolve("init-policy.yaml");
		Files.writeString(policy, """
				partitions:
				  - id: init-events
				    table: informix.init_events
				    interval: MONTH
				    timeZone: UTC
				    ahead: 1
				    partitionBy: created_at
				    start: "%s"
				""".formatted(startMonth.toString()), StandardCharsets.UTF_8);

		PlanMaintenanceCommand plan = new PlanMaintenanceCommand();
		plan.setDataSource(ds);
		plan.setPolicyFile(policy.toFile());
		plan.setBaseTime(baseTime);
		plan.run();
		PartitionPolicyResult planned = plan.getPartitionResult().results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, planned.status(), () -> planned.issues().toString());
		assertEquals(3, planned.plan().initialization().initialPartitions().size());

		ApplyMaintenanceCommand apply = new ApplyMaintenanceCommand();
		apply.setDataSource(ds);
		apply.setPolicyFile(policy.toFile());
		apply.setRunDirectory(directory.resolve("runs-1").toFile());
		apply.run();
		assertEquals(PartitionParentApplyResult.Status.APPLIED,
				apply.getPartitionResult().results().getFirst().status());

		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement();
				ResultSet rs = st.executeQuery(
						"SELECT COUNT(*) FROM sysfragments f JOIN systables t ON f.tabid = t.tabid "
								+ "WHERE t.tabname = 'init_events' AND f.fragtype = 'T'")) {
			assertTrue(rs.next());
			assertEquals(3, rs.getInt(1));
		}

		// Next run with ahead: 2 adds a 4th expression fragment.
		Files.writeString(policy, """
				partitions:
				  - id: init-events
				    table: informix.init_events
				    interval: MONTH
				    timeZone: UTC
				    ahead: 2
				    partitionBy: created_at
				    start: "%s"
				""".formatted(startMonth.toString()), StandardCharsets.UTF_8);

		ApplyMaintenanceCommand applyAhead = new ApplyMaintenanceCommand();
		applyAhead.setDataSource(ds);
		applyAhead.setPolicyFile(policy.toFile());
		applyAhead.setRunDirectory(directory.resolve("runs-2").toFile());
		applyAhead.run();
		assertEquals(PartitionParentApplyResult.Status.APPLIED,
				applyAhead.getPartitionResult().results().getFirst().status());

		try (Connection conn = ds.getConnection(); Statement st = conn.createStatement();
				ResultSet rs = st.executeQuery(
						"SELECT COUNT(*) FROM sysfragments f JOIN systables t ON f.tabid = t.tabid "
								+ "WHERE t.tabname = 'init_events' AND f.fragtype = 'T'")) {
			assertTrue(rs.next());
			assertEquals(4, rs.getInt(1));
		}

		// Non-empty table fails with TABLE_NOT_EMPTY.
		Path nonEmptyPolicy = directory.resolve("nonempty-policy.yaml");
		Files.writeString(nonEmptyPolicy, """
				partitions:
				  - id: nonempty-events
				    table: informix.nonempty_events
				    interval: MONTH
				    timeZone: UTC
				    ahead: 1
				    partitionBy: created_at
				""", StandardCharsets.UTF_8);
		PlanMaintenanceCommand nonEmptyPlan = new PlanMaintenanceCommand();
		nonEmptyPlan.setDataSource(ds);
		nonEmptyPlan.setPolicyFile(nonEmptyPolicy.toFile());
		nonEmptyPlan.setBaseTime(baseTime);
		nonEmptyPlan.setFailOnProblems(false);
		nonEmptyPlan.run();
		PartitionPolicyResult nonEmpty = nonEmptyPlan.getPartitionResult().results().getFirst();
		assertEquals(PartitionPolicyResult.Status.VALIDATION_FAILED, nonEmpty.status());
		assertTrue(nonEmpty.issues().stream().anyMatch(i -> i.code() == PartitionPlanIssue.Code.TABLE_NOT_EMPTY),
				() -> nonEmpty.issues().toString());
	}

	private static DataSource dataSource(String jdbcUrl, String user, String password) {
		return new DataSource() {
			@Override
			public Connection getConnection() throws SQLException {
				return DriverManager.getConnection(jdbcUrl, user, password);
			}

			@Override
			public Connection getConnection(String u, String p) throws SQLException {
				return DriverManager.getConnection(jdbcUrl, u, p);
			}

			@Override
			public PrintWriter getLogWriter() {
				return null;
			}

			@Override
			public void setLogWriter(PrintWriter out) {
			}

			@Override
			public void setLoginTimeout(int seconds) {
			}

			@Override
			public int getLoginTimeout() {
				return 0;
			}

			@Override
			public Logger getParentLogger() {
				return Logger.getGlobal();
			}

			@Override
			public <T> T unwrap(Class<T> iface) throws SQLException {
				throw new SQLException("Not a wrapper");
			}

			@Override
			public boolean isWrapperFor(Class<?> iface) {
				return false;
			}
		};
	}
}
