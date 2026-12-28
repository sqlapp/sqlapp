/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.postgres;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import dev.sqlapp.data.db.dialect.test.NamedTypeColumnAssertions;

class PostgresNamedTypeColumnDockerTest {

	@ParameterizedTest
	@ValueSource(strings = { "postgres:10.23-bullseye", "postgres:11.22-bullseye", "postgres:16", "postgres:18.4" })
	void readsColumnsOfNamedTypes(final String image) throws Exception {
		try (PostgreSQLContainer container = new PostgreSQLContainer(image)) {
			container.start();
			try (var connection = container.createConnection("")) {
				NamedTypeColumnAssertions.verify(connection, '"', true, null);
			}
		}
	}
}
