/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.mariadb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mariadb.jdbc.MariaDbDataSource;
import org.testcontainers.mariadb.MariaDBContainer;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.indexusage.IndexInfo;
import dev.sqlapp.data.db.indexusage.IndexUsageAnalysis;
import dev.sqlapp.data.db.indexusage.IndexUsageOptions;
import dev.sqlapp.data.db.indexusage.IndexUsageReport;

/** Index usage report on real MariaDB servers. */
class MariadbIndexUsageDockerTest {

	private static final IndexUsageOptions NO_PERIOD = options(Duration.ZERO);

	private static IndexUsageOptions options(final Duration period) {
		return new IndexUsageOptions(List.of("shop-1"), List.of(), period, Duration.ofSeconds(60));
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

	private static Connection connect(final MariaDBContainer container, final String user) throws SQLException {
		final MariaDbDataSource dataSource = new MariaDbDataSource();
		// Without a database, so that no privilege on the default one is needed.
		dataSource.setUrl(container.getJdbcUrl().replace("/" + container.getDatabaseName(), "/"));
		dataSource.setUser(user);
		dataSource.setPassword(container.getPassword());
		return dataSource.getConnection();
	}

	private static void createTables(final Statement statement) throws SQLException {
		statement.execute("CREATE DATABASE `shop-1`");
		statement.execute("USE `shop-1`");
		statement.execute("CREATE TABLE parent (id int PRIMARY KEY)");
		statement.execute("CREATE TABLE t (id int PRIMARY KEY, a int, b int, c varchar(200), p int, d int, "
				+ "UNIQUE KEY ud (d), KEY i_d (d), KEY i_id (id), KEY i_a (a), KEY i_a_b (a, b), KEY i_b (b), "
				+ "KEY i_p (p), FULLTEXT KEY ft (c), FOREIGN KEY (p) REFERENCES parent (id))");
		// The name of the plain index comes first, but only the other one forbids an overlap.
		statement.execute("CREATE TABLE `per``iod` (id int, x date, y date, PERIOD FOR pp (x, y), "
				+ "UNIQUE KEY z_rule (id, pp WITHOUT OVERLAPS), UNIQUE KEY a_plain (id, y, x), KEY k_id (id, y))");
		statement.execute("CREATE TABLE versioned (id int PRIMARY KEY, v int, KEY i_v (v)) WITH SYSTEM VERSIONING");
	}

	@ParameterizedTest
	@ValueSource(strings = { "mariadb:10.5", "mariadb:11.4", "mariadb:11.8" })
	void reports(final String image) throws Exception {
		try (MariaDBContainer container = new MariaDBContainer(image).withUrlParam("sslMode", "disable")
				.withEnv("TZ", "Asia/Tokyo").withCommand("--performance-schema=ON")) {
			container.start();
			try (Connection connection = connect(container, "root"); Statement statement = connection.createStatement()) {
				final int version = connection.getMetaData().getDatabaseMajorVersion() * 100
						+ connection.getMetaData().getDatabaseMinorVersion();
				createTables(statement);
				if (version >= 1006) {
					statement.execute("CREATE INDEX i_ignored ON t (b, a, c) IGNORED");
				}
				if (version >= 1108) {
					statement.execute("CREATE TABLE vec (id int PRIMARY KEY, v VECTOR(3) NOT NULL, VECTOR INDEX vi (v))");
				}
				statement.execute("INSERT INTO t (id, a, b, c, d) VALUES (1, 1, 1, 'x', 1), (2, 2, 2, 'y', 2)");
				statement.execute("SELECT b FROM t FORCE INDEX (i_a_b) WHERE a = 1");
				statement.execute("SELECT id FROM t FORCE INDEX (i_b) WHERE b = 99");

				final List<String> expected = new ArrayList<>(List.of("i_a [REDUNDANT, UNUSED] i_a_b",
						"i_b [UNUSED]", "i_d [REDUNDANT, UNUSED] ud", "i_id [REDUNDANT, UNUSED] PRIMARY",
						"i_v [UNUSED]", "k_id [REDUNDANT, UNUSED] a_plain"));
				final IndexUsageReport report = report(connection, NO_PERIOD);
				assertEquals(expected, candidates(report));
				assertEquals(version >= 1006 ? 1 : 0, report.unusableIndexes());
				assertNull(report.incompleteReason());
				assertTrue(report.notes().stream().anyMatch(note -> note.contains("lookup that finds no row")));
				assertEquals("UNIQUE WITHOUT OVERLAPS", index(connection, "z_rule").enforces());
				assertEquals("UNIQUE", index(connection, "a_plain").enforces());
				assertNull(index(connection, "ft").reads());
				if (version >= 1108) {
					assertNull(index(connection, "vi").reads());
				}
				final IndexInfo used = index(connection, "i_a_b");
				assertEquals(1, used.reads());
				assertEquals(2, used.writes(), "changed rows of the table");
				assertTrue(used.sizeBytes() >= 16384);
				assertNotNull(index(connection, "i_v").notBefore(), "a table with system versioning");
				assertTrue(Duration.between(used.notBefore(), report.readAt()).abs().toMinutes() < 5, "time zone");
				final Duration age = Duration.between(report.countersSince(), report.readAt());
				assertTrue(!age.isNegative() && age.toMinutes() < 30, age.toString());

				final IndexUsageReport young = report(connection, options(Duration.ofDays(30)));
				assertTrue(young.candidates().stream().allMatch(candidate -> candidate.coveredBy() != null));
				assertEquals(expected.size(), young.undecided().size());

				statement.execute("SET SESSION sql_mode = 'ANSI_QUOTES'");
				assertEquals("UNIQUE WITHOUT OVERLAPS", index(connection, "z_rule").enforces());

				for (final var candidate : report.candidates()) {
					statement.execute("DROP INDEX " + candidate.index().target().name() + " ON `"
							+ candidate.index().target().parent().replace("`", "``") + "`");
				}

				statement.execute("CREATE USER limited@'%' IDENTIFIED BY '" + container.getPassword() + "'");
				statement.execute("GRANT SELECT ON `shop-1`.* TO limited@'%'");
				statement.execute("CREATE INDEX i_a ON t (a)");
				try (Connection limited = connect(container, "limited")) {
					final IndexUsageReport definitions = report(limited, NO_PERIOD);
					assertEquals(List.of("i_a [REDUNDANT] i_a_b"), candidates(definitions));
					assertNotNull(definitions.incompleteReason());
					assertTrue(definitions.usageUndecided().contains("SELECT on performance_schema"));
				}
			}
		}
	}

	/** The default of MariaDB. */
	@Test
	void withoutThePerformanceSchemaOnlyDefinitionsAreCompared() throws Exception {
		try (MariaDBContainer container = new MariaDBContainer("mariadb:11.4").withUrlParam("sslMode", "disable")) {
			container.start();
			try (Connection connection = connect(container, "root"); Statement statement = connection.createStatement()) {
				createTables(statement);
				final IndexUsageReport report = report(connection, NO_PERIOD);
				assertEquals(List.of("i_a [REDUNDANT] i_a_b", "i_d [REDUNDANT] ud", "i_id [REDUNDANT] PRIMARY",
						"k_id [REDUNDANT] a_plain"), candidates(report));
				assertTrue(report.usageUndecided().contains("performance schema is off"));
			}
		}
	}
}
