/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.opengauss;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;

/**
 * A disposable openGauss container for the PostgreSQL JDBC driver. The official
 * images allow sha256 authentication only (5.0) or create users before any
 * client can connect, so {@link #start} switches the container to md5 and
 * creates a dedicated user and a PostgreSQL-compatible database
 * ({@value #PG_DATABASE}), together with one database for each other mode the
 * tests use. Tests do not rely on the mode of the default {@code postgres}
 * database: it is {@code A} in the official images and {@code PG} in the
 * Enmotech 6.0.0 image.
 */
final class OpenGaussTestDatabase {
	static final String USER = "sqlapp_test";
	static final String PASSWORD = "Sqlapp@2026x";
	static final String PG_DATABASE = "sqlapp_pg";
	/** An Oracle-compatible ({@code A}) database. */
	static final String A_DATABASE = "sqlapp_a";
	/**
	 * A MySQL-compatible ({@code B}) database. openGauss 7.0 installs the
	 * {@code dolphin} extension in it; the 5.0 image has no dolphin.
	 */
	static final String B_DATABASE = "sqlapp_b";
	/** A Teradata-compatible ({@code C}) database. */
	static final String C_DATABASE = "sqlapp_c";

	private final GenericContainer<?> container = ReusableTestcontainers.configure(new GenericContainer<>(
			DockerImageName.parse(System.getProperty("sqlapp.test.opengauss.image", "opengauss/opengauss-server:7.0.0-RC3.B025")))
			.withEnv("GS_PASSWORD", "Sqlapp@Init1").withExposedPorts(5432)
			// The MOT engine of the Enmotech 6.0.0 image sets thread priorities and
			// stops the server at startup without this capability.
			.withCreateContainerCmdModifier(command -> command.getHostConfig()
					.withCapAdd(com.github.dockerjava.api.model.Capability.SYS_NICE))
			.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(5))));

	private String gsqlEnvironment;
	private String osUser;

	void start() throws Exception {
		ReusableTestcontainers.start(container);
		osUser = exec("stat -c %U /var/lib/opengauss/data").strip();
		final String gsql = exec("find / -path /proc -prune -o -name gsql -type f -print | head -1").strip();
		final String home = gsql.substring(0, gsql.lastIndexOf("/bin/gsql"));
		gsqlEnvironment = "export GAUSSHOME=" + home + "; export PATH=" + home + "/bin:$PATH; export LD_LIBRARY_PATH="
				+ home + "/lib:$LD_LIBRARY_PATH; ";
		// The entrypoint execs the final server after its temporary initialization server.
		final long deadline = System.nanoTime() + Duration.ofMinutes(5).toNanos();
		while (true) {
			final String comm = exec("cat /proc/1/comm").strip();
			if ("gaussdb".equals(comm) && asOsUser("gsql -d postgres -A -t -c 'SELECT 1'").strip().equals("1")) {
				break;
			}
			if (System.nanoTime() > deadline) {
				throw new IllegalStateException("openGauss did not become ready: " + container.getLogs());
			}
			Thread.sleep(2000);
		}
		asOsUser("gs_guc reload -D /var/lib/opengauss/data -c \"password_encryption_type=1\"");
		asOsUser("gs_guc reload -D /var/lib/opengauss/data -h \"host all all 0.0.0.0/0 md5\"");
		gsql("postgres", "CREATE USER " + USER + " WITH SYSADMIN PASSWORD '" + PASSWORD + "'");
		gsql("postgres", "CREATE DATABASE " + PG_DATABASE + " DBCOMPATIBILITY 'PG'");
		gsql("postgres", "CREATE DATABASE " + A_DATABASE + " DBCOMPATIBILITY 'A'");
		gsql("postgres", "CREATE DATABASE " + B_DATABASE + " DBCOMPATIBILITY 'B'");
		// openGauss 6.0 loads dolphin into a new B database on the first connection
		// of the initial user and refuses other users until then.
		gsql(B_DATABASE, "SELECT 1");
		alignDolphinDefaults();
		gsql("postgres", "CREATE DATABASE " + C_DATABASE + " DBCOMPATIBILITY 'C'");
		SQLException last = null;
		for (int attempt = 0; attempt < 30; attempt++) {
			try (var connection = connect(PG_DATABASE, "")) {
				System.out.println("openGauss JDBC version: " + connection.getMetaData().getDatabaseProductVersion());
				return;
			} catch (SQLException e) {
				last = e;
				Thread.sleep(1000);
			}
		}
		throw new IllegalStateException("Cannot connect to openGauss with md5 authentication", last);
	}

	/**
	 * The B tests are written for the defaults of dolphin 5 (openGauss 7.0): names
	 * keep their case and {@code "x"} is a string. dolphin 4 (openGauss 6.0)
	 * lower-cases names and has {@code ansi_quotes} and {@code pipes_as_concat}
	 * in {@code dolphin.sql_mode}; there the B database gets the dolphin 5
	 * behavior, and {@code OpenGaussBIntegrationTest} runs a test with the
	 * dolphin 4 defaults in its session.
	 */
	private void alignDolphinDefaults() throws Exception {
		final String lowerCase = asOsUser("gsql -d " + B_DATABASE
				+ " -A -t -c \"SELECT setting FROM pg_settings WHERE name = 'dolphin.lower_case_table_names'\"").strip();
		if (lowerCase.isEmpty()) {
			// no dolphin
			return;
		}
		if (!"0".equals(lowerCase)) {
			gsql("postgres", "ALTER DATABASE " + B_DATABASE + " SET dolphin.lower_case_table_names = 0");
		}
		final String modes = asOsUser("gsql -d " + B_DATABASE
				+ " -A -t -c \"SELECT setting FROM pg_settings WHERE name = 'dolphin.sql_mode'\"").strip();
		final String aligned = java.util.Arrays.stream(modes.split(","))
				.filter(mode -> !mode.equals("ansi_quotes") && !mode.equals("pipes_as_concat"))
				.collect(java.util.stream.Collectors.joining(","));
		if (!aligned.equals(modes)) {
			gsql("postgres", "ALTER DATABASE " + B_DATABASE + " SET dolphin.sql_mode = '" + aligned + "'");
		}
	}

	void stop() {
		ReusableTestcontainers.stop(container);
	}

	String url(final String database, final String options) {
		return "jdbc:postgresql://" + container.getHost() + ":" + container.getMappedPort(5432) + "/" + database
				+ "?connectTimeout=10&socketTimeout=120" + options;
	}

	Connection connect(final String database, final String options) throws SQLException {
		return DriverManager.getConnection(url(database, options), USER, PASSWORD);
	}

	private String exec(final String command) throws Exception {
		var result = container.execInContainer("sh", "-c", command);
		if (result.getExitCode() != 0) {
			throw new IllegalStateException(command + ": " + result.getStderr() + result.getStdout());
		}
		return result.getStdout();
	}

	private String asOsUser(final String command) throws Exception {
		var result = container.execInContainer("su", "-", osUser, "-c", gsqlEnvironment + command);
		return result.getExitCode() == 0 ? result.getStdout() : "";
	}

	/** Changes a setting of the running server. */
	void setting(final String name, final String value) throws Exception {
		asOsUser("gs_guc reload -D /var/lib/opengauss/data -c \"" + name + "=" + value + "\"");
		for (int i = 0; i < 20; i++) {
			if (asOsUser("gsql -d postgres -A -t -c 'SHOW " + name + "'").strip().equals(value)) {
				return;
			}
			Thread.sleep(500);
		}
		throw new IllegalStateException(name + " did not become " + value);
	}

	void gsql(final String database, final String sql) throws Exception {
		var result = container.execInContainer("su", "-", osUser, "-c",
				gsqlEnvironment + "gsql -d " + database + " -v ON_ERROR_STOP=1 -c \"" + sql + "\"");
		if (result.getExitCode() != 0) {
			throw new IllegalStateException(sql + ": " + result.getStderr() + result.getStdout());
		}
	}
}
