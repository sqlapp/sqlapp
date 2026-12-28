/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.postgres;

import java.sql.Connection;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import dev.sqlapp.data.db.dialect.test.PostgresFamilySecurityAssertions;

class PostgresRuleAndSecurityRoundTripTest {

	@ParameterizedTest
	@ValueSource(strings = { "postgres:10.23-bullseye", "postgres:18.4" })
	void readsRecreatesAndAlters(String image) throws Exception {
		try (PostgreSQLContainer container = new PostgreSQLContainer(image)) {
			container.start();
			container.execInContainer("install", "-d", "-o", "postgres", "/tmp/t space");
			try (Connection connection = container.createConnection("")) {
				PostgresFamilySecurityAssertions.verify(connection, "/tmp/t space");
			}
		}
	}
}
