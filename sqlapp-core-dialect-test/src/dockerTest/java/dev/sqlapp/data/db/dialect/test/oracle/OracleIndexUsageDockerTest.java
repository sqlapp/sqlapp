/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.indexusage.IndexInfo;
import dev.sqlapp.data.db.indexusage.IndexUsageAnalysis;
import dev.sqlapp.data.db.indexusage.IndexUsageOptions;
import dev.sqlapp.data.db.indexusage.IndexUsageReport;
import oracle.jdbc.pool.OracleDataSource;

/**
 * Index usage report on real Oracle databases. The server writes the usage only
 * every 15 minutes, so this test writes its rows itself.
 */
class OracleIndexUsageDockerTest {

	private static final String PASSWORD = "testpass";

	private static final IndexUsageOptions NO_PERIOD = options(Duration.ZERO);

	private static IndexUsageOptions options(final Duration period) {
		return new IndexUsageOptions(List.of("TEST"), List.of(), period, Duration.ofSeconds(60));
	}

	private static IndexUsageReport report(final Connection connection, final IndexUsageOptions options)
			throws SQLException {
		return IndexUsageAnalysis.report(connection, DialectResolver.getInstance().getDialect(connection), options);
	}

	private static List<String> candidates(final IndexUsageReport report) {
		return report.candidates().stream()
				.map(candidate -> candidate.index().target().name() + " " + candidate.kinds()
						+ (candidate.coveredBy() == null ? "" : " " + candidate.coveredBy().target().name()))
				.sorted().toList();
	}

	private static IndexInfo index(final Connection connection, final String name) throws SQLException {
		return DialectResolver.getInstance().getDialect(connection).createIndexUsageReader().read(connection, 60)
				.indexes().stream().filter(index -> name.equals(index.target().name())).findFirst().orElseThrow();
	}

	private static Connection connect(final GenericContainer<?> container, final String service, final String user,
			final String password) throws SQLException {
		final OracleDataSource dataSource = new OracleDataSource();
		dataSource.setURL("jdbc:oracle:thin:@//" + container.getHost() + ":" + container.getMappedPort(1521) + "/"
				+ service);
		dataSource.setUser(user);
		dataSource.setPassword(password);
		return dataSource.getConnection();
	}

	private static void execute(final Statement statement, final String... sqls) throws SQLException {
		for (final String sql : sqls) {
			statement.execute(sql);
		}
	}

	private static void createObjects(final Statement statement) throws SQLException {
		execute(statement, "CREATE TABLE parent (id NUMBER CONSTRAINT pk_parent PRIMARY KEY)",
				"CREATE TABLE t (id NUMBER CONSTRAINT pk_t PRIMARY KEY, a NUMBER, b NUMBER, c VARCHAR2(100), "
						+ "parent_id NUMBER CONSTRAINT fk_parent REFERENCES parent (id), u NUMBER)",
				"INSERT INTO t (id, a, b, c, u) SELECT LEVEL, LEVEL, LEVEL, 'c' || LEVEL, LEVEL FROM DUAL "
						+ "CONNECT BY LEVEL <= 100",
				"CREATE INDEX i_a ON t (a)", "CREATE INDEX i_a_b ON t (a, b)", "CREATE INDEX i_a_desc ON t (a DESC)",
				"CREATE INDEX i_a_desc_b ON t (a DESC, b)", "CREATE INDEX i_expression ON t (UPPER(c))",
				"CREATE INDEX i_parent ON t (parent_id)", "CREATE INDEX i_reverse ON t (b) REVERSE",
				"CREATE INDEX i_reverse_a ON t (b, a) REVERSE", "CREATE INDEX i_hidden ON t (c, a) INVISIBLE",
				"CREATE INDEX i_unusable ON t (c, b)", "ALTER INDEX i_unusable UNUSABLE",
				"CREATE UNIQUE INDEX ux_u ON t (u)",
				"CREATE TABLE iot (a NUMBER, b NUMBER, CONSTRAINT pk_iot PRIMARY KEY (a, b)) ORGANIZATION INDEX",
				"CREATE TABLE pt (id NUMBER, d NUMBER, e NUMBER) PARTITION BY RANGE (id) "
						+ "(PARTITION p0 VALUES LESS THAN (10), PARTITION p1 VALUES LESS THAN (MAXVALUE))",
				"CREATE INDEX i_local ON pt (d) LOCAL", "CREATE INDEX i_global ON pt (d, e)",
				"CREATE INDEX i_broken ON pt (e) LOCAL", "ALTER INDEX i_broken MODIFY PARTITION p0 UNUSABLE");
	}

	@ParameterizedTest
	@CsvSource({ "gvenzl/oracle-xe:18-slim-faststart, XEPDB1", "gvenzl/oracle-free:23-slim-faststart, FREEPDB1" })
	void reports(final String image, final String service) throws Exception {
		try (GenericContainer<?> container = new GenericContainer<>(image).withExposedPorts(1521)
				.withEnv("ORACLE_PASSWORD", PASSWORD).withEnv("APP_USER", "test").withEnv("APP_USER_PASSWORD", PASSWORD)
				.withEnv("TZ", "Asia/Tokyo").waitingFor(Wait.forLogMessage(".*DATABASE IS READY TO USE!.*", 1)
						.withStartupTimeout(Duration.ofMinutes(5)))) {
			container.start();
			try (Connection test = connect(container, service, "test", PASSWORD);
					Connection sys = connect(container, service, "sys as sysdba", PASSWORD);
					Statement statement = test.createStatement();
					Statement admin = sys.createStatement()) {
				createObjects(statement);
				final List<String> covered = List.of("I_A [REDUNDANT] I_A_B", "I_A_DESC [REDUNDANT] I_A_DESC_B");

				final IndexUsageReport limited = report(test, NO_PERIOD);
				assertEquals(covered, candidates(limited), "needs no privilege");
				assertNotNull(limited.incompleteReason());
				assertTrue(limited.usageUndecided().contains("SELECT_CATALOG_ROLE"), limited.usageUndecided());
				assertEquals(3, limited.unusableIndexes(), "invisible, unusable, and unusable in part");
				assertNull(index(test, "I_A").sizeBytes());

				execute(admin, "GRANT SELECT_CATALOG_ROLE TO test",
						"INSERT INTO sys.wri$_index_usage (obj#, total_exec_count, total_access_count, last_used) "
								+ "SELECT object_id, 5, 7, SYSDATE FROM dba_objects WHERE owner = 'TEST' "
								+ "AND object_name IN ('I_A_B', 'I_A_DESC_B')");
				try (Connection connection = connect(container, service, "test", PASSWORD)) {
					final IndexUsageReport sampled = report(connection, NO_PERIOD);
					assertEquals(covered, candidates(sampled), "a sample does not show that an index is unused");
					assertTrue(sampled.usageUndecided().contains("sample"), sampled.usageUndecided());
					assertNull(sampled.incompleteReason());
					final List<String> withoutRead = List.of("I_A", "I_A_DESC", "I_EXPRESSION", "I_GLOBAL", "I_LOCAL",
							"I_PARENT", "I_REVERSE", "I_REVERSE_A");
					assertEquals(withoutRead,
							sampled.undecided().stream().map(index -> index.target().name()).sorted().toList());
					final IndexInfo used = index(connection, "I_A_B");
					assertEquals(7, used.reads());
					assertTrue(Duration.between(used.lastRead(), sampled.readAt()).abs().toMinutes() < 5, "time zone");
					assertTrue(Duration.between(used.notBefore(), sampled.readAt()).abs().toMinutes() < 5, "time zone");
					assertTrue(used.sizeBytes() > 0);
					assertTrue(index(connection, "I_LOCAL").sizeBytes() >= 0);
					assertEquals("NORMAL (UPPER(\"C\"))", index(connection, "I_EXPRESSION").definition());
					assertEquals(IndexInfo.Role.PRIMARY_KEY, index(connection, "PK_IOT").role());

					admin.execute("ALTER SYSTEM SET \"_iut_stat_collection_type\" = ALL SCOPE = MEMORY");
					final IndexUsageReport all = report(connection, NO_PERIOD);
					assertEquals(List.of("I_A [REDUNDANT, UNUSED] I_A_B", "I_A_DESC [REDUNDANT, UNUSED] I_A_DESC_B",
							"I_EXPRESSION [UNUSED]", "I_GLOBAL [UNUSED]", "I_LOCAL [UNUSED]", "I_PARENT [UNUSED]",
							"I_REVERSE [UNUSED]", "I_REVERSE_A [UNUSED]"), candidates(all));
					assertTrue(all.candidates().stream()
							.filter(candidate -> "I_PARENT".equals(candidate.index().target().name()))
							.allMatch(candidate -> candidate.cautions().getFirst().contains("FK_PARENT")));
					assertNull(all.countersSince(), "the time of the change is not recorded");
					final IndexUsageReport young = report(connection, options(Duration.ofDays(30)));
					assertEquals(covered, candidates(young));
					assertEquals(withoutRead.size(), young.undecided().size());
				}
			}
		}
	}
}
