/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test;

import static dev.sqlapp.data.db.dialect.test.TemporalLiteralAssertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.oracle.OracleContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import dev.sqlapp.data.db.dialect.test.TemporalLiteralAssertions.Case;
import dev.sqlapp.data.db.dialect.test.db2.SqlReadyDb2Container;
import dev.sqlapp.data.db.dialect.test.tidb.TiDbTestServer;

/**
 * Inserts the date and time literals of generated SQL and compares the stored
 * value with the original value.
 */
class TemporalLiteralDockerTest {

	@ParameterizedTest
	@ValueSource(strings = { "postgres:10.23-bullseye", "postgres:18.4" })
	void postgres(final String image) throws Exception {
		verify(new PostgreSQLContainer(image), of("DATE", DATE), of("TIME", TIME), of("TIME", TIME.withNano(123456000)),
				of("TIMESTAMP", DATE_TIME.withNano(123456000)), of("TIMESTAMPTZ", offset(123456000)));
	}

	@ParameterizedTest
	@ValueSource(strings = { "mysql:5.7", "mysql:8.4" })
	void mysql(final String image) throws Exception {
		verify(new MySQLContainer(image), mysqlCases());
	}

	@ParameterizedTest
	@ValueSource(strings = { "mariadb:10.5", "mariadb:11.8" })
	void mariadb(final String image) throws Exception {
		verify(ReusableTestcontainers.configure(new MariaDBContainer(image)), mysqlCases());
	}

	@Test
	void sqlServer() throws Exception {
		verify(new MSSQLServerContainer("mcr.microsoft.com/mssql/server:2022-latest").acceptLicense(), of("DATE", DATE),
				of("TIME", TIME), of("TIME", TIME.withNano(123456700)), of("DATETIME", DATE_TIME.withNano(123000000)),
				of("SMALLDATETIME", DATE_TIME.withSecond(0)), of("DATETIME2", DATE_TIME.withNano(123456700)),
				of("DATETIMEOFFSET", offset(123456700)));
	}

	@Test
	void oracle() throws Exception {
		verify(new OracleContainer("gvenzl/oracle-free:23-slim-faststart"), of("DATE", DATE_TIME),
				of("TIMESTAMP(9)", DATE_TIME.withNano(123456789)),
				of("TIMESTAMP(9) WITH TIME ZONE", offset(123456789)));
	}

	@Test
	void db2() throws Exception {
		verify(new SqlReadyDb2Container("icr.io/db2_community/db2:12.1.5.0"), of("DATE", DATE), of("TIME", TIME),
				of("TIMESTAMP(9)", DATE_TIME.withNano(123456789)));
	}

	@Test
	void firebird() throws Exception {
		try (var server = OtherServers.firebird()) {
			server.start();
			try (var connection = OtherServers.firebirdDataSource(server).getConnection()) {
				TemporalLiteralAssertions.verify(connection, of("DATE", DATE), of("TIME", TIME), of("TIME", TIME.withNano(123400000)),
						of("TIMESTAMP", DATE_TIME.withNano(123400000)),
						of("TIMESTAMP WITH TIME ZONE", offset(123400000)));
			}
		}
	}

	@Test
	void tidb() throws Exception {
		final String database = TiDbTestServer.createDatabase("sqlapp_tl_");
		try (var connection = TiDbTestServer.connect(database, "")) {
			TemporalLiteralAssertions.verify(connection, mysqlCases());
		} finally {
			TiDbTestServer.dropDatabase(database);
		}
	}

	@Test
	void informix() throws Exception {
		try (var server = OtherServers.informix()) {
			server.start();
			try (var connection = OtherServers.informixDataSource(server).getConnection()) {
				TemporalLiteralAssertions.verify(connection, of("DATE", DATE), of("DATETIME HOUR TO SECOND", TIME),
						of("DATETIME YEAR TO SECOND", DATE_TIME),
						of("DATETIME YEAR TO FRACTION(5)", DATE_TIME.withNano(123450000)));
			}
		}
	}

	@Test
	void sybase() throws Exception {
		try (var server = OtherServers.sybase()) {
			server.start();
			try (var connection = OtherServers.sybaseDataSource(server).getConnection()) {
				TemporalLiteralAssertions.verify(connection, of("DATE", DATE), of("TIME", TIME),
						of("BIGTIME", TIME.withNano(123456000)), of("DATETIME", DATE_TIME.withNano(123000000)),
						of("SMALLDATETIME", DATE_TIME.withSecond(0)),
						of("BIGDATETIME", DATE_TIME.withNano(123456000)));
			}
		}
	}

	private static void verify(final JdbcDatabaseContainer<?> container, final Case... cases) throws Exception {
		try (container) {
			container.start();
			try (var connection = container.createConnection("")) {
				TemporalLiteralAssertions.verify(connection, cases);
			}
		}
	}
}
