/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.alloydb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.sql.Connection;
import java.time.Duration;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.alloydb.AlloyDB;
import dev.sqlapp.data.db.dialect.test.PostgresFamilySecurityAssertions;

/**
 * The inherited PostgreSQL rules, roles, privileges and tablespaces on AlloyDB
 * Omni.
 */
class AlloyDBRuleAndSecurityDockerTest {

	@ParameterizedTest
	@ValueSource(strings = { "google/alloydbomni:15.17.0", "google/alloydbomni:16.8.0", "google/alloydbomni:17.9.0" })
	void readsRecreatesAndAlters(String image) throws Exception {
		try (PostgreSQLContainer container = new PostgreSQLContainer(
				DockerImageName.parse(image).asCompatibleSubstituteFor("postgres"))
				.withSharedMemorySize(256L * 1024 * 1024).withStartupTimeout(Duration.ofMinutes(3))) {
			container.start();
			var directory = container.execInContainer("install", "-d", "-o", "postgres", "/tmp/t space");
			assertEquals(0, directory.getExitCode(), directory.getStderr());
			try (Connection connection = container.createConnection("")) {
				assertInstanceOf(AlloyDB.class, DialectResolver.getInstance().getDialect(connection));
				PostgresFamilySecurityAssertions.verify(connection, "/tmp/t space");
			}
		}
	}
}
