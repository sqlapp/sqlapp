/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.tidb;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.indexusage.IndexUsageAnalysis;
import dev.sqlapp.data.db.indexusage.IndexUsageOptions;
import dev.sqlapp.data.db.indexusage.IndexUsageReport;

/** Index usage report on real TiDB containers (v7.5 and v8.x). */
class TiDbIndexUsageDockerTest {
	private static String database;

	@BeforeAll
	static void setUp() throws Exception {
		database = TiDbTestServer.createDatabase("ti_idxuse_");
	}

	@AfterAll
	static void tearDown() throws Exception {
		TiDbTestServer.dropDatabase(database);
	}

	private static IndexUsageOptions options(final Duration period) {
		return new IndexUsageOptions(List.of(database), List.of(), period, Duration.ofSeconds(60));
	}

	private static IndexUsageReport report(final Connection connection, final Duration period) throws SQLException {
		return IndexUsageAnalysis.report(connection, DialectResolver.getInstance().getDialect(connection),
				options(period));
	}

	private static List<String> candidates(final IndexUsageReport report) {
		return report.candidates().stream()
				.map(candidate -> candidate.index().target().name() + " " + candidate.kinds()
						+ (candidate.coveredBy() == null ? "" : " " + candidate.coveredBy().target().name()))
				.sorted().toList();
	}

	@Test
	void reportsRedundantDuplicateAndUnusedIndexes() throws Exception {
		final String limitedUser = "idxu_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
		final String password = "idxu-pass-123";
		try (Connection connection = TiDbTestServer.connect(database, null);
				Statement statement = connection.createStatement()) {
			final String version = connection.getMetaData().getDatabaseProductVersion();
			final boolean tidb8OrLater = version.contains("-TiDB-v8.");

			statement.execute("CREATE TABLE parent (id INT PRIMARY KEY)");
			statement.execute("CREATE TABLE t (id INT PRIMARY KEY, a INT, b INT, d INT, p INT, "
					+ "UNIQUE KEY ud (d), KEY i_d (d), KEY i_id (id), KEY i_a (a), KEY i_a_b (a, b), KEY i_b (b), "
					+ "KEY i_p (p), KEY i_inv (b, a) INVISIBLE, FOREIGN KEY (p) REFERENCES parent (id))");
			statement.execute("INSERT INTO parent VALUES (1)");
			statement.execute("INSERT INTO t VALUES (1, 1, 1, 1, 1), (2, 2, 2, 2, 1)");

			final IndexUsageReport immediate = report(connection, Duration.ZERO);
			assertEquals(1, immediate.unusableIndexes(), "INVISIBLE index is counted as unusable");
			assertNull(immediate.incompleteReason());

			if (tidb8OrLater) {
				assertNull(immediate.usageUndecided(), "TiDB 8.x provides CLUSTER_TIDB_INDEX_USAGE");
				assertNotNull(immediate.countersSince());
				assertTrue(immediate.sources().contains("information_schema.CLUSTER_TIDB_INDEX_USAGE"));
				// i_p is required by the foreign key and must not be reported as UNUSED.
				final List<String> expected = List.of(
						"i_a [REDUNDANT, UNUSED] i_a_b",
						"i_a_b [UNUSED]",
						"i_b [UNUSED]",
						"i_d [REDUNDANT, UNUSED] ud",
						"i_id [REDUNDANT, UNUSED] PRIMARY");
				assertEquals(expected, candidates(immediate));

				// With a 30-day observation period, no index is called UNUSED yet.
				final IndexUsageReport young = report(connection, Duration.ofDays(30));
				assertTrue(young.candidates().stream().allMatch(c -> c.coveredBy() != null));
				assertEquals(List.of(
						"i_a [REDUNDANT] i_a_b",
						"i_d [REDUNDANT] ud",
						"i_id [REDUNDANT] PRIMARY"), candidates(young));
			} else {
				assertNotNull(immediate.usageUndecided(), "TiDB 7.5 has no CLUSTER_TIDB_INDEX_USAGE");
				assertEquals(List.of(
						"i_a [REDUNDANT] i_a_b",
						"i_d [REDUNDANT] ud",
						"i_id [REDUNDANT] PRIMARY"), candidates(immediate));
			}

			try {
				statement.execute("CREATE USER '" + limitedUser + "'@'%' IDENTIFIED BY '" + password + "'");
				statement.execute("GRANT SELECT ON `" + database + "`.* TO '" + limitedUser + "'@'%'");
				try (Connection limited = DriverManager.getConnection(
						TiDbTestServer.url("", "allowPublicKeyRetrieval=true"), limitedUser, password)) {
					final IndexUsageReport limitedReport = report(limited, Duration.ZERO);
					assertNotNull(limitedReport.incompleteReason(), "User lacks global SELECT");
					assertTrue(candidates(limitedReport).stream().anyMatch(c -> c.startsWith("i_a [REDUNDANT")));
				}
			} finally {
				statement.execute("DROP USER IF EXISTS '" + limitedUser + "'@'%'");
			}
		}
	}
}
