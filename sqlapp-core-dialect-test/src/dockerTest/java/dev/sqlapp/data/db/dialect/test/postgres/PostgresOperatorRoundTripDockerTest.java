/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.postgres;

import java.sql.Connection;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import dev.sqlapp.data.db.dialect.test.PostgresFamilyOperatorAssertions;

/** Operators and operator classes read from the server, restored from XML and created again. */
class PostgresOperatorRoundTripDockerTest {

	@ParameterizedTest
	@ValueSource(strings = { "postgres:10.23-bullseye", "postgres:18.4" })
	void readsAndRecreatesOperators(String image) throws Exception {
		try (PostgreSQLContainer container = new PostgreSQLContainer(image)) {
			container.start();
			try (Connection connection = container.createConnection("")) {
				PostgresFamilyOperatorAssertions.verifyOperators(connection);
			}
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "postgres:10.23-bullseye", "postgres:18.4" })
	void readsAndRecreatesOperatorClasses(String image) throws Exception {
		try (PostgreSQLContainer container = new PostgreSQLContainer(image)) {
			container.start();
			try (Connection connection = container.createConnection("")) {
				PostgresFamilyOperatorAssertions.verifyOperatorClasses(connection);
			}
		}
	}
}
