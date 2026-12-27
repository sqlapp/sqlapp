/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oceanbase;

import java.sql.SQLException;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.test.DriverManagerDataSource;
import dev.sqlapp.data.db.dialect.test.GeneratedKeyPassingAssertions;
import dev.sqlapp.data.db.dialect.test.TemporalLiteralAssertions;

/** Date and time literals and passed generated keys of OceanBase. */
class OceanBaseValueTest {

	private static String database;

	@BeforeAll
	static void start() throws SQLException {
		database = OceanBaseTestServer.createDatabase("sqlapp_obv_");
	}

	@AfterAll
	static void stop() throws SQLException {
		OceanBaseTestServer.dropDatabase(database);
	}

	@Test
	void temporalLiterals() throws Exception {
		try (var connection = OceanBaseTestServer.connect(database, "")) {
			TemporalLiteralAssertions.verify(connection, TemporalLiteralAssertions.mysqlCases());
		}
	}

	@Test
	void generatedKeys() throws Exception {
		final var properties = OceanBaseTestServer.properties();
		GeneratedKeyPassingAssertions.verify(
				new DriverManagerDataSource(OceanBaseTestServer.url(database, ""), properties.getProperty("user"),
						properties.getProperty("password")),
				"INTEGER AUTO_INCREMENT PRIMARY KEY", "", false);
	}
}
