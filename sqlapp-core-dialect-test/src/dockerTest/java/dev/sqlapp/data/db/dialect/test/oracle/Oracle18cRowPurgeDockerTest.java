/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oracle;

import java.sql.SQLException;
import java.time.Duration;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import oracle.jdbc.pool.OracleDataSource;

/**
 * {@link AbstractOracleRowPurgeDockerTest} on Oracle Database 18c XE, the
 * oldest version of the {@code Oracle18c} dialect.
 */
class Oracle18cRowPurgeDockerTest extends AbstractOracleRowPurgeDockerTest {

	@SuppressWarnings("resource")
	private static final GenericContainer<?> ORACLE_18C = new GenericContainer<>("gvenzl/oracle-xe:18-slim-faststart")
			.withExposedPorts(1521).withEnv("ORACLE_PASSWORD", "testpass").withEnv("APP_USER", "test")
			.withEnv("APP_USER_PASSWORD", "test").waitingFor(
					Wait.forLogMessage(".*DATABASE IS READY TO USE!.*", 1).withStartupTimeout(Duration.ofMinutes(5)));

	@BeforeAll
	static void start() throws Exception {
		ORACLE_18C.start();
		allowOutOfBandBreaks(ORACLE_18C);
	}

	@AfterAll
	static void stop() {
		ORACLE_18C.stop();
	}

	@Override
	protected DataSource dataSource() throws SQLException {
		OracleDataSource dataSource = new OracleDataSource();
		dataSource.setURL(
				"jdbc:oracle:thin:@//" + ORACLE_18C.getHost() + ":" + ORACLE_18C.getMappedPort(1521) + "/XEPDB1");
		dataSource.setUser("test");
		dataSource.setPassword("test");
		dataSource.setConnectionProperties(inBandBreaks());
		return dataSource;
	}

	@Override
	protected String schema() {
		return "TEST";
	}
}
