/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.tidb;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.UUID;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;

/**
 * One disposable single-process TiDB server (unistore storage) per test JVM.
 * Each test class owns a separate database. TiKV, PD, TiFlash and
 * multi-node placement are not covered.
 */
final class TiDbTestServer {
	static final String IMAGE = System.getProperty("sqlapp.test.tidb.image", "pingcap/tidb:v8.5.4");
	private static final int PORT = 4000;
	private static final String PARAMETERS = "allowLoadLocalInfile=true&characterEncoding=UTF-8&useSSL=false";
	private static GenericContainer<?> container;

	private TiDbTestServer() {
	}

	@SuppressWarnings("resource")
	private static synchronized GenericContainer<?> container() {
		if (container == null) {
			var server = ReusableTestcontainers.configure(new GenericContainer<>(DockerImageName.parse(IMAGE))
					.withExposedPorts(PORT)
					.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(3))));
			ReusableTestcontainers.start(server);
			container = server;
			try (var connection = connect("", null); var statement = connection.createStatement()) {
				// Without it TiDB parses CHECK constraints and drops them.
				statement.execute("SET GLOBAL tidb_enable_check_constraint = ON");
			} catch (SQLException e) {
				throw new IllegalStateException("Could not prepare the TiDB server", e);
			}
		}
		return container;
	}

	static String url(final String database, final String parameters) {
		var server = container();
		return "jdbc:mysql://" + server.getHost() + ":" + server.getMappedPort(PORT) + "/" + database + "?"
				+ PARAMETERS + (parameters == null || parameters.isEmpty() ? "" : "&" + parameters);
	}

	static Connection connect(final String database, final String parameters) throws SQLException {
		return DriverManager.getConnection(url(database, parameters), "root", "");
	}

	static String createDatabase(final String prefix) throws SQLException {
		String database = prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		try (var connection = connect("", null); var statement = connection.createStatement()) {
			System.out.println("TiDB server: " + connection.getMetaData().getDatabaseProductVersion());
			statement.execute("CREATE DATABASE " + database);
		}
		return database;
	}

	static void dropDatabase(final String database) throws SQLException {
		if (database == null)
			return;
		try (var connection = connect("", null); var statement = connection.createStatement()) {
			statement.execute("DROP DATABASE IF EXISTS " + database);
		}
	}
}
