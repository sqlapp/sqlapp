/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sqlserver;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mssqlserver.MSSQLServerContainer;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerRoles;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.RoleMember;
import dev.sqlapp.data.schemas.SchemaUtils;

/** All membership and permission changes are inside owned disposable databases. */
class SqlServerRoleMembershipDockerTest {
	private static final String PARENT = "parent].role";
	private static final String CHILD = "child.role";
	private static final String USER = "member]日本語";

	@ParameterizedTest
	@ValueSource(strings = {"2017-latest", "2025-latest", "2025-latest-cs"})
	void restoresDirectEdgesAndKeepsTransactionsAndOtherGrants(String version) throws Exception {
		try (var db = new MSSQLServerContainer("mcr.microsoft.com/mssql/server:" + version.replace("-cs", ""))
				.acceptLicense().withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
						new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(1433))))) {
			db.start();
			try (var connection = db.createConnection(""); var statement = connection.createStatement()) {
				statement.execute("CREATE DATABASE SQLAPP_MEMBERSHIPS" + (version.endsWith("-cs") ? " COLLATE Latin1_General_100_CS_AS" : ""));
				statement.execute("USE SQLAPP_MEMBERSHIPS");
				System.out.println("SQL Server memberships: " + connection.getMetaData().getDatabaseProductVersion()
						+ "; JDBC " + connection.getMetaData().getDriverVersion() + "; " + version);
				for (String name : List.of(PARENT, CHILD, "other")) SqlServerRoles.create(connection, name);
				statement.execute("CREATE USER [member]]日本語] WITHOUT LOGIN");
				statement.execute("CREATE USER limited WITHOUT LOGIN");
				statement.execute("CREATE TABLE dbo.kept(id INT)");
				statement.execute("GRANT SELECT ON dbo.kept TO [parent]].role]");
				assertEquals(1, SqlServerRoles.addMember(connection, PARENT, CHILD).size());
				SqlServerRoles.addMember(connection, CHILD, USER);
				SqlServerRoles.addMember(connection, "other", USER);
				statement.execute("EXECUTE AS USER=N'member]日本語'");
				try (var rows = statement.executeQuery("SELECT COUNT(*) FROM dbo.kept")) { assertTrue(rows.next()); }
				finally { statement.execute("REVERT"); }
				final var dialect = DialectResolver.getInstance().getDialect(connection);
				final var reader = dialect.getCatalogReader().getRoleMemberReader();
				final var queries = new ArrayList<String>();
				final var edges = reader.getAll(counting(connection, queries)).stream()
						.filter(value -> List.of(USER, CHILD).contains(value.getGranteeName())).toList();
				assertEquals(1, queries.size(), queries.toString()); assertEquals(3, edges.size());
				final Catalog catalog = new Catalog("SQLAPP_MEMBERSHIPS");
				final var roles = dialect.getCatalogReader().getRoleReader().getAll(connection);
				roles.stream().filter(role -> List.of(PARENT, CHILD, "other").contains(role.getName())).forEach(catalog.getRoles()::add);
				for (var edge : edges) catalog.getRoleMembers().add(edge);
				final Catalog restored = SchemaUtils.readXml(new StringReader(catalog.asXml()));
				reader.setGrantee(USER); assertEquals(2, reader.getAll(connection).size());
				reader.setGrantee(USER + "' OR 1=1 --"); assertTrue(reader.getAll(connection).isEmpty());
				reader.setGrantee(USER);
				connection.setAutoCommit(false);
				SqlServerRoles.removeMember(connection, CHILD, USER);
				connection.rollback(); assertEquals(2, reader.getAll(connection).size());
				connection.rollback(); connection.setAutoCommit(true);
				connection.setAutoCommit(false);
				SqlServerRoles.addMember(connection, PARENT, USER);
				connection.rollback(); assertEquals(2, reader.getAll(connection).size());
				connection.rollback(); connection.setAutoCommit(true);
				statement.execute("GRANT SELECT ON dbo.kept TO [member]]日本語]");
				SqlServerRoles.removeMember(connection, CHILD, USER);
				assertEquals(List.of("other"), reader.getAll(connection).stream().map(RoleMember::getMemberRoleName).toList());
				statement.execute("EXECUTE AS USER=N'member]日本語'");
				try (var rows = statement.executeQuery("SELECT COUNT(*) FROM dbo.kept")) { assertTrue(rows.next()); }
				finally { statement.execute("REVERT"); }
				SqlServerRoles.addMember(connection, CHILD, USER);
				assertThrows(SQLException.class, () -> SqlServerRoles.addMember(connection, CHILD, PARENT)); // cycle
				assertThrows(SQLException.class, () -> SqlServerRoles.addMember(connection, PARENT, PARENT));
				assertThrows(SQLException.class, () -> SqlServerRoles.addMember(connection, PARENT, "missing_user"));
				assertThrows(SQLException.class, () -> SqlServerRoles.removeMember(connection, "missing_role", USER));
				assertThrows(IllegalArgumentException.class, () -> SqlServerRoles.addMember(connection, "public", USER));
				final var wrongDatabase = new RoleMember().setMemberRoleName(PARENT).setGranteeName(USER).setCatalogName("master");
				assertThrows(IllegalArgumentException.class, () -> SqlServerRoles.addMember(connection, wrongDatabase));
				SqlServerRoles.addMember(connection, "db_datareader", USER);
				SqlServerRoles.removeMember(connection, "db_datareader", USER);
				statement.execute("EXECUTE AS USER='limited'");
				try {
					assertThrows(SQLException.class, () -> SqlServerRoles.addMember(connection, PARENT, USER));
					assertThrows(SQLException.class, () -> SqlServerRoles.removeMember(connection, CHILD, USER));
				} finally { statement.execute("REVERT"); }
				statement.execute("GRANT ALTER ON ROLE::[parent]].role] TO limited");
				statement.execute("EXECUTE AS USER='limited'");
				try {
					SqlServerRoles.addMember(connection, PARENT, USER);
					SqlServerRoles.removeMember(connection, PARENT, USER);
					assertThrows(SQLException.class, () -> SqlServerRoles.addMember(connection, "db_datareader", USER));
				} finally { statement.execute("REVERT"); }
				for (var edge : restored.getRoleMembers()) SqlServerRoles.removeMember(connection, edge);
				for (var role : restored.getRoles()) SqlServerRoles.drop(connection, role);
				for (var role : restored.getRoles()) SqlServerRoles.create(connection, role);
				for (var edge : restored.getRoleMembers()) SqlServerRoles.addMember(connection, edge);
				reader.setGrantee(USER); assertEquals(2, reader.getAll(connection).size());
				reader.setGrantee(CHILD); assertEquals(List.of(PARENT), reader.getAll(connection).stream().map(RoleMember::getMemberRoleName).toList());
				if (version.endsWith("-cs")) {
					SqlServerRoles.create(connection, "CaseRole"); SqlServerRoles.create(connection, "caserole");
					SqlServerRoles.addMember(connection, "CaseRole", "caserole");
					reader.setGrantee("caserole"); assertEquals(List.of("CaseRole"), reader.getAll(connection).stream().map(RoleMember::getMemberRoleName).toList());
					reader.setGrantee("CaseRole"); assertTrue(reader.getAll(connection).isEmpty());
					SqlServerRoles.removeMember(connection, "CaseRole", "caserole");
				}
				assertTrue(connection.getAutoCommit()); assertEquals("SQLAPP_MEMBERSHIPS", connection.getCatalog());
			}
		}
	}

	private static Connection counting(Connection connection, List<String> queries) {
		return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, args) -> {
			if (method.getName().equals("prepareStatement") && args[0] instanceof String sql && sql.contains("FROM sys.database_role_members rm")) queries.add(sql);
			try { return method.invoke(connection, args); }
			catch (InvocationTargetException exception) { throw exception.getCause(); }
		});
	}
}
