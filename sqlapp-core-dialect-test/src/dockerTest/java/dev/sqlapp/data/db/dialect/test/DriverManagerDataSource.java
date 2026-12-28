/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test;

import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.logging.Logger;

import javax.sql.DataSource;

/**
 * Connections of one URL and user through {@link DriverManager}, for a test
 * whose driver has no data source on its compile class path.
 *
 * @param url      JDBC URL
 * @param user     user, or {@code null}
 * @param password password, or {@code null}
 */
public record DriverManagerDataSource(String url, String user, String password) implements DataSource {

	@Override
	public Connection getConnection() throws SQLException {
		return user == null ? DriverManager.getConnection(url) : DriverManager.getConnection(url, user, password);
	}

	@Override
	public Connection getConnection(String username, String pwd) throws SQLException {
		return DriverManager.getConnection(url, username, pwd);
	}

	@Override
	public PrintWriter getLogWriter() {
		return null;
	}

	@Override
	public void setLogWriter(PrintWriter out) {
	}

	@Override
	public void setLoginTimeout(int seconds) {
	}

	@Override
	public int getLoginTimeout() {
		return 0;
	}

	@Override
	public Logger getParentLogger() {
		return Logger.getLogger(DriverManagerDataSource.class.getName());
	}

	@Override
	public <T> T unwrap(Class<T> type) throws SQLException {
		throw new SQLException("Not a wrapper of " + type);
	}

	@Override
	public boolean isWrapperFor(Class<?> type) {
		return false;
	}
}
