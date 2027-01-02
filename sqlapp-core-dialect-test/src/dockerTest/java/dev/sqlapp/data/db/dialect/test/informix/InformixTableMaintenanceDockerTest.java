/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.informix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.informix.bulk.InformixBulkInsertExecutor;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.db.sql.TableLockMode;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkOption;
import dev.sqlapp.jdbc.bulk.GeneratedKeyCounters;
import dev.sqlapp.jdbc.bulk.GeneratedKeyCounters.Action;

/** Table locks, rebuilds and key counters. Disposable containers only. */
class InformixTableMaintenanceDockerTest {
	@ParameterizedTest
	@ValueSource(strings = { "ibmcom/informix-developer-database:12.10.FC12W1DE",
			"icr.io/informix/informix-developer-database:14.10.FC9W1DE",
			"icr.io/informix/informix-developer-database:15.0.1.0.3" })
	void maintainsTables(String image) throws Exception {
		try (var container = new GenericContainer<>(image).withPrivilegedMode(true).withEnv("LICENSE", "accept")
				.withEnv("STORAGE", "local").withEnv("SIZE", "small").withExposedPorts(9088)
				.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(5)))) {
			container.start();
			String endpoint = "jdbc:informix-sqli://" + container.getHost() + ":" + container.getMappedPort(9088) + "/";
			createDatabase(endpoint);
			try (var connection = open(endpoint); var other = open(endpoint)) {
				System.out.println("Informix: " + connection.getMetaData().getDatabaseProductVersion());
				Dialect dialect = DialectResolver.getInstance().getDialect(connection);
				locks(connection, other, dialect);
				rebuilds(connection, dialect);
				serials(connection, dialect, "SERIAL", DataType.INT);
				serials(connection, dialect, "SERIAL8", DataType.BIGINT);
				serials(connection, dialect, "BIGSERIAL", DataType.BIGINT);
				sequences(connection);
			}
		}
	}

	private static void locks(Connection connection, Connection other, Dialect dialect) throws SQLException {
		execute(connection, "CREATE TABLE \"Lock T\" (id INTEGER)");
		var registry = dialect.createSqlFactoryRegistry();
		var table = new Table("Lock T");
		for (TableLockMode mode : TableLockMode.values()) {
			registry.getTableOptions().setLockMode(t -> mode);
			String sql = registry.createSqlRequired(table, SqlType.LOCK).getFirst().getSqlText();
			assertThrows(SQLException.class, () -> execute(connection, sql), "needs a transaction");
			connection.setAutoCommit(false);
			execute(connection, sql);
			assertThrows(SQLException.class, () -> execute(other, "INSERT INTO \"Lock T\" VALUES (1)"));
			// Only share locks go together
			other.setAutoCommit(false);
			String share = "LOCK TABLE \"Lock T\" IN SHARE MODE";
			if (mode == TableLockMode.SHARE) {
				execute(other, share);
			} else {
				assertThrows(SQLException.class, () -> execute(other, share));
			}
			other.rollback();
			other.setAutoCommit(true);
			connection.commit();
			connection.setAutoCommit(true);
		}
		execute(other, "INSERT INTO \"Lock T\" VALUES (1)");
	}

	private static void rebuilds(Connection connection, Dialect dialect) throws SQLException {
		execute(connection, "CREATE TABLE opt_t (id INTEGER NOT NULL PRIMARY KEY, kind INTEGER, v CHAR(500))");
		execute(connection, "CREATE INDEX opt_i ON opt_t (kind)");
		execute(connection, "CREATE TABLE opt_c (id INTEGER REFERENCES opt_t (id))");
		connection.setAutoCommit(false);
		try (var insert = connection.prepareStatement("INSERT INTO opt_t VALUES (?, ?, 'x')")) {
			for (int i = 1; i <= 4000; i++) {
				insert.setInt(1, i);
				insert.setInt(2, i % 7);
				insert.addBatch();
			}
			insert.executeBatch();
		}
		connection.commit();
		connection.setAutoCommit(true);
		execute(connection, "DELETE FROM opt_t WHERE MOD(id, 20) <> 0");
		String pages = "SELECT h.npused FROM systables t, sysmaster:sysptnhdr h"
				+ " WHERE t.partnum = h.partnum AND t.tabname = 'opt_t'";
		long before = number(connection, pages);
		var table = read(connection, dialect, "opt_t");
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"SELECT DBINFO('dbspace', partnum) FROM systables WHERE tabname = 'opt_t'")) {
			rows.next();
			table.setTableSpaceName(rows.getString(1).trim());
		}
		execute(connection,
				dialect.createSqlFactoryRegistry().createSqlRequired(table, SqlType.OPTIMIZE).getFirst().getSqlText());
		long after = number(connection, pages);
		assertTrue(after < before / 5, before + " -> " + after);
		assertEquals(200, number(connection, "SELECT COUNT(*) FROM opt_t"));
		var rebuilt = read(connection, dialect, "opt_t");
		assertEquals(table.getIndexes().size(), rebuilt.getIndexes().size());
		assertEquals(List.of("id"), rebuilt.getPrimaryKeyConstraint().getColumns().stream().map(c -> c.getName()).toList());
		assertEquals(1, number(connection, "SELECT COUNT(*) FROM sysconstraints WHERE constrtype = 'R'"));

		execute(connection, "CREATE TABLE opt_f (id INTEGER) FRAGMENT BY EXPRESSION PARTITION a (id < 10) IN rootdbs,"
				+ " PARTITION b REMAINDER IN rootdbs");
		var fragmented = read(connection, dialect, "opt_f");
		assertThrows(IllegalArgumentException.class,
				() -> dialect.createSqlFactoryRegistry().createSqlRequired(fragmented, SqlType.OPTIMIZE));
	}

	private static void serials(Connection connection, Dialect dialect, String type, DataType dataType)
			throws SQLException {
		String name = "t_" + type.toLowerCase(java.util.Locale.ROOT);
		execute(connection, "CREATE TABLE " + name + " (id " + type + " NOT NULL PRIMARY KEY, v INTEGER)");
		var table = new Table(name);
		table.setDialect(dialect);
		table.getColumns().add(new Column("id").setDataType(dataType).setNotNull(true));
		table.getColumns().add(new Column("v").setDataType(DataType.INT));
		for (long id : new long[] { 5, 42 }) {
			table.getRows().add(row -> {
				row.put("id", id);
				row.put("v", 1);
			});
		}
		assertEquals(2, new InformixBulkInsertExecutor(dialect).execute(connection, table, BulkOption.defaults()));
		assertEquals(Action.FOLLOWS_INSERTED_KEYS,
				GeneratedKeyCounters.synchronize(connection, table, table.getColumns().get("id"), null, false).action());
		execute(connection, "INSERT INTO " + name + " (v) VALUES (2)");
		assertEquals(43, number(connection, "SELECT id FROM " + name + " WHERE v = 2"));
	}

	private static void sequences(Connection connection) throws SQLException {
		execute(connection, "CREATE SEQUENCE \"Seq 1\" START WITH 10 INCREMENT BY 5 CACHE 20");
		execute(connection, "CREATE SEQUENCE s_down START WITH -1 INCREMENT BY -1");
		for (String schema : new String[] { null, "informix" }) {
			// Values are cached now; the counter must still be seen behind 60
			number(connection, "SELECT \"Seq 1\".NEXTVAL FROM TABLE(SET{1})");
			long target = schema == null ? 60 : 200;
			assertEquals(Action.RESTARTED, sync(connection, schema, "Seq 1", 5, target).action());
			assertEquals(target, number(connection, "SELECT \"Seq 1\".NEXTVAL FROM TABLE(SET{1})"));
		}
		sync(connection, null, "Seq 1", 5, 300);
		// An unused restart is not moved back
		assertEquals(Action.ALREADY_SAFE, sync(connection, null, "Seq 1", 5, 250).action());
		assertEquals(305, number(connection, "SELECT \"Seq 1\".NEXTVAL FROM TABLE(SET{1})"));
		assertEquals(Action.RESTARTED, sync(connection, null, "s_down", -1, -50).action());
		assertEquals(-50, number(connection, "SELECT s_down.NEXTVAL FROM TABLE(SET{1})"));
		assertEquals(Action.NO_GENERATOR, sync(connection, null, "missing", 1, 5).action());
	}

	private static GeneratedKeyCounters.Result sync(Connection connection, String schema, String name, long step,
			long next) throws SQLException {
		return GeneratedKeyCounters.synchronizeSequence(connection, schema, name, BigInteger.valueOf(step),
				BigInteger.valueOf(next), List.<Map.Entry<Table, Column>>of());
	}

	private static Table read(Connection connection, Dialect dialect, String name) {
		var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
		reader.setObjectName(name);
		return reader.getAllFull(connection).getFirst();
	}

	private static void createDatabase(String endpoint) throws Exception {
		SQLException last = null;
		for (int attempt = 0; attempt < 90; attempt++) {
			try (var setup = DriverManager.getConnection(
					endpoint + "sysmaster:INFORMIXSERVER=informix;DELIMIDENT=Y", "informix", "in4mix")) {
				execute(setup, "CREATE DATABASE maintenance_test WITH LOG");
				return;
			} catch (SQLException e) {
				last = e;
				Thread.sleep(2000);
			}
		}
		throw last;
	}

	private static Connection open(String endpoint) throws SQLException {
		return DriverManager.getConnection(endpoint + "maintenance_test:INFORMIXSERVER=informix;DELIMIDENT=Y",
				"informix", "in4mix");
	}

	private static void execute(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	private static long number(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
			assertTrue(rows.next());
			return rows.getLong(1);
		}
	}
}
