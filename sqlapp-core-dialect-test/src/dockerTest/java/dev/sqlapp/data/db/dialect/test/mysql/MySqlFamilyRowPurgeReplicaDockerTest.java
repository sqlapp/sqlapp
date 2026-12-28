/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.mysql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.mysql.MySQLContainer;

import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableResult;

/**
 * Row purge on the source of a running replica, on MySQL 8.4 and MariaDB 11.4
 * with {@code binlog_format=MIXED}: after the replica has applied the binary
 * log, it has the same rows as the source. An unordered
 * {@code DELETE ... LIMIT} replicated as a statement could delete other rows on
 * the replica. See {@code docs/gradle-plugin/row-purge.md}.
 */
class MySqlFamilyRowPurgeReplicaDockerTest {

	private static final String PASSWORD = "sqlapp-replica";

	@TempDir
	Path directory;

	private static JdbcDatabaseContainer<?> container(String image, Network network, String alias, int serverId) {
		List<String> options = new ArrayList<>(List.of("--server-id=" + serverId, "--log-bin=sqlapp-bin",
				"--binlog-format=MIXED"));
		if (image.startsWith("mariadb")) {
			return new MariaDBContainer(image).withPassword(PASSWORD).withUrlParam("sslMode", "disable")
					.withNetwork(network).withNetworkAliases(alias).withCommand(options.toArray(String[]::new));
		}
		options.addAll(List.of("--gtid-mode=ON", "--enforce-gtid-consistency=ON"));
		return new MySQLContainer(image).withPassword(PASSWORD).withNetwork(network).withNetworkAliases(alias)
				.withCommand(options.toArray(String[]::new));
	}

	private static RowPurgeDockerScenarios root(JdbcDatabaseContainer<?> container, Path directory) {
		return new RowPurgeDockerScenarios(RowPurgeDockerScenarios
				.dataSource(() -> DriverManager.getConnection(container.getJdbcUrl(), "root", PASSWORD)), directory,
				false);
	}

	@ParameterizedTest
	@ValueSource(strings = { "mysql:8.4", "mariadb:11.4" })
	void theReplicaKeepsTheSameRowsAsTheSource(String image) throws Exception {
		boolean mariadb = image.startsWith("mariadb");
		try (Network network = Network.newNetwork();
				JdbcDatabaseContainer<?> source = container(image, network, "source", 1);
				JdbcDatabaseContainer<?> replica = container(image, network, "replica", 2)) {
			source.start();
			replica.start();
			Path work = Files.createTempDirectory(directory, "replica");
			RowPurgeDockerScenarios primary = root(source, work);
			RowPurgeDockerScenarios secondary = root(replica, work);
			// the replica starts at the current position of the source, so the setup
			// of each container is not replayed on the other
			String position = single(primary, mariadb ? "SELECT @@GLOBAL.gtid_current_pos" : "SELECT @@GLOBAL.gtid_executed");
			if (mariadb) {
				secondary.execute("SET GLOBAL gtid_slave_pos = '" + position + "'",
						"CHANGE MASTER TO MASTER_HOST = 'source', MASTER_USER = 'root', MASTER_PASSWORD = '" + PASSWORD
								+ "', MASTER_USE_GTID = slave_pos",
						"START SLAVE");
			} else {
				secondary.execute("RESET BINARY LOGS AND GTIDS", "SET GLOBAL gtid_purged = '" + position + "'",
						"CHANGE REPLICATION SOURCE TO SOURCE_HOST = 'source', SOURCE_USER = 'root', SOURCE_PASSWORD = '"
								+ PASSWORD + "', SOURCE_AUTO_POSITION = 1, GET_SOURCE_PUBLIC_KEY = 1",
						"START REPLICA");
			}

			primary.execute("CREATE TABLE test.purge_1 (id bigint PRIMARY KEY, created_at datetime NOT NULL, "
					+ "status varchar(10) NOT NULL, INDEX purge_1_created (created_at))");
			primary.insertRows("test.purge_1");
			RowPurgeTableResult result = primary.apply(primary.policies("test.purge_1", primary.closedFilter()), null);
			assertEquals(RowPurgeTableResult.Status.APPLIED, result.status(), result.message());
			assertEquals(20, result.deletedRows());

			String done = single(primary, mariadb ? "SELECT @@GLOBAL.gtid_current_pos" : "SELECT @@GLOBAL.gtid_executed");
			String waited = single(secondary, mariadb ? "SELECT MASTER_GTID_WAIT('" + done + "', 60)"
					: "SELECT WAIT_FOR_EXECUTED_GTID_SET('" + done + "', 60)");
			assertEquals("0", waited, "the replica applied the purge: " + replicaStatus(secondary, mariadb));
			List<Long> expected = ids(primary);
			assertEquals(10, expected.size());
			assertEquals(expected, ids(secondary));
		}
	}

	private static String single(RowPurgeDockerScenarios db, String sql) throws SQLException {
		try (Connection connection = db.dataSource().getConnection(); Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery(sql)) {
			assertTrue(rs.next(), sql);
			return rs.getString(1);
		}
	}

	private static List<Long> ids(RowPurgeDockerScenarios db) throws SQLException {
		List<Long> ids = new ArrayList<>();
		try (Connection connection = db.dataSource().getConnection(); Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT id FROM test.purge_1 ORDER BY id")) {
			while (rs.next()) {
				ids.add(rs.getLong(1));
			}
		}
		return ids;
	}

	private static String replicaStatus(RowPurgeDockerScenarios db, boolean mariadb) {
		try (Connection connection = db.dataSource().getConnection(); Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery(mariadb ? "SHOW SLAVE STATUS" : "SHOW REPLICA STATUS")) {
			if (!rs.next()) {
				return "no replica status";
			}
			StringBuilder builder = new StringBuilder();
			for (String column : List.of(mariadb ? "Slave_IO_Running" : "Replica_IO_Running",
					mariadb ? "Slave_SQL_Running" : "Replica_SQL_Running", "Last_IO_Error", "Last_SQL_Error")) {
				builder.append(column).append('=').append(rs.getString(column)).append("; ");
			}
			return builder.toString();
		} catch (SQLException e) {
			return e.getMessage();
		}
	}
}
