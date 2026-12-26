/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oceanbase;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Properties;
import java.util.UUID;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql43;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;

/**
 * One disposable OceanBase CE observer per test JVM.
 * <p>
 * The {@code mini} deployment boots in minutes, so OceanBase test classes share
 * it and each owns a separate database. Testcontainers removes the container
 * when the JVM exits unless opt-in reuse is enabled.
 * <p>
 * With {@code -Dsqlapp.test.oceanbase.proxy=true} every connection goes through
 * a disposable obproxy (ODP) container in front of the observer, with the
 * {@code user@tenant#cluster} login form. Distributed placement and
 * Enterprise-only features are not covered.
 */
final class OceanBaseTestServer {
	static final String IMAGE = System.getProperty("sqlapp.test.oceanbase.image", "oceanbase/oceanbase-ce:4.3.5-lts");
	static final boolean PROXY = Boolean.getBoolean("sqlapp.test.oceanbase.proxy");
	static final String PROXY_IMAGE = System.getProperty("sqlapp.test.oceanbase.proxyImage",
			"oceanbase/obproxy-ce:4.3.5.0-3");
	private static final String CLUSTER = "obcluster";
	static final String USER = login("root");
	private static final int PORT = 2881;
	private static final int PROXY_PORT = 2883;
	/**
	 * Test-only password of the sys-tenant account obproxy reads the cluster with.
	 */
	private static final String PROXYRO_PASSWORD = "sqlapp-proxyro";
	private static GenericContainer<?> proxy;
	private static final String BASE_PARAMETERS = "allowLoadLocalInfile=true&characterEncoding=UTF-8&useSSL=false";
	private static GenericContainer<?> container;

	private OceanBaseTestServer() {
	}

	/**
	 * @return the login of a {@code test}-tenant user, with the cluster through
	 *         obproxy
	 */
	static String login(final String user) {
		return user + "@test" + (PROXY ? "#" + CLUSTER : "");
	}

	@SuppressWarnings("resource")
	private static synchronized GenericContainer<?> container() {
		if (container == null) {
			var observer = new GenericContainer<>(DockerImageName.parse(IMAGE)).withEnv("MODE", "mini")
					.withExposedPorts(PORT)
					.waitingFor(Wait.forLogMessage(".*boot success!.*", 1).withStartupTimeout(Duration.ofMinutes(15)));
			if (!PROXY) {
				var started = ReusableTestcontainers.configure(observer);
				ReusableTestcontainers.start(started);
				container = started;
				return container;
			}
			// The proxy pair is always disposable: reuse would keep the network.
			var network = Network.newNetwork();
			observer.withEnv("OB_CLUSTER_NAME", CLUSTER).withNetwork(network).start();
			try (var connection = DriverManager.getConnection(
					"jdbc:mysql://" + observer.getHost() + ":" + observer.getMappedPort(PORT) + "/?useSSL=false",
					"root@sys", ""); var statement = connection.createStatement()) {
				statement.execute("CREATE USER IF NOT EXISTS proxyro IDENTIFIED BY '" + PROXYRO_PASSWORD + "'");
				statement.execute("ALTER USER proxyro IDENTIFIED BY '" + PROXYRO_PASSWORD + "'");
				statement.execute("GRANT SELECT ON *.* TO proxyro");
			} catch (SQLException e) {
				throw new IllegalStateException("Could not prepare the obproxy account", e);
			}
			var started = new GenericContainer<>(DockerImageName.parse(PROXY_IMAGE)).withNetwork(network)
					.withEnv("APP_NAME", "sqlapp_test").withEnv("OB_CLUSTER", CLUSTER)
					// obproxy exits at startup when the RS list names a host instead of an IP.
					.withEnv("RS_LIST", observerAddress(observer, network) + ":" + PORT)
					.withEnv("PROXYRO_PASSWORD", PROXYRO_PASSWORD)
					// MySQL-mode temporary tables through ODP need these proxy settings.
					.withEnv("ODP_SERVER_PROTOCOL", "OceanBase 2.0").withEnv("ODP_CLIENT_SESSION_ID_VERSION", "2")
					.withEnv("ODP_PROXY_ID", "1").withExposedPorts(PROXY_PORT)
					.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(5)));
			started.start();
			container = observer;
			proxy = started;
		}
		return container;
	}

	private static String observerAddress(final GenericContainer<?> observer, final Network network) {
		return observer.getContainerInfo().getNetworkSettings().getNetworks().values().stream()
				.filter(n -> network.getId().equals(n.getNetworkID())).map(n -> n.getIpAddress()).findFirst()
				.orElseThrow(() -> new IllegalStateException("The observer has no address on the proxy network"));
	}

	static String url(final String database, final String parameters) {
		var server = container();
		String endpoint = proxy == null ? server.getHost() + ":" + server.getMappedPort(PORT)
				: proxy.getHost() + ":" + proxy.getMappedPort(PROXY_PORT);
		return "jdbc:mysql://" + endpoint + "/" + database + "?" + BASE_PARAMETERS
				+ (parameters == null || parameters.isEmpty() ? "" : "&" + parameters);
	}

	static Properties properties() {
		var properties = new Properties();
		properties.setProperty("user", USER);
		properties.setProperty("password", "");
		return properties;
	}

	private static Boolean release43;

	/**
	 * @return whether the server is OceanBase 4.3 or later, which has the INVISIBLE
	 *         columns and MySQL-compatible temporary tables 4.2 lacks
	 */
	static synchronized boolean release43() throws SQLException {
		if (release43 == null) {
			try (var connection = connect("", null)) {
				release43 = DialectResolver.getInstance().getDialect(connection) instanceof OceanBaseMySql43;
			}
		}
		return release43;
	}

	static Connection connect(final String database, final String parameters) throws SQLException {
		return DriverManager.getConnection(url(database, parameters), properties());
	}

	static String createDatabase(final String prefix) throws SQLException {
		String database = prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		try (var connection = connect("", null); var statement = connection.createStatement()) {
			System.out.println("OceanBase server: " + connection.getMetaData().getDatabaseProductVersion());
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
