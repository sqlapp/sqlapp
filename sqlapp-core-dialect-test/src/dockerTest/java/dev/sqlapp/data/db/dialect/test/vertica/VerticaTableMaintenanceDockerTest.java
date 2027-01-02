/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.vertica;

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

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.vertica.sql.VerticaOptimizeTableFactory;
import dev.sqlapp.data.db.dialect.vertica.sql.VerticaOptimizeTableFactory.Mode;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.db.sql.TableLockMode;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.GeneratedKeyCounters;
import dev.sqlapp.jdbc.bulk.GeneratedKeyCounters.Action;

/** Table locks, storage merges and key counters. Disposable container only. */
class VerticaTableMaintenanceDockerTest {
	private String url;

	@Test
	void maintainsTables() throws Exception {
		try (var container = new GenericContainer<>("ratiopbc/vertica-ce:v25.1.0-0").withExposedPorts(5433).waitingFor(
				Wait.forLogMessage(".*Vertica is now running.*\\n", 1).withStartupTimeout(Duration.ofMinutes(5)))) {
			container.start();
			url = "jdbc:vertica://" + container.getHost() + ":" + container.getMappedPort(5433) + "/";
			try (var connection = open(); var other = open()) {
				Dialect dialect = DialectResolver.getInstance().getDialect(connection);
				execute(connection, "CREATE SCHEMA \"S 1\"");
				locks(connection, other, dialect);
				merges(connection, dialect);
				identity(connection);
				sequences(connection);
			}
		}
	}

	private static void locks(Connection connection, Connection other, Dialect dialect) throws SQLException {
		execute(connection, "CREATE TABLE \"S 1\".\"Lock T\" (id INT)");
		execute(other, "SET SESSION CHARACTERISTICS AS TRANSACTION ISOLATION LEVEL SERIALIZABLE");
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		var table = new Table("Lock T").setSchemaName("S 1");
		connection.setAutoCommit(false);
		for (TableLockMode mode : TableLockMode.values()) {
			registry.getTableOptions().setLockMode(t -> mode);
			execute(connection, registry.createSqlRequired(table, SqlType.LOCK).getFirst().getSqlText());
			assertEquals(mode == TableLockMode.SHARE ? "S" : "X",
					text(connection, "SELECT lock_mode FROM v_monitor.locks WHERE object_name LIKE '%Lock T%'"));
			String nowait = "LOCK TABLE \"S 1\".\"Lock T\" IN SHARE MODE NOWAIT";
			other.setAutoCommit(false);
			if (mode == TableLockMode.SHARE) {
				execute(other, nowait);
			} else {
				assertThrows(SQLException.class, () -> execute(other, nowait));
			}
			other.rollback();
			connection.commit();
		}
		connection.setAutoCommit(true);
		other.setAutoCommit(true);
	}

	private static void merges(Connection connection, Dialect dialect) throws SQLException {
		execute(connection, "CREATE TABLE \"S 1\".\"Opt'T\" (id INT, v INT)");
		for (int i = 0; i < 3; i++) {
			execute(connection, "INSERT INTO \"S 1\".\"Opt'T\" SELECT " + i + ", 1");
		}
		execute(connection, "DELETE FROM \"S 1\".\"Opt'T\" WHERE id = 1");
		String containers = "SELECT COUNT(*) || ',' || SUM(deleted_row_count) FROM v_monitor.storage_containers"
				+ " WHERE schema_name = 'S 1' AND projection_name LIKE 'Opt%'";
		assertEquals("3,1", text(connection, containers));
		var table = new Table("Opt'T").setSchemaName("S 1");
		var factory = (VerticaOptimizeTableFactory) dialect.createSqlFactoryRegistry().getSqlFactory(table,
				SqlType.OPTIMIZE);
		factory.getOptions().setDecorateSchemaName(true);
		execute(connection, factory.createSql(table).getFirst().getSqlText());
		assertEquals("1,1", text(connection, containers));
		factory.setMode(Mode.PURGE);
		execute(connection, "SELECT MAKE_AHM_NOW()");
		execute(connection, factory.createSql(table).getFirst().getSqlText());
		assertEquals("1,0", text(connection, containers));
		for (Mode mode : Mode.values()) {
			factory.setMode(mode);
			assertThrows(SQLException.class,
					() -> execute(connection, factory.createSql(new Table("missing")).getFirst().getSqlText()));
		}
	}

	private void identity(Connection connection) throws SQLException {
		execute(connection, "CREATE TABLE \"S 1\".\"Id T\" (\"I d\" IDENTITY(1, 1, 10), v INT)");
		execute(connection, "INSERT INTO \"S 1\".\"Id T\" (v) VALUES (1)");
		var table = new Table("Id T").setSchemaName("S 1");
		var id = new Column("I d");
		var v = new Column("v");
		table.getColumns().add(id);
		table.getColumns().add(v);
		assertEquals(Action.NO_GENERATOR,
				GeneratedKeyCounters.synchronize(connection, table, v, 100L, false).action());
		// The first insert took the block 1 to 10
		var safe = GeneratedKeyCounters.synchronize(connection, table, id, 11L, false);
		assertEquals(Action.ALREADY_SAFE, safe.action());
		assertEquals(BigInteger.valueOf(11), safe.next());
		assertEquals(Action.RESTARTED, GeneratedKeyCounters.synchronize(connection, table, id, 100L, false).action());
		assertEquals(Action.ALREADY_SAFE, GeneratedKeyCounters.synchronize(connection, table, id, 50L, false).action());
		try (var fresh = open()) {
			execute(fresh, "INSERT INTO \"S 1\".\"Id T\" (v) VALUES (2)");
		}
		assertEquals("100", text(connection, "SELECT \"I d\" FROM \"S 1\".\"Id T\" WHERE v = 2"));
	}

	private void sequences(Connection connection) throws SQLException {
		execute(connection, "CREATE SEQUENCE \"S 1\".\"Seq 1\" START WITH 10 INCREMENT BY 5");
		execute(connection, "CREATE SEQUENCE s_down START WITH -1 INCREMENT BY -1 MINVALUE -1000 MAXVALUE -1 CACHE 2");
		var fresh = sync(connection, "S 1", "Seq 1", 5, 10);
		assertEquals(Action.ALREADY_SAFE, fresh.action());
		assertEquals(BigInteger.TEN, fresh.next());
		assertEquals(Action.RESTARTED, sync(connection, "S 1", "Seq 1", 5, 200).action());
		assertEquals(Action.ALREADY_SAFE, sync(connection, "S 1", "Seq 1", 5, 150).action());
		assertEquals("200", text(connection, "SELECT \"S 1\".\"Seq 1\".NEXTVAL"));
		assertEquals(Action.RESTARTED, sync(connection, null, "s_down", -1, -50).action());
		assertEquals("-50", text(connection, "SELECT s_down.NEXTVAL"));
		assertEquals(Action.NO_GENERATOR, sync(connection, null, "missing", 1, 5).action());
	}

	private static GeneratedKeyCounters.Result sync(Connection connection, String schema, String name, long step,
			long next) throws SQLException {
		return GeneratedKeyCounters.synchronizeSequence(connection, schema, name, BigInteger.valueOf(step),
				BigInteger.valueOf(next), List.<Map.Entry<Table, Column>>of());
	}

	private Connection open() throws SQLException {
		return DriverManager.getConnection(url, "dbadmin", "");
	}

	private static void execute(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	private static String text(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
			assertTrue(rows.next());
			return rows.getString(1);
		}
	}
}
