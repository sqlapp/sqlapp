/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.edb.oracle;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.dialect.test.postgres.PostgresStatisticsMaintenanceAssertions;

/** Statistics maintenance on EDB Postgres Advanced Server. */
class EdbOracleStatisticsMaintenanceDockerTest {

	@TempDir
	Path directory;

	@ParameterizedTest
	@ValueSource(strings = { EpasContainer.EPAS14, EpasContainer.EPAS15, EpasContainer.EPAS16, EpasContainer.EPAS17 })
	void analyzesStaleTablesAsTheirOwner(String image) throws Exception {
		try (EpasContainer container = new EpasContainer(image)) {
			container.start();
			try (Connection conn = container.admin().getConnection(); Statement sql = conn.createStatement()) {
				sql.execute("CREATE ROLE app_owner LOGIN PASSWORD 'owner_pass'");
				sql.execute("CREATE SCHEMA app AUTHORIZATION app_owner");
			}
			PostgresStatisticsMaintenanceAssertions.assertOnlyStaleApplicationTablesAreAnalyzed(container.admin(),
					container.dataSource("app_owner", "owner_pass"), "sys", directory);
		}
	}
}
