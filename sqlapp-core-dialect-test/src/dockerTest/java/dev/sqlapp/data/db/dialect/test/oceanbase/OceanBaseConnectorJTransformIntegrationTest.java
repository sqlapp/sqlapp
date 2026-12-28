/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oceanbase;

import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.logging.Logger;

/**
 * The MySQL-family Transform scenarios through OceanBase Connector/J. The
 * driver has no {@code connectionTimeZone}; the session time zone and SQL mode
 * are set with {@code sessionVariables}.
 */
class OceanBaseConnectorJTransformIntegrationTest extends OceanBaseMySqlTransformIntegrationTest {
	/**
	 * The driver does not URL-decode parameters, so this is a connection property.
	 */
	private static final String SESSION = "time_zone='+00:00',"
			+ "sql_mode='STRICT_TRANS_TABLES,NO_ZERO_DATE,NO_ZERO_IN_DATE,ERROR_FOR_DIVISION_BY_ZERO,NO_ENGINE_SUBSTITUTION'";

	@Override
	protected Connection connection() throws SQLException {
		var properties = OceanBaseTestServer.properties();
		properties.setProperty("sessionVariables", SESSION);
		return DriverManager.getConnection(
				OceanBaseConnectorJCompatibilityTest.vendorUrl(OceanBaseTestServer.url(database, null)), properties);
	}

	@Override
	protected javax.sql.DataSource dataSource() throws SQLException {
		return new javax.sql.DataSource() {
			@Override
			public Connection getConnection() throws SQLException {
				return connection();
			}

			@Override
			public Connection getConnection(final String user, final String password) throws SQLException {
				throw new SQLFeatureNotSupportedException();
			}

			@Override
			public PrintWriter getLogWriter() {
				return null;
			}

			@Override
			public void setLogWriter(final PrintWriter out) {
			}

			@Override
			public void setLoginTimeout(final int seconds) {
			}

			@Override
			public int getLoginTimeout() {
				return 0;
			}

			@Override
			public Logger getParentLogger() throws SQLFeatureNotSupportedException {
				throw new SQLFeatureNotSupportedException();
			}

			@Override
			public <T> T unwrap(final Class<T> type) throws SQLException {
				throw new SQLException("Not a wrapper");
			}

			@Override
			public boolean isWrapperFor(final Class<?> type) {
				return false;
			}
		};
	}
}
