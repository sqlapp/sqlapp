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
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.SchemaUtils;

/** Lifecycle DDL and permission checks use owned disposable containers only. */
class SqlServerRoleDockerTest {
	@ParameterizedTest
	@ValueSource(strings = {"2017-latest", "2025-latest", "2025-latest-case-sensitive"})
	void recreatesUserDefinedDatabaseRolesAndPreservesCallerTransactions(String version) throws Exception {
		final boolean sensitive = version.endsWith("-case-sensitive");
		try (var db = new MSSQLServerContainer("mcr.microsoft.com/mssql/server:" + version.replace("-case-sensitive", ""))
				.acceptLicense().withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
						new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(1433))))) {
			db.start();
			try (var connection = db.createConnection(""); var statement = connection.createStatement()) {
				statement.execute("CREATE DATABASE SQLAPP_ROLES" + (sensitive ? " COLLATE Latin1_General_100_CS_AS" : ""));
				statement.execute("USE SQLAPP_ROLES");
				System.out.println("SQL Server roles: " + connection.getMetaData().getDatabaseProductVersion()
						+ "; JDBC " + connection.getMetaData().getDriverVersion() + "; case-sensitive=" + sensitive);
				final var dialect = DialectResolver.getInstance().getDialect(connection);
				final var registry = dialect.createSqlFactoryRegistry();
				final String name = "読取].role";
				statement.execute("CREATE USER [owner]]principal] WITHOUT LOGIN");
				statement.execute("CREATE TABLE dbo.kept(id INT)");
				final Role role = new Role(name);
				role.getSpecifics().put("owning_user_name", "owner]principal");
				assertEquals(1, SqlServerRoles.create(connection, role).size());
				assertNull(role.getSpecifics().get("type"));
				assertThrows(SQLException.class, () -> SqlServerRoles.create(connection, role));
				final var queries = new ArrayList<String>();
				final var reader = dialect.getCatalogReader().getRoleReader();
				final var roles = reader.getAll(counting(connection, queries));
				assertEquals(1, queries.size(), queries.toString());
				final var original = roles.stream().filter(value -> name.equals(value.getName())).findFirst().orElseThrow();
				assertEquals("DATABASE_ROLE", original.getSpecifics().get("type"));
				assertEquals("owner]principal", original.getSpecifics().get("owning_user_name"));
				assertEquals("false", original.getSpecifics().get("is_fixed_role"));
				final Catalog catalog = new Catalog("SQLAPP_ROLES"); catalog.getRoles().add(original);
				final Catalog restored = SchemaUtils.readXml(new StringReader(catalog.asXml()));
				final var replay = restored.getRoles().getFirst();
				SqlServerRoles.drop(connection, replay);
				assertThrows(SQLException.class, () -> SqlServerRoles.drop(connection, replay));
				SqlServerRoles.create(connection, replay);
				reader.setObjectName(name);
				assertEquals(List.of(name), reader.getAll(connection).stream().map(Role::getName).toList());
				assertEquals("owner]principal", reader.getAll(connection).getFirst().getSpecifics().get("owning_user_name"));
				reader.setObjectName(name + "' OR 1=1 --"); assertTrue(reader.getAll(connection).isEmpty());
				reader.setObjectName(name);
				statement.execute("CREATE USER member_user WITHOUT LOGIN");
				statement.execute("ALTER ROLE [読取]].role] ADD MEMBER member_user");
				assertThrows(SQLException.class, () -> SqlServerRoles.drop(connection, replay));
				assertEquals(1, reader.getAll(connection).size());
				statement.execute("ALTER ROLE [読取]].role] DROP MEMBER member_user");
				statement.execute("CREATE SCHEMA owned_schema AUTHORIZATION [読取]].role]");
				assertThrows(SQLException.class, () -> SqlServerRoles.drop(connection, replay));
				statement.execute("ALTER AUTHORIZATION ON SCHEMA::owned_schema TO dbo");
				SqlServerRoles.drop(connection, replay);
				SqlServerRoles.create(connection, "owner]role");
				final Role ownedByRole = new Role("nested"); ownedByRole.getSpecifics().put("owning_user_name", "owner]role");
				SqlServerRoles.create(connection, ownedByRole);
				assertThrows(SQLException.class, () -> SqlServerRoles.drop(connection, "owner]role"));
				SqlServerRoles.drop(connection, "nested"); SqlServerRoles.drop(connection, "owner]role");
				statement.execute("CREATE APPLICATION ROLE app_role WITH PASSWORD='Application-Role-Test-Only-492!'" );
				reader.setObjectName("app_role");
				final var application = reader.getAll(connection).getFirst();
				assertEquals("APPLICATION_ROLE", application.getSpecifics().get("type"));
				assertFalse(application.asXml().contains("Application-Role-Test-Only"));
				assertThrows(IllegalArgumentException.class, () -> registry.createSqlRequired(application, SqlType.CREATE));
				assertThrows(IllegalArgumentException.class, () -> registry.createSqlRequired(application, SqlType.DROP));
				assertThrows(IllegalArgumentException.class, () -> SqlServerRoles.drop(connection, "db_owner"));
				assertThrows(IllegalArgumentException.class, () -> SqlServerRoles.drop(connection, "public"));
				final var wrongDatabase = new Role("wrong_database").setCatalogName("master");
				assertThrows(IllegalArgumentException.class, () -> SqlServerRoles.create(connection, wrongDatabase));
				SqlServerRoles.create(connection, new Role("same_database").setCatalogName("sqlapp_roles"));
				SqlServerRoles.drop(connection, "same_database");
				connection.setAutoCommit(false);
				SqlServerRoles.create(connection, "rolled_back");
				connection.rollback();
				reader.setObjectName("rolled_back"); assertTrue(reader.getAll(connection).isEmpty());
				connection.rollback(); connection.setAutoCommit(true);
				SqlServerRoles.create(connection, "restored_after_rollback");
				connection.setAutoCommit(false);
				SqlServerRoles.drop(connection, "restored_after_rollback");
				connection.rollback();
				reader.setObjectName("restored_after_rollback"); assertEquals(1, reader.getAll(connection).size());
				connection.rollback(); connection.setAutoCommit(true);
				statement.execute("CREATE USER limited WITHOUT LOGIN");
				statement.execute("EXECUTE AS USER='limited'");
				try {
					assertThrows(SQLException.class, () -> SqlServerRoles.create(connection, "denied"));
					assertThrows(SQLException.class, () -> SqlServerRoles.drop(connection, "restored_after_rollback"));
				} finally { statement.execute("REVERT"); }
				statement.execute("GRANT CREATE ROLE TO limited");
				statement.execute("EXECUTE AS USER='limited'");
				try {
					SqlServerRoles.create(connection, "limited_owned");
					reader.setObjectName("limited_owned");
					assertEquals("limited", reader.getAll(connection).getFirst().getSpecifics().get("owning_user_name"));
					assertThrows(SQLException.class, () -> SqlServerRoles.create(connection, role));
					SqlServerRoles.drop(connection, "limited_owned");
				} finally { statement.execute("REVERT"); }
				if (sensitive) {
					SqlServerRoles.create(connection, "CaseRole"); SqlServerRoles.create(connection, "caserole");
					for (String value : List.of("CaseRole", "caserole")) {
						reader.setObjectName(value); assertEquals(List.of(value), reader.getAll(connection).stream().map(Role::getName).toList());
						SqlServerRoles.drop(connection, value);
					}
				}
				try (var rows = statement.executeQuery("SELECT COUNT(*) FROM dbo.kept")) { assertTrue(rows.next()); }
				assertTrue(connection.getAutoCommit());
				assertEquals("SQLAPP_ROLES", connection.getCatalog());
			}
		}
	}

	private static Connection counting(Connection connection, List<String> queries) {
		return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, args) -> {
			if (method.getName().equals("prepareStatement") && args[0] instanceof String sql && sql.contains("AS role_name")) queries.add(sql);
			try { return method.invoke(connection, args); }
			catch (InvocationTargetException exception) { throw exception.getCause(); }
		});
	}
}
