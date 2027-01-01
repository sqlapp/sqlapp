/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.alloydb;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import dev.sqlapp.data.db.dialect.test.postgres.PostgresStatisticsMaintenanceAssertions;

/** Statistics maintenance on AlloyDB Omni. */
class AlloyDBStatisticsMaintenanceDockerTest {

	@TempDir
	Path directory;

	@ParameterizedTest
	@ValueSource(strings = { "google/alloydbomni:15.17.0", "google/alloydbomni:16.8.0", "google/alloydbomni:17.9.0" })
	void analyzesStaleTablesAsTheirOwner(String image) throws Exception {
		try (PostgreSQLContainer container = new PostgreSQLContainer(
				DockerImageName.parse(image).asCompatibleSubstituteFor("postgres"))
				.withSharedMemorySize(256L * 1024 * 1024).withStartupTimeout(Duration.ofMinutes(3))) {
			container.start();
			PGSimpleDataSource admin = dataSource(container, container.getUsername(), container.getPassword());
			try (Connection conn = admin.getConnection(); Statement sql = conn.createStatement()) {
				sql.execute("CREATE ROLE app_owner LOGIN PASSWORD 'owner_pass'");
				sql.execute("CREATE SCHEMA app AUTHORIZATION app_owner");
				// installed by default in the database "postgres" only, on some versions
				sql.execute("CREATE EXTENSION IF NOT EXISTS google_ml_integration CASCADE");
			}
			PostgresStatisticsMaintenanceAssertions.assertOnlyStaleApplicationTablesAreAnalyzed(admin,
					dataSource(container, "app_owner", "owner_pass"), "google_ml", directory);
		}
	}

	private static PGSimpleDataSource dataSource(PostgreSQLContainer container, String user, String password) {
		PGSimpleDataSource ds = new PGSimpleDataSource();
		ds.setUrl(container.getJdbcUrl());
		ds.setUser(user);
		ds.setPassword(password);
		return ds;
	}
}
