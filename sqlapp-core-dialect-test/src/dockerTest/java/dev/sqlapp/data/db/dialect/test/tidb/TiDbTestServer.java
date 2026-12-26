/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.tidb;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.UUID;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.images.builder.Transferable;

import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;

/**
 * Disposable TiDB fixtures with unistore, PD/TiKV or TiFlash storage.
 * Each test class owns a separate database. External testing requires an
 * explicitly authorized disposable cluster and verified TLS.
 */
public final class TiDbTestServer {
	static final String IMAGE = System.getProperty("sqlapp.test.tidb.image", "pingcap/tidb:v8.5.4");
	private static final int PORT = 4000;
	private static final String PARAMETERS = "allowLoadLocalInfile=true&characterEncoding=UTF-8&useSSL=false";
	private static GenericContainer<?> container;
	private static Network network;
	private static GenericContainer<?> pd;
	private static GenericContainer<?> tikv;
	private static GenericContainer<?> tiflash;
	private static GenericContainer<?> secondary;
	private static final String MAINTENANCE_ID = "fixture-" + UUID.randomUUID();

	private TiDbTestServer() {
	}

	@SuppressWarnings("resource")
	private static synchronized GenericContainer<?> container() {
		if (container == null) {
			var server = ReusableTestcontainers.configure(new GenericContainer<>(DockerImageName.parse(IMAGE))
					.withExposedPorts(PORT)
					.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(3))));
			String topology = System.getProperty("sqlapp.test.tidb.topology", "unistore");
			if ("tikv".equals(topology) || "tiflash".equals(topology)) {
				startStorage(server);
			} else if (!"unistore".equals(topology)) {
				throw new IllegalArgumentException("Unknown TiDB test topology: " + topology);
			}
			ReusableTestcontainers.start(server);
			container = server;
			try (var connection = connect("", null); var statement = connection.createStatement()) {
				// Without it TiDB parses CHECK constraints and drops them.
				statement.execute("SET GLOBAL tidb_enable_check_constraint = ON");
			} catch (SQLException e) {
				throw new IllegalStateException("Could not prepare the TiDB server", e);
			}
			if ("tiflash".equals(topology)) startTiFlash();
		}
		return container;
	}

	private static void startTiFlash() {
		String release = IMAGE.substring(IMAGE.lastIndexOf(':') + 1);
		String configuration = """
				listen_host = "0.0.0.0"
				path = "/data/tiflash"
				tmp_path = "/data/tmp"
				mark_cache_size = 33554432
				minmax_index_cache_size = 33554432
				[storage.main]
				dir = ["/data/db"]
				[flash]
				service_addr = "0.0.0.0:3930"
				[flash.proxy]
				addr = "0.0.0.0:20170"
				advertise-addr = "tiflash:20170"
				status-addr = "0.0.0.0:20292"
				advertise-status-addr = "tiflash:20292"
				engine-addr = "tiflash:3930"
				data-dir = "/data/proxy"
				config = "/proxy.toml"
				[raft]
				pd_addr = "pd:2379"
				[status]
				metrics_port = 8234
				[logger]
				level = "info"
				log = "/data/tiflash.log"
				errorlog = "/data/error.log"
				[profiles.default]
				max_threads = 2
				max_memory_usage = 1073741824
				max_memory_usage_for_all_queries = 4294967296
				""";
		tiflash = new GenericContainer<>(DockerImageName.parse("pingcap/tiflash:" + release))
				.withNetwork(network).withNetworkAliases("tiflash").withExposedPorts(8234)
				.withCopyToContainer(Transferable.of(configuration), "/tiflash.toml")
				.withCopyToContainer(Transferable.of("[server]\nlabels = { engine = \"tiflash\" }\n"
						+ "[storage.block-cache]\ncapacity = \"128MB\"\n"), "/proxy.toml")
				.withCommand("server", "--config-file=/tiflash.toml")
				.waitingFor(Wait.forHttp("/metrics").forPort(8234).withStartupTimeout(Duration.ofMinutes(4)));
		tiflash.start();
	}

	static boolean distributed() {
		String topology = System.getProperty("sqlapp.test.tidb.topology", "unistore");
		return "tikv".equals(topology) || "tiflash".equals(topology);
	}

	static synchronized Connection secondaryConnection(String database) throws SQLException {
		container();
		if (!distributed()) throw new IllegalStateException("A second TiDB node requires TiKV storage");
		if (secondary == null) {
			secondary = new GenericContainer<>(DockerImageName.parse(IMAGE)).withNetwork(network)
					.withNetworkAliases("tidb-secondary").withExposedPorts(PORT)
					.withCommand("--store=tikv", "--path=pd:2379", "--host=0.0.0.0", "--advertise-address=tidb-secondary")
					.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(3)));
			secondary.start();
		}
		return DriverManager.getConnection("jdbc:mysql://" + secondary.getHost() + ":" + secondary.getMappedPort(PORT)
				+ "/" + database + "?" + PARAMETERS, "root", "");
	}

	private static void startStorage(GenericContainer<?> server) {
		String release = IMAGE.substring(IMAGE.lastIndexOf(':') + 1);
		network = Network.newNetwork();
		pd = new GenericContainer<>(DockerImageName.parse("pingcap/pd:" + release))
				.withNetwork(network).withNetworkAliases("pd").withExposedPorts(2379)
				.withCopyToContainer(Transferable.of("[replication]\nmax-replicas = 1\n"), "/pd.toml")
				.withCommand("--name=pd", "--client-urls=http://0.0.0.0:2379",
						"--advertise-client-urls=http://pd:2379", "--peer-urls=http://0.0.0.0:2380",
						"--advertise-peer-urls=http://pd:2380", "--initial-cluster=pd=http://pd:2380",
						"--data-dir=/data/pd", "--config=/pd.toml")
				.waitingFor(Wait.forHttp("/health").forPort(2379).withStartupTimeout(Duration.ofMinutes(3)));
		pd.start();
		tikv = new GenericContainer<>(DockerImageName.parse("pingcap/tikv:" + release))
				.withNetwork(network).withNetworkAliases("tikv").withExposedPorts(20180)
				.withCommand("--addr=0.0.0.0:20160", "--advertise-addr=tikv:20160",
						"--status-addr=0.0.0.0:20180", "--pd=pd:2379", "--data-dir=/data/tikv")
				.waitingFor(Wait.forHttp("/status").forPort(20180).withStartupTimeout(Duration.ofMinutes(3)));
		tikv.start();
		server.withNetwork(network).withNetworkAliases("tidb")
				.withCommand("--store=tikv", "--path=pd:2379", "--host=0.0.0.0", "--advertise-address=tidb");
	}

	public static String url(final String database, final String parameters) {
		if ("external".equals(System.getProperty("sqlapp.test.tidb.topology"))) {
			if (!"true".equals(System.getenv("SQLAPP_TIDB_CLOUD_ALLOW_DESTRUCTIVE_TESTS")))
				throw new IllegalStateException("SQLAPP_TIDB_CLOUD_ALLOW_DESTRUCTIVE_TESTS=true is required");
			String base = requiredEnvironment("SQLAPP_TIDB_CLOUD_JDBC_URL");
			if (!base.startsWith("jdbc:mysql://"))
				throw new IllegalArgumentException("Cloud JDBC URL must use jdbc:mysql:// and sslMode=VERIFY_IDENTITY");
			int query = base.indexOf('?');
			if (query < 0) throw new IllegalArgumentException("Cloud JDBC URL requires a query containing sslMode=VERIFY_IDENTITY");
			var ssl = java.util.Arrays.stream(base.substring(query + 1).split("&"))
					.filter(parameter -> parameter.regionMatches(true, 0, "sslMode=", 0, 8)).toList();
			if (!ssl.equals(java.util.List.of("sslMode=VERIFY_IDENTITY")))
				throw new IllegalArgumentException("Cloud JDBC URL requires exactly one sslMode=VERIFY_IDENTITY property");
			String address = base.substring(0, query);
			if (!address.endsWith("/") || address.substring("jdbc:mysql://".length()).indexOf('/') != address.length() - "jdbc:mysql://".length() - 1)
				throw new IllegalArgumentException("Cloud JDBC URL must omit the database; tests create and drop disposable databases");
			return address + database + "?" + base.substring(query + 1)
					+ "&allowLoadLocalInfile=true&characterEncoding=UTF-8"
					+ (parameters == null || parameters.isEmpty() ? "" : "&" + parameters);
		}
		var server = container();
		return "jdbc:mysql://" + server.getHost() + ":" + server.getMappedPort(PORT) + "/" + database + "?"
				+ PARAMETERS + (parameters == null || parameters.isEmpty() ? "" : "&" + parameters);
	}

	public static Connection connect(final String database, final String parameters) throws SQLException {
		return DriverManager.getConnection(url(database, parameters), username(), password());
	}

	public static String username() {
		return "external".equals(System.getProperty("sqlapp.test.tidb.topology"))
				? requiredEnvironment("SQLAPP_TIDB_CLOUD_USER") : "root";
	}
	public static String password() {
		return "external".equals(System.getProperty("sqlapp.test.tidb.topology"))
				? requiredEnvironment("SQLAPP_TIDB_CLOUD_PASSWORD") : "";
	}

	private static String requiredEnvironment(String name) {
		String value = System.getenv(name);
		if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required");
		return value;
	}

	/** Explicit fixture identity shared by planning and execution connections. */
	public static Connection maintenanceConnection(final String database, final String parameters) throws SQLException {
		var connection = new dev.sqlapp.jdbc.SqlappConnection(connect(database, parameters));
		connection.setDialectOptions(java.util.Map.of("tidb.maintenanceClusterId", MAINTENANCE_ID));
		return connection;
	}

	public static String createDatabase(final String prefix) throws SQLException {
		String database = prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		try (var connection = connect("", null); var statement = connection.createStatement()) {
			if ("external".equals(System.getProperty("sqlapp.test.tidb.topology"))) {
				try (var rows = statement.executeQuery("SELECT @@GLOBAL.tidb_enable_check_constraint")) {
					if (!rows.next() || !rows.getBoolean(1)) throw new SQLException(
							"Enable tidb_enable_check_constraint on the disposable Cloud cluster before testing; the suite will not change it");
				}
			}
			System.out.println("TiDB server: " + connection.getMetaData().getDatabaseProductVersion());
			statement.execute("CREATE DATABASE " + database);
		}
		return database;
	}

	public static void dropDatabase(final String database) throws SQLException {
		if (database == null)
			return;
		try (var connection = connect("", null); var statement = connection.createStatement()) {
			statement.execute("DROP DATABASE IF EXISTS " + database);
		}
	}
}
