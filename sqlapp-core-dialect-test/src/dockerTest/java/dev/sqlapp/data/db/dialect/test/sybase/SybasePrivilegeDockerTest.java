/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sybase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.ColumnPrivilege;
import dev.sqlapp.data.schemas.DbObject;

/** Reads table, column and routine permissions and replays them. Disposable container only. */
class SybasePrivilegeDockerTest {
	private static final String PROTECTS = "SELECT object_name(p.id) + '|' + user_name(p.uid) + '|'"
			+ " + convert(varchar, p.action) + '|' + convert(varchar, p.protecttype) + '|'"
			+ " + isnull(bintostr(p.columns), '-') + '|' + user_name(p.grantor)"
			+ " FROM sysprotects p INNER JOIN sysobjects o ON (p.id = o.id)"
			+ " WHERE o.type IN ('U', 'V', 'P', 'SF') ORDER BY 1";

	@Test
	void replaysPermissions() throws Exception {
		try (var container = new GenericContainer<>("blieusong/ase-server:latest")
				.withCreateContainerCmdModifier(command -> command.withHostName("ase-server")
						.withEntrypoint("/home/sybase/bin/entrypoint.sh").withWorkingDir("/home/sybase"))
				.withExposedPorts(5000)
				.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(4)))) {
			container.start();
			String url = "jdbc:jtds:sybase://" + container.getHost() + ":" + container.getMappedPort(5000) + "/";
			try (var master = connect(url + "master")) {
				execute(master, "CREATE DATABASE rights_test");
				for (String login : new String[] { "u1", "u2" }) {
					execute(master, "EXEC sp_addlogin " + login + ", 'Passw0rd1'");
				}
				execute(master, "CREATE ROLE r1");
			}
			try (var connection = connect(url + "rights_test")) {
				for (String sql : new String[] { "sp_adduser u1", "sp_adduser u2", "sp_addgroup g1" }) {
					execute(connection, "EXEC " + sql);
				}
				create(connection);
				grant(connection);
				replay(connection, DialectResolver.getInstance().getDialect(connection));
			}
		}
	}

	private static void create(Connection connection) throws SQLException {
		for (String sql : new String[] { "CREATE TABLE [my t] (a INT, b INT, c INT, d INT, e INT, f INT, g INT, h INT, [i j] INT)",
				"CREATE TABLE u1.own (a INT, b INT)", "CREATE VIEW v AS SELECT a FROM [my t]",
				"CREATE PROCEDURE p AS SELECT 1",
				"CREATE FUNCTION f1(@x INT) RETURNS INT AS BEGIN RETURN @x END" }) {
			execute(connection, sql);
		}
	}

	private static void grant(Connection connection) throws SQLException {
		for (String sql : new String[] { "GRANT SELECT ON [my t] TO public", "GRANT UPDATE ON [my t] TO public", "GRANT SELECT ON v TO public",
				"REVOKE SELECT ON [my t] FROM u2", "REVOKE UPDATE ON [my t] (c) FROM u1",
				"GRANT REFERENCES ON [my t] (b, [i j]) TO g1", "GRANT REFERENCES ON [my t] (h) TO u2 WITH GRANT OPTION",
				"GRANT ALL ON [my t] TO r1", "GRANT TRUNCATE TABLE ON [my t] TO u1",
				"GRANT SELECT ON u1.own TO u2 WITH GRANT OPTION", "GRANT SELECT ON u1.own TO g1 GRANTED BY u2",
				"GRANT EXECUTE ON p TO public", "GRANT EXECUTE ON f1 TO u1 WITH GRANT OPTION" }) {
			execute(connection, sql);
		}
	}

	private static void replay(Connection connection, Dialect dialect) throws SQLException {
		List<String> expected = rows(connection);
		var catalog = dialect.getCatalogReader();
		var objects = catalog.getObjectPrivilegeReader();
		objects.setObjectName("v");
		assertEquals(1, objects.getAll(connection).size());
		objects.setObjectName(null);
		objects.setSchemaName("u1");
		assertEquals(2, objects.getAll(connection).size());
		objects.setSchemaName(null);
		var columns = catalog.getColumnPrivilegeReader();
		columns.setColumnName("i j");
		assertEquals("g1", columns.getAll(connection).getFirst().getGranteeName());
		columns.setColumnName(null);
		List<DbObject<?>> privileges = new ArrayList<>(objects.getAll(connection));
		List<ColumnPrivilege> columnPrivileges = columns.getAll(connection);
		assertEquals(List.of("b", "c", "h", "i j"),
				columnPrivileges.stream().map(ColumnPrivilege::getColumnName).sorted().toList());
		privileges.addAll(columnPrivileges);
		privileges.addAll(catalog.getRoutinePrivilegeReader().getAll(connection));
		var registry = dialect.createSqlFactoryRegistry();
		for (var privilege : privileges.reversed()) {
			execute(connection, registry.createSqlRequired(privilege, SqlType.REVOKE).getFirst().getSqlText());
		}
		assertTrue(rows(connection).stream().allMatch(row -> row.contains("|2|")), () -> "only exceptions stay");
		for (String sql : new String[] { "VIEW v", "TABLE [my t]", "TABLE u1.own", "PROCEDURE p", "FUNCTION f1" }) {
			execute(connection, "DROP " + sql);
		}
		create(connection);
		assertTrue(rows(connection).isEmpty());
		for (var privilege : privileges) {
			execute(connection, registry.createSqlRequired(privilege, SqlType.GRANT).getFirst().getSqlText());
		}
		assertEquals(expected, rows(connection));
	}

	private static Connection connect(String url) throws SQLException {
		for (int i = 0;; i++) {
			try {
				return DriverManager.getConnection(url, "sa", "sybase");
			} catch (SQLException e) {
				if (i == 60) {
					throw e;
				}
				try {
					Thread.sleep(2000);
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw e;
				}
			}
		}
	}

	private static void execute(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		} catch (SQLException e) {
			throw new SQLException(sql + ": " + e.getMessage(), e);
		}
	}

	private static List<String> rows(Connection connection) throws SQLException {
		List<String> result = new ArrayList<>();
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(PROTECTS)) {
			while (rows.next()) {
				result.add(rows.getString(1));
			}
		}
		return result;
	}
}
