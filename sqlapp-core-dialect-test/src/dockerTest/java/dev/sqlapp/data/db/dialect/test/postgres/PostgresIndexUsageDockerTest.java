/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.postgres;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import dev.sqlapp.data.db.command.diagnostics.ReportIndexUsageCommand;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.indexusage.IndexInfo;
import dev.sqlapp.data.db.indexusage.IndexUsageAnalysis;
import dev.sqlapp.data.db.indexusage.IndexUsageOptions;
import dev.sqlapp.data.db.indexusage.IndexUsageReport;

/** Index usage report on real PostgreSQL servers. */
class PostgresIndexUsageDockerTest {

	private static final IndexUsageOptions NO_PERIOD = new IndexUsageOptions(List.of(), List.of(), Duration.ZERO,
			Duration.ofSeconds(60));

	@TempDir
	Path directory;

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

	@ParameterizedTest
	@ValueSource(strings = { "postgres:10.23-bullseye", "postgres:11.22-bullseye", "postgres:16", "postgres:18.4" })
	void reports(final String image) throws Exception {
		try (PostgreSQLContainer container = new PostgreSQLContainer(image)) {
			container.start();
			try (Connection connection = container.createConnection("");
					Statement statement = connection.createStatement()) {
				final int major = connection.getMetaData().getDatabaseMajorVersion();
				statement.execute("CREATE TABLE parent (id int PRIMARY KEY)");
				statement.execute("CREATE TABLE t (id int PRIMARY KEY, a int, b int, \"C d\" text, "
						+ "parent_id int REFERENCES parent)");
				statement.execute("ALTER TABLE t ADD UNIQUE (id)");
				statement.execute("CREATE INDEX t_id ON t (id)");
				statement.execute("CREATE INDEX t_a ON t (a)");
				statement.execute("CREATE INDEX t_a2 ON t (a)");
				statement.execute("CREATE INDEX t_a_b ON t (a, b)");
				statement.execute("CREATE INDEX t_a_desc ON t (a DESC)");
				statement.execute("CREATE INDEX t_a_partial ON t (a) WHERE b > 0");
				statement.execute("CREATE INDEX t_a_hash ON t USING hash (a)");
				statement.execute("CREATE INDEX t_c ON t (\"C d\")");
				statement.execute("CREATE INDEX t_c_pattern ON t (\"C d\" text_pattern_ops)");
				statement.execute("CREATE INDEX t_c_collate ON t (\"C d\" COLLATE \"C\" DESC NULLS LAST)");
				statement.execute("CREATE INDEX t_lower ON t (lower(\"C d\"))");
				statement.execute("CREATE INDEX t_parent ON t (parent_id)");
				statement.execute("CREATE TEMP TABLE ignored (a int PRIMARY KEY)");
				statement.execute("INSERT INTO t SELECT g, g, g, g FROM generate_series(1, 1000) g");
				statement.execute("ANALYZE t");
				statement.execute("SET enable_seqscan = off");
				statement.execute("SET enable_sort = off");
				statement.execute("SELECT a, b FROM t ORDER BY a, b");
				waitForRead(connection);

				assertEquals("btree (\"C d\" COLLATE pg_catalog.\"C\" DESC NULLS LAST)",
						index(connection, "t_c_collate").definition());
				assertEquals("btree (\"C d\" text_pattern_ops)", index(connection, "t_c_pattern").definition());
				assertEquals("C d", index(connection, "t_c").keys().getFirst().column());
				assertEquals("btree (a) WHERE (b > 0)", index(connection, "t_a_partial").definition());
				assertTrue(index(connection, "t_a").sizeBytes() > 0);
				assertEquals(1000, index(connection, "t_a").writes());

				final List<String> expected = new ArrayList<>(List.of("t_id_key [DUPLICATE] t_pkey",
						"t_id [REDUNDANT, UNUSED] t_pkey", "t_a_desc [UNUSED]", "t_a_partial [UNUSED]",
						"t_a_hash [UNUSED]", "t_c [UNUSED]", "t_c_pattern [UNUSED]", "t_c_collate [UNUSED]",
						"t_lower [UNUSED]", "t_parent [UNUSED]"));
				final long readsOfPrefix = index(connection, "t_a").reads() + index(connection, "t_a2").reads();
				assertEquals(0, readsOfPrefix, "the query uses t_a_b");
				expected.add("t_a [REDUNDANT, UNUSED] t_a_b");
				expected.add("t_a2 [REDUNDANT, UNUSED] t_a_b");
				final IndexUsageReport report = report(connection, NO_PERIOD);
				assertEquals(expected.stream().sorted().toList(), candidates(report));
				assertTrue(report.candidates().stream()
						.filter(candidate -> "t_parent".equals(candidate.index().target().name()))
						.allMatch(candidate -> candidate.cautions().getFirst().contains("t_parent_id_fkey")));
				assertNotNull(report.countersSince());
				assertEquals(major >= 16, index(connection, "t_a_b").lastRead() != null);

				final IndexUsageReport young = report(connection, IndexUsageOptions.DEFAULT);
				assertEquals(0, young.count(IndexUsageReport.Kind.UNUSED));
				assertFalse(young.undecided().isEmpty());

				if (major >= 11) {
					versionSpecific(connection, statement, major);
				}
				statement.execute("CREATE ROLE limited LOGIN PASSWORD 'limited'");
				try (Connection limited = DriverManager.getConnection(container.getJdbcUrl(), "limited", "limited")) {
					assertEquals(candidates(report(connection, NO_PERIOD)), candidates(report(limited, NO_PERIOD)),
							"no privilege is needed");
				}
				command(container);
			}
		}
	}

	/** The counters of a session are sent with a delay. */
	private static void waitForRead(final Connection connection) throws Exception {
		final long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
		while (index(connection, "t_a_b").reads() == 0 || index(connection, "t_a").writes() == 0) {
			assertTrue(System.nanoTime() < deadline, "the counters did not arrive");
			Thread.sleep(200);
		}
	}

	private static void versionSpecific(final Connection connection, final Statement statement, final int major)
			throws SQLException {
		statement.execute("CREATE TABLE parts (a int, b int) PARTITION BY RANGE (a)");
		statement.execute("CREATE TABLE parts_1 PARTITION OF parts FOR VALUES FROM (1) TO (9)");
		statement.execute("CREATE TABLE parts_2 PARTITION OF parts FOR VALUES FROM (9) TO (20)");
		statement.execute("CREATE INDEX parts_b ON parts (b)");
		statement.execute("INSERT INTO parts SELECT g, g FROM generate_series(1, 19) g");
		statement.execute("CREATE TABLE stored (a int, b int, c int)");
		statement.execute("CREATE INDEX stored_a ON stored (a) INCLUDE (b)");
		statement.execute("CREATE INDEX stored_all ON stored (a) INCLUDE (c, b)");
		final IndexInfo parts = index(connection, "parts_b");
		assertEquals(4 * 8192, parts.sizeBytes(), "both partitions, a metapage and a root page each");
		final IndexUsageReport report = report(connection, NO_PERIOD);
		assertTrue(candidates(report).contains("parts_b [UNUSED]"));
		assertTrue(candidates(report).stream().noneMatch(text -> text.startsWith("parts_1")),
				"an attached index cannot be dropped alone");
		assertEquals("btree (a) INCLUDE (c, b)", index(connection, "stored_all").definition());
		assertTrue(candidates(report).contains("stored_a [REDUNDANT, UNUSED] stored_all"));
		if (major >= 15) {
			statement.execute("CREATE TABLE nulls (a int)");
			statement.execute("CREATE UNIQUE INDEX nulls_1 ON nulls (a)");
			statement.execute("CREATE UNIQUE INDEX nulls_2 ON nulls (a) NULLS NOT DISTINCT");
			assertTrue(candidates(report(connection, NO_PERIOD)).stream().noneMatch(text -> text.startsWith("nulls")));
		}
	}

	private void command(final PostgreSQLContainer container) throws Exception {
		final PGSimpleDataSource dataSource = new PGSimpleDataSource();
		dataSource.setUrl(container.getJdbcUrl());
		dataSource.setUser(container.getUsername());
		dataSource.setPassword(container.getPassword());
		final ReportIndexUsageCommand command = new ReportIndexUsageCommand();
		command.setDataSource(dataSource);
		command.setReportFile(directory.resolve("index.json").toFile());
		command.setMarkdownReportFile(directory.resolve("index.md").toFile());
		command.run();
		assertNotNull(command.getReport());
		final String json = Files.readString(directory.resolve("index.json"));
		assertTrue(json.contains("sqlapp.index-usage-report"));
		assertFalse(json.contains(container.getJdbcUrl()));
		assertTrue(Files.readString(directory.resolve("index.md")).contains("| REDUNDANT | t\\_a\\_b: btree (a, b) |"));
	}

	/** Until 14 a new database has no row of statistics for a moment. */
	private static java.time.Instant countersSince(final Connection connection) throws Exception {
		final long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
		while (true) {
			final java.time.Instant since = report(connection, NO_PERIOD).countersSince();
			if (since != null) {
				return since;
			}
			assertTrue(System.nanoTime() < deadline, "the start of the counters is not known");
			Thread.sleep(200);
		}
	}

	/** A crash clears the counters, and the report must notice it. */
	@ParameterizedTest
	@ValueSource(strings = { "postgres:14.23", "postgres:16", "postgres:18.4" })
	void aCrashRestartsTheObservedPeriod(final String image) throws Exception {
		try (PostgreSQLContainer container = new PostgreSQLContainer(image)) {
			container.start();
			final java.time.Instant before;
			try (Connection connection = container.createConnection(""); Statement statement = connection.createStatement()) {
				before = countersSince(connection);
				try (var rs = statement.executeQuery("SELECT pg_backend_pid()")) {
					rs.next();
					container.execInContainer("bash", "-c", "kill -9 " + rs.getInt(1));
				}
			}
			final long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
			while (true) {
				Thread.sleep(500);
				try (Connection connection = container.createConnection("")) {
					assertTrue(countersSince(connection).isAfter(before));
					return;
				} catch (final SQLException e) {
					assertTrue(System.nanoTime() < deadline, e.getMessage());
				}
			}
		}
	}
}
