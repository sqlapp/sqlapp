/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.mysql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mysql.MySQLContainer;

import com.mysql.cj.jdbc.MysqlDataSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.indexusage.IndexInfo;
import dev.sqlapp.data.db.indexusage.IndexUsageAnalysis;
import dev.sqlapp.data.db.indexusage.IndexUsageOptions;
import dev.sqlapp.data.db.indexusage.IndexUsageReport;

/** Index usage report on real MySQL servers. */
class MySqlIndexUsageDockerTest {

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

	private static Connection connect(final MySQLContainer container, final String user) throws SQLException {
		final MysqlDataSource dataSource = new MysqlDataSource();
		// Without a database, so that no privilege on the default one is needed.
		dataSource.setURL(container.getJdbcUrl().replace("/" + container.getDatabaseName(), "/"));
		dataSource.setUser(user);
		dataSource.setPassword(container.getPassword());
		return dataSource.getConnection();
	}

	@ParameterizedTest
	@ValueSource(strings = { "mysql:5.7", "mysql:8.0", "mysql:8.4", "mysql:9" })
	void reports(final String image) throws Exception {
		try (MySQLContainer container = new MySQLContainer(image).withEnv("TZ", "Asia/Tokyo")) {
			container.start();
			try (Connection connection = connect(container, "root"); Statement statement = connection.createStatement()) {
				final boolean current = connection.getMetaData().getDatabaseMajorVersion() >= 8;
				statement.execute("CREATE DATABASE `shop-1`");
				statement.execute("USE `shop-1`");
				statement.execute("CREATE TABLE Parent (Id int PRIMARY KEY, X int, Y int, KEY px (X), KEY pid (Id, X), "
						+ "KEY py (Y))");
				statement.execute("CREATE TABLE t (id int PRIMARY KEY, a int, b int, c varchar(200), P int, x int, "
						+ "d int, e int, UNIQUE KEY ud (d), KEY i_d (d), KEY i_id (id), KEY i_a (a), KEY i_a_b (a, b), "
						+ "KEY i_c10 (c(10)), KEY i_c20 (c(20)), KEY i_e1 (e), KEY i_e2 (e), KEY i_p (P), "
						+ "FULLTEXT KEY ft (c), CONSTRAINT fk_parent FOREIGN KEY (p) REFERENCES Parent (ID))");
				// Differs from t in case only.
				statement.execute("CREATE TABLE T (id int, a int, KEY upper_a (a)) PARTITION BY HASH (id) PARTITIONS 3");
				if (current) {
					statement.execute("CREATE INDEX i_hidden ON t (b) INVISIBLE");
					statement.execute("CREATE INDEX i_expression ON t ((a + b))");
					statement.execute("CREATE INDEX i_a_desc ON t (a DESC)");
				}
				statement.execute("CREATE TABLE place (g geometry NOT NULL" + (current ? " SRID 0" : "")
						+ ", SPATIAL KEY sp (g))");
				statement.execute("INSERT INTO place VALUES (ST_GeomFromText('POINT(1 1)'))");
				statement.execute("SELECT 1 FROM place FORCE INDEX (sp) WHERE MBRContains("
						+ "ST_GeomFromText('POLYGON((0 0,0 5,5 5,5 0,0 0))'), g)");
				statement.execute("INSERT INTO t (id, a, b, c, d, e) VALUES (1, 1, 1, 'x', 1, 1), (2, 2, 2, 'y', 2, 2)");
				statement.execute("SELECT b FROM t FORCE INDEX (i_a_b) WHERE a = 1");
				statement.execute("SELECT id FROM t FORCE INDEX (i_e2) WHERE e = 1");
				statement.execute("SELECT id FROM T FORCE INDEX (upper_a) WHERE a = 1");

				final IndexUsageReport report = report(connection, NO_PERIOD);
				final List<String> expected = new ArrayList<>(List.of(
						"i_a [REDUNDANT, UNUSED] i_a_b", "i_c10 [UNUSED]", "i_c20 [UNUSED]",
						"i_d [REDUNDANT, UNUSED] ud", "i_e1 [DUPLICATE, UNUSED] i_e2",
						"i_id [REDUNDANT, UNUSED] PRIMARY", "pid [UNUSED]", "px [UNUSED]", "py [UNUSED]"));
				if (current) {
					expected.addAll(List.of("i_a_desc [UNUSED]", "i_expression [UNUSED]"));
				} else {
					expected.add("upper_a [UNUSED]"); // 5.7 does not count a lookup without a row
				}
				assertEquals(expected.stream().sorted().toList(), candidates(report));
				assertEquals(current ? 1 : 0, report.unusableIndexes());
				assertNull(report.incompleteReason());
				final Duration age = Duration.between(report.countersSince(), report.readAt());
				assertTrue(!age.isNegative() && age.toMinutes() < 30, age.toString());
				assertNull(index(connection, "ft").reads(), "a search would not be counted");
				assertTrue(report.notes().stream().anyMatch(note -> note.contains("FULLTEXT")));
				assertTrue(index(connection, "sp").reads() > 0);
				final IndexInfo used = index(connection, "i_a_b");
				assertEquals(1, used.reads());
				assertEquals(2, used.writes(), "changed rows of the table");
				assertTrue(used.sizeBytes() >= 16384);
				assertTrue(Duration.between(used.notBefore(), report.readAt()).abs().toMinutes() < 5, "time zone");
				assertEquals(3 * 16384, index(connection, "upper_a").sizeBytes(), "sum of the partitions");
				assertEquals("BTREE (c(10))", index(connection, "i_c10").definition());

				final IndexUsageReport young = report(connection, options(Duration.ofDays(30)));
				assertTrue(young.candidates().stream().allMatch(candidate -> candidate.coveredBy() != null));
				assertEquals(expected.size(), young.undecided().size());

				// Every candidate can be dropped at once, and what is kept cannot be dropped.
				for (final var candidate : report.candidates()) {
					statement.execute("DROP INDEX " + candidate.index().target().name() + " ON "
							+ candidate.index().target().parent());
				}
				assertEquals(List.of(), candidates(report(connection, NO_PERIOD)).stream()
						.filter(text -> !text.startsWith("i_a_b") && !text.startsWith("i_e2")
								&& !text.startsWith("upper_a"))
						.toList());
				assertEquals(0, index(connection, "i_a_b").reads(), "the change of the table clears the counters");

				limitedUser(container, statement);
				settings(connection, statement);
			}
		}
	}

	private static void limitedUser(final MySQLContainer container, final Statement statement) throws SQLException {
		statement.execute("CREATE USER limited@'%' IDENTIFIED BY '" + container.getPassword() + "'");
		statement.execute("GRANT SELECT ON `shop-1`.* TO limited@'%'");
		statement.execute("CREATE INDEX i_a ON t (a)");
		try (Connection limited = connect(container, "limited")) {
			final IndexUsageReport report = report(limited, NO_PERIOD);
			assertEquals(List.of("i_a [REDUNDANT] i_a_b"), candidates(report), "needs no counters");
			assertNotNull(report.incompleteReason());
			assertTrue(report.usageUndecided().contains("SELECT on performance_schema"));
			assertNull(report.candidates().getFirst().index().sizeBytes());
		}
		statement.execute("GRANT SELECT ON performance_schema.* TO limited@'%'");
		statement.execute("GRANT SELECT ON mysql.innodb_index_stats TO limited@'%'");
		try (Connection limited = connect(container, "limited")) {
			final IndexUsageReport report = report(limited, NO_PERIOD);
			assertNull(report.usageUndecided());
			assertTrue(candidates(report).contains("i_a [REDUNDANT, UNUSED] i_a_b"));
		}
	}

	private static void settings(final Connection connection, final Statement statement) throws SQLException {
		statement.execute("INSERT INTO performance_schema.setup_objects VALUES ('TABLE', 'shop-1', '%', 'NO', 'NO')");
		assertNull(index(connection, "i_a").reads());
		assertTrue(report(connection, NO_PERIOD).candidates().stream()
				.allMatch(candidate -> candidate.coveredBy() != null), "not counted is not unused");
		statement.execute("DELETE FROM performance_schema.setup_objects WHERE OBJECT_SCHEMA = 'shop-1'");
		statement.execute("UPDATE performance_schema.setup_instruments SET ENABLED = 'NO' "
				+ "WHERE NAME = 'wait/io/table/sql/handler'");
		assertFalse(report(connection, NO_PERIOD).usageUndecided().isEmpty());
	}

	/** Before 8.4 a foreign key can refer to an index that is not unique. */
	@ParameterizedTest
	@ValueSource(strings = { "mysql:8.0" })
	void foreignKeyToAnIndexThatIsNotUnique(final String image) throws Exception {
		try (MySQLContainer container = new MySQLContainer(image)) {
			container.start();
			try (Connection connection = connect(container, "root"); Statement statement = connection.createStatement()) {
				statement.execute("CREATE DATABASE `shop-1`");
				statement.execute("USE `shop-1`");
				statement.execute("CREATE TABLE parent (id int PRIMARY KEY, x int, KEY px (x))");
				statement.execute("CREATE TABLE child (x int, KEY cx (x), FOREIGN KEY (x) REFERENCES parent (x))");
				assertEquals(List.of(), candidates(report(connection, NO_PERIOD)));
				assertEquals(IndexInfo.Role.FOREIGN_KEY_TARGET, index(connection, "px").role());
			}
		}
	}
}
