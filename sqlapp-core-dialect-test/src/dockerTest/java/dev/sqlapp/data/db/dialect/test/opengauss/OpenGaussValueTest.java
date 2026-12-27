/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.opengauss;

import static dev.sqlapp.data.db.dialect.test.TemporalLiteralAssertions.*;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import dev.sqlapp.data.db.dialect.test.DriverManagerDataSource;
import dev.sqlapp.data.db.dialect.test.GeneratedKeyPassingAssertions;
import dev.sqlapp.data.db.dialect.test.TemporalLiteralAssertions;
import dev.sqlapp.data.db.dialect.test.postgres.PostgresArrayBindAssertions;

/** Array binds, date and time literals and passed generated keys of openGauss. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OpenGaussValueTest {

	private final OpenGaussTestDatabase opengauss = new OpenGaussTestDatabase();

	@BeforeAll
	void start() throws Exception {
		opengauss.start();
	}

	@AfterAll
	void stop() {
		opengauss.stop();
	}

	@Test
	void arrays() throws Exception {
		try (var connection = opengauss.connect(OpenGaussTestDatabase.PG_DATABASE, "")) {
			PostgresArrayBindAssertions.verify(connection);
		}
	}

	@Test
	void temporalLiterals() throws Exception {
		try (var connection = opengauss.connect(OpenGaussTestDatabase.PG_DATABASE, "")) {
			TemporalLiteralAssertions.verify(connection, of("DATE", DATE), of("TIME", TIME.withNano(123456000)),
					of("TIMESTAMP", DATE_TIME.withNano(123456000)), of("TIMESTAMPTZ", offset(123456000)));
		}
	}

	@Test
	void generatedKeys() throws Exception {
		GeneratedKeyPassingAssertions.verify(
				new DriverManagerDataSource(opengauss.url(OpenGaussTestDatabase.PG_DATABASE, ""),
						OpenGaussTestDatabase.USER, OpenGaussTestDatabase.PASSWORD),
				"SERIAL PRIMARY KEY", "", false);
	}
}
