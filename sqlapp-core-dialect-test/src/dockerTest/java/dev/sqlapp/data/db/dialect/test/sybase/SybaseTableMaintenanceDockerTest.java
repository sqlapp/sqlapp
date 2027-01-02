/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sybase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.sybase.bulk.SybaseBulkInsertExecutor;
import dev.sqlapp.data.db.dialect.sybase.sql.SybaseOptimizeTableFactory;
import dev.sqlapp.data.db.dialect.sybase.sql.SybaseOptimizeTableFactory.Mode;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkOption;
import dev.sqlapp.jdbc.bulk.GeneratedKeyCounters;
import dev.sqlapp.jdbc.bulk.GeneratedKeyCounters.Action;

/** Reorganization and identity counters. Disposable container only. */
class SybaseTableMaintenanceDockerTest {
	@Test
	void maintainsTables() throws Exception {
		try (var container = new GenericContainer<>("blieusong/ase-server:latest")
				.withCreateContainerCmdModifier(command -> command.withHostName("ase-server")
						.withEntrypoint("/home/sybase/bin/entrypoint.sh").withWorkingDir("/home/sybase"))
				.withExposedPorts(5000)
				.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(4)))) {
			container.start();
			String url = "jdbc:jtds:sybase://" + container.getHost() + ":" + container.getMappedPort(5000) + "/";
			try (var setup = connect(url + "master")) {
				execute(setup, "CREATE DATABASE maintenance_test");
				execute(setup, "EXEC sp_dboption maintenance_test, 'trunc log on chkpt', true");
			}
			try (var connection = connect(url + "maintenance_test"); var master = connect(url + "master")) {
				Dialect dialect = DialectResolver.getInstance().getDialect(connection);
				reorganizes(connection, master, dialect);
				followsKeys(connection, dialect);
			}
		}
	}

	private static void reorganizes(Connection connection, Connection master, Dialect dialect) throws SQLException {
		execute(connection, "CREATE TABLE [row t] (id INT PRIMARY KEY, v VARCHAR(200)) LOCK DATAROWS");
		execute(connection, "CREATE TABLE page_t (id INT PRIMARY KEY, v VARCHAR(200)) LOCK ALLPAGES");
		for (String name : new String[] { "row t", "page_t" }) {
			for (int i = 0; i < 300; i++) {
				execute(connection, "INSERT INTO [" + name + "] VALUES (" + i + ", REPLICATE('x', 150))");
			}
			execute(connection, "DELETE FROM [" + name + "] WHERE id % 20 <> 0");
		}
		var rows = new Table("row t").setSchemaName("dbo");
		var pages = new Table("page_t").setSchemaName("dbo");
		var factory = (SybaseOptimizeTableFactory) dialect.createSqlFactoryRegistry().getSqlFactory(rows,
				SqlType.OPTIMIZE);
		factory.getOptions().setDecorateSchemaName(true);
		// Without the database option the server refuses a rebuild
		assertThrows(SQLException.class, () -> optimize(connection, factory, rows));
		execute(master, "EXEC sp_dboption maintenance_test, 'select into/bulkcopy/pllsort', true");
		factory.setMode(Mode.COMPACT);
		optimize(connection, factory, rows);
		assertThrows(SQLException.class, () -> optimize(connection, factory, pages));
		factory.setMode(Mode.REBUILD);
		for (Table table : new Table[] { rows, pages }) {
			String size = "SELECT data_pages(db_id(), object_id('dbo." + table.getName() + "'))";
			long before = number(connection, size);
			optimize(connection, factory, table);
			long after = number(connection, size);
			assertTrue(after < before, table.getName() + ": " + before + " -> " + after);
			assertEquals(15, number(connection, "SELECT COUNT(*) FROM [" + table.getName() + "]"));
		}
		assertThrows(SQLException.class, () -> optimize(connection, factory, new Table("missing")));
	}

	private static void optimize(Connection connection, SybaseOptimizeTableFactory factory, Table table)
			throws SQLException {
		execute(connection, factory.createSql(table).getFirst().getSqlText());
	}

	private static void followsKeys(Connection connection, Dialect dialect) throws SQLException {
		execute(connection, "CREATE TABLE [Id T] (id INT IDENTITY PRIMARY KEY, v INT)");
		var table = new Table("Id T");
		table.setDialect(dialect);
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setIdentity(true));
		table.getColumns().add(new Column("v").setDataType(DataType.INT));
		for (int id : new int[] { 5, 42 }) {
			table.getRows().add(row -> {
				row.put("id", id);
				row.put("v", 1);
			});
		}
		assertEquals(2, new SybaseBulkInsertExecutor(dialect).execute(connection, table,
				BulkOption.builder().keepIdentity(true).build()));
		assertEquals(Action.FOLLOWS_INSERTED_KEYS, GeneratedKeyCounters
				.synchronize(connection, table, table.getColumns().get("id"), null, false).action());
		execute(connection, "INSERT INTO [Id T] (v) VALUES (2)");
		assertEquals(43, number(connection, "SELECT id FROM [Id T] WHERE v = 2"));
	}

	private static Connection connect(String url) throws Exception {
		SQLException last = null;
		for (int attempt = 0; attempt < 60; attempt++) {
			try {
				return DriverManager.getConnection(url, "sa", "sybase");
			} catch (SQLException e) {
				last = e;
				Thread.sleep(2000);
			}
		}
		throw last;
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
