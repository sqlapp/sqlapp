/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sqlserver;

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
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mssqlserver.MSSQLServerContainer;

import com.microsoft.sqlserver.jdbc.SQLServerDataSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.indexusage.IndexInfo;
import dev.sqlapp.data.db.indexusage.IndexUsageAnalysis;
import dev.sqlapp.data.db.indexusage.IndexUsageOptions;
import dev.sqlapp.data.db.indexusage.IndexUsageReport;

/** Index usage report on real SQL Server instances. */
class SqlServerIndexUsageDockerTest {

	private static final String DATABASE = "index usage";

	private static final IndexUsageOptions NO_PERIOD = new IndexUsageOptions(List.of(), List.of(), Duration.ZERO,
			Duration.ofSeconds(60));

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

	private static Connection connect(final MSSQLServerContainer container, final String user, final String password)
			throws SQLException {
		final SQLServerDataSource dataSource = new SQLServerDataSource();
		dataSource.setURL(container.getJdbcUrl());
		dataSource.setDatabaseName(DATABASE);
		dataSource.setUser(user);
		dataSource.setPassword(password);
		dataSource.setTrustServerCertificate(true);
		return dataSource.getConnection();
	}

	@ParameterizedTest
	@ValueSource(strings = { "mcr.microsoft.com/mssql/server:2017-latest",
			"mcr.microsoft.com/mssql/server:2022-latest" })
	void reports(final String image) throws Exception {
		try (MSSQLServerContainer container = new MSSQLServerContainer(image).acceptLicense()
				.withEnv("TZ", "Asia/Tokyo")) {
			container.start();
			try (Connection master = container.createConnection(""); Statement statement = master.createStatement()) {
				statement.execute("CREATE DATABASE [" + DATABASE + "]");
			}
			try (Connection connection = connect(container, container.getUsername(), container.getPassword());
					Statement statement = connection.createStatement()) {
				statement.execute("CREATE TABLE dbo.parent (id int CONSTRAINT pk_parent PRIMARY KEY)");
				statement.execute("CREATE TABLE dbo.t (id int CONSTRAINT pk_t PRIMARY KEY, a int, b int, c int, "
						+ "parent_id int CONSTRAINT fk_parent REFERENCES dbo.parent)");
				statement.execute("CREATE INDEX ix_a ON dbo.t (a)");
				statement.execute("CREATE INDEX ix_a_b ON dbo.t (a, b)");
				statement.execute("CREATE INDEX ix_a_desc ON dbo.t (a DESC)");
				statement.execute("CREATE INDEX ix_a_filtered ON dbo.t (a) WHERE b > 0");
				statement.execute("CREATE INDEX ix_c1 ON dbo.t (c) INCLUDE (a, b)");
				statement.execute("CREATE INDEX ix_c2 ON dbo.t (c) INCLUDE (b, a)");
				statement.execute("CREATE INDEX ix_parent ON dbo.t (parent_id)");
				statement.execute("CREATE UNIQUE INDEX ux ON dbo.t (id, a)");
				statement.execute("CREATE INDEX ix_off ON dbo.t (b)");
				statement.execute("ALTER INDEX ix_off ON dbo.t DISABLE");
				statement.execute("INSERT INTO dbo.t (id, a, b, c) VALUES (1, 1, 1, 1), (2, 2, 2, 2)");
				statement.execute("SELECT a FROM dbo.t WITH (INDEX(ix_c2)) WHERE c = 1");
				statement.execute("SELECT b FROM dbo.t WITH (INDEX(ix_a_b)) WHERE a = 1");

				final IndexUsageReport report = report(connection, NO_PERIOD);
				assertEquals(List.of("ix_a [REDUNDANT, UNUSED] ix_a_b", "ix_a_desc [UNUSED]", "ix_a_filtered [UNUSED]",
						"ix_c1 [DUPLICATE, UNUSED] ix_c2", "ix_parent [UNUSED]"), candidates(report));
				assertEquals(1, report.unusableIndexes());
				assertNull(report.incompleteReason());
				assertTrue(report.candidates().stream()
						.filter(candidate -> "ix_parent".equals(candidate.index().target().name()))
						.allMatch(candidate -> candidate.cautions().getFirst().contains("fk_parent")));
				assertNotNull(report.countersSince());
				final Duration age = Duration.between(report.countersSince(), report.readAt());
				assertTrue(!age.isNegative() && age.toMinutes() < 30, "local time is moved to UTC: " + age);
				final IndexInfo used = index(connection, "ix_a_b");
				assertEquals(1, used.reads());
				assertEquals(1, used.writes(), "one statement");
				assertTrue(Duration.between(used.lastRead(), report.readAt()).abs().toMinutes() < 5);
				assertTrue(used.sizeBytes() > 0);
				assertEquals("NONCLUSTERED (c) INCLUDE (a, b)", index(connection, "ix_c1").definition());

				final IndexUsageReport young = report(connection, IndexUsageOptions.DEFAULT);
				assertEquals(List.of("ix_a [REDUNDANT] ix_a_b", "ix_c1 [DUPLICATE] ix_c2"), candidates(young));
				assertEquals(5, young.undecided().size());

				statement.execute("CREATE LOGIN limited WITH PASSWORD = 'Str0ng-Secret-9'");
				statement.execute("CREATE USER limited FOR LOGIN limited");
				try (Connection limited = connect(container, "limited", "Str0ng-Secret-9")) {
					assertNotNull(report(limited, NO_PERIOD).incompleteReason());
				}
				statement.execute("GRANT VIEW DEFINITION TO limited");
				try (Connection limited = connect(container, "limited", "Str0ng-Secret-9")) {
					final IndexUsageReport definitions = report(limited, NO_PERIOD);
					assertEquals(2, definitions.candidates().size(), "duplicates need no counters");
					assertTrue(definitions.usageUndecided().contains("VIEW SERVER STATE"));
					assertNull(definitions.incompleteReason());
				}
				try (Connection master = container.createConnection("");
						Statement grant = master.createStatement()) {
					grant.execute("GRANT VIEW SERVER STATE TO limited");
				}
				try (Connection limited = connect(container, "limited", "Str0ng-Secret-9")) {
					assertEquals(candidates(report), candidates(report(limited, NO_PERIOD)));
				}
			}
		}
	}
}
