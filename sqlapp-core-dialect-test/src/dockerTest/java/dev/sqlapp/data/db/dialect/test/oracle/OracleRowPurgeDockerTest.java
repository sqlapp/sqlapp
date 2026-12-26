/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oracle;

import java.sql.SQLException;
import java.util.Locale;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.oracle.OracleContainer;

import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import oracle.jdbc.pool.OracleDataSource;

/**
 * {@link AbstractOracleRowPurgeDockerTest} on Oracle Database Free, 23ai by
 * default ({@code -PoracleTestImage}).
 */
class OracleRowPurgeDockerTest extends AbstractOracleRowPurgeDockerTest {

	private static final OracleContainer ORACLE = ReusableTestcontainers
			.configure(new OracleContainer(OracleTestEnvironment.image()));

	@BeforeAll
	static void start() throws Exception {
		ReusableTestcontainers.start(ORACLE);
		allowOutOfBandBreaks(ORACLE);
	}

	@AfterAll
	static void stop() {
		ReusableTestcontainers.stop(ORACLE);
	}

	@Override
	protected DataSource dataSource() throws SQLException {
		OracleDataSource dataSource = new OracleDataSource();
		dataSource.setURL(ORACLE.getJdbcUrl());
		dataSource.setUser(ORACLE.getUsername());
		dataSource.setPassword(ORACLE.getPassword());
		dataSource.setConnectionProperties(inBandBreaks());
		return dataSource;
	}

	@Override
	protected String schema() {
		return ORACLE.getUsername().toUpperCase(Locale.ROOT);
	}
}
