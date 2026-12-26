/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.yugabyte;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import dev.sqlapp.data.db.dialect.test.PostgresFamilySecurityAssertions;

/** The inherited PostgreSQL rules, roles and privileges on YugabyteDB. */
class YugabyteRuleAndSecurityTest {

	@Test
	void readsRecreatesAndAlters() throws Exception {
		try (GenericContainer<?> server = new GenericContainer<>(DockerImageName
				.parse(System.getProperty("sqlapp.test.yugabyte.image", "yugabytedb/yugabyte:2026.1.2.0-b137")))
				.withExposedPorts(5433).withCommand("bin/yugabyted", "start", "--background=false")
				.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(3)))) {
			server.start();
			try (Connection connection = connect(server)) {
				PostgresFamilySecurityAssertions.verify(connection, null);
			}
		}
	}

	private static Connection connect(GenericContainer<?> server) throws Exception {
		for (int attempt = 0;; attempt++) {
			try {
				return DriverManager.getConnection("jdbc:postgresql://" + server.getHost() + ":"
						+ server.getMappedPort(5433) + "/yugabyte?connectTimeout=5", "yugabyte", "yugabyte");
			} catch (SQLException e) {
				if (attempt == 60) {
					throw e;
				}
				Thread.sleep(1000);
			}
		}
	}
}
