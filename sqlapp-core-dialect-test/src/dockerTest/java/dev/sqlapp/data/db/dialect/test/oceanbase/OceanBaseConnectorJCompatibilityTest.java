/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oceanbase;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql42;

/**
 * Every compatibility scenario through OceanBase Connector/J instead of MySQL
 * Connector/J. The driver reports product {@code OceanBase} and the OceanBase
 * release as the version in both tenant modes.
 */
class OceanBaseConnectorJCompatibilityTest extends OceanBaseMySqlCompatibilityTest {
	static String vendorUrl(final String url) {
		assertTrue(url.startsWith("jdbc:mysql:"), url);
		return "jdbc:oceanbase:" + url.substring("jdbc:mysql:".length());
	}

	@Override
	protected Connection connect() throws SQLException {
		return DriverManager.getConnection(vendorUrl(super.connectionUrl()), OceanBaseTestServer.properties());
	}

	@Override
	protected String productName() {
		return "OceanBase";
	}

	@Override
	protected String identificationQuery() {
		return "SHOW VARIABLES WHERE Variable_name = 'ob_compatibility_mode'";
	}

	@Test
	void acceptsOnlyItsOwnUrlsSoOtherDockerTestsKeepTheirDrivers() throws SQLException {
		var driver = new com.oceanbase.jdbc.Driver();
		assertTrue(driver.acceptsURL("jdbc:oceanbase://localhost:2881/db"));
		assertFalse(driver.acceptsURL("jdbc:mysql://localhost:3306/db"));
		assertFalse(driver.acceptsURL("jdbc:mariadb://localhost:3306/db"));
	}

	@Test
	void compatibleMetadataReportsMySqlAndIsIdentifiedByVersionComment() throws SQLException {
		try (var connection = DriverManager.getConnection(
				vendorUrl(super.connectionUrl()) + "&useCompatibleMetadata=true", OceanBaseTestServer.properties())) {
			assertEquals("MySQL", connection.getMetaData().getDatabaseProductName());
			assertInstanceOf(OceanBaseMySql42.class, DialectResolver.getInstance().getDialect(connection));
		}
	}
}
