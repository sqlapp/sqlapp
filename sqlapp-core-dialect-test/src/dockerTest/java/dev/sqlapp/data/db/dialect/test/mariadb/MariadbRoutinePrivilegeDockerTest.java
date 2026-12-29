/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.mariadb;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mariadb.jdbc.MariaDbDataSource;
import org.testcontainers.mariadb.MariaDBContainer;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlAccount;
import dev.sqlapp.data.db.metadata.RoutinePrivilegeReader;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.RoutinePrivilege;
import dev.sqlapp.data.schemas.SchemaUtils;

/** Owned local containers only; explicit grants are never written to an external DB. */
class MariadbRoutinePrivilegeDockerTest {
	private static final String USER = "O'Reilly`reader";
	private static final String ROLE = "reader`role";
	private static final String DB = "other`app";
	private static final String NAME = "same`name";
	private static final String ROUTINE = "`other``app`.`same``name`";

	@ParameterizedTest
	@ValueSource(strings = { "10.0", "10.5", "11.4", "11.8", "12.1" })
	void recreatesUserRoleAndGrantOptionPrivileges(final String version) throws Exception {
		try (var db = new MariaDBContainer("mariadb:" + version)
				.withUrlParam("sslMode", "disable") // Owned local containers have no TLS setup.
				.withUrlParam("connectTimeout", "5000").withUrlParam("socketTimeout", "10000")
				.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
						.withPortBindings(new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(3306))))) {
			db.start();
			try (var connection = connect(db, "root", db.getPassword()); var statement = connection.createStatement()) {
				final var dialect = DialectResolver.getInstance().getDialect(connection);
				final var registry = dialect.createSqlFactoryRegistry();
				System.out.println("MariaDB routine privilege verification: " + connection.getMetaData().getDatabaseProductVersion()
						+ "; JDBC " + connection.getMetaData().getDriverVersion());
				statement.execute("CREATE DATABASE `other``app`");
				statement.execute("CREATE PROCEDURE " + ROUTINE + "() SELECT 1");
				statement.execute("CREATE FUNCTION " + ROUTINE + "() RETURNS INT DETERMINISTIC NO SQL RETURN 1");
				statement.execute("CREATE USER `O'Reilly``reader`@`%`");
				statement.execute("CREATE USER `O'Reilly``reader`@`localhost`");
				statement.execute("CREATE ROLE `reader``role`");
				statement.execute("GRANT EXECUTE, ALTER ROUTINE ON PROCEDURE " + ROUTINE
						+ " TO `O'Reilly``reader`@`%` WITH GRANT OPTION");
				statement.execute("GRANT EXECUTE ON FUNCTION " + ROUTINE + " TO `O'Reilly``reader`@`localhost`");
				statement.execute("GRANT GRANT OPTION ON FUNCTION " + ROUTINE + " TO `O'Reilly``reader`@`%`");
				statement.execute("GRANT EXECUTE ON FUNCTION " + ROUTINE + " TO `reader``role` WITH GRANT OPTION");
				if (connection.getMetaData().getDatabaseMajorVersion() >= 11)
					statement.execute("GRANT EXECUTE ON PROCEDURE " + ROUTINE + " TO PUBLIC");
				final var before = read(connection, dialect);
				assertEquals(connection.getMetaData().getDatabaseMajorVersion() >= 11 ? 6 : 5, before.size());
				assertEquals(3, before.stream().filter(RoutinePrivilege::isGrantable).count());
				assertTrue(before.stream().anyMatch(p -> p.getPrivilege().equals("GRANT OPTION")));
				final var catalog = new Catalog();
				for (final var p : before)
					catalog.getRoutinePrivileges().add(p);
				assertEquals(before.size(), catalog.getRoutinePrivileges().size());
				final Catalog restored = SchemaUtils.readXml(new StringReader(catalog.asXml()));
				assertEquals(snapshot(before), snapshot(restored.getRoutinePrivileges()));
				final Map<String, RoutinePrivilege> grantOptions = new LinkedHashMap<>();
				for (final var p : before)
					if (p.isGrantable() || p.getPrivilege().equals("GRANT OPTION"))
						grantOptions.put(p.getSpecificName() + "/" + p.getGranteeName(), p);
				for (final var p : grantOptions.values()) {
					final var grantOption = p.clone().setPrivilege("GRANT OPTION").setGrantable(false);
					statement.execute(registry.createSqlRequired(grantOption, SqlType.REVOKE).getFirst().getSqlText());
				}
				for (final var p : before)
					if (!p.getPrivilege().equals("GRANT OPTION"))
						statement.execute(registry.createSqlRequired(p, SqlType.REVOKE).getFirst().getSqlText());
				assertTrue(read(connection, dialect).isEmpty());
				for (final var p : restored.getRoutinePrivileges())
					statement.execute(registry.createSqlRequired(p, SqlType.GRANT).getFirst().getSqlText());
				assertEquals(snapshot(before), snapshot(read(connection, dialect)));
				// Both the normal and NO_BACKSLASH_ESCAPES modes use identifier-quoted accounts.
				statement.execute("SET SESSION sql_mode = 'NO_BACKSLASH_ESCAPES'");
				for (final var p : before)
					statement.execute(registry.createSqlRequired(p, SqlType.GRANT).getFirst().getSqlText());
				assertEquals(snapshot(before), snapshot(read(connection, dialect)));
				final var reader = reader(dialect);
				reader.setObjectName("not_present");
				assertTrue(reader.getAll(connection).isEmpty());
				statement.execute("CREATE USER limited@'%' IDENTIFIED BY 'routine-test-only'");
				statement.execute("GRANT EXECUTE ON `other``app`.* TO limited@'%'");
				try (var limited = connect(db, "limited", "routine-test-only")) {
					assertThrows(RuntimeException.class, () -> reader(dialect).getAll(limited));
					statement.execute("GRANT SELECT (Host, User, Db, Routine_name, Routine_type, Proc_priv) ON mysql.procs_priv TO limited@'%'");
					statement.execute("GRANT SELECT (Host, User, is_role) ON mysql.user TO limited@'%'");
					assertEquals(snapshot(before), snapshot(read(limited, dialect)));
				}
				if (connection.getMetaData().getDatabaseMajorVersion() >= 11) {
					statement.execute("SET SESSION sql_mode = 'ORACLE'");
					statement.execute("CREATE PACKAGE `other``app`.`pkg` AS PROCEDURE p; END");
					statement.execute("GRANT EXECUTE ON PACKAGE `other``app`.`pkg` TO `O'Reilly``reader`@`%`");
					final var unsupported = assertThrows(IllegalArgumentException.class,
							() -> reader(dialect).getAll(connection));
					assertTrue(unsupported.getMessage().contains("PACKAGE"), unsupported.getMessage());
				}
			}
		}
	}

	private static Connection connect(final MariaDBContainer db, final String user, final String password) throws SQLException {
		final var source = new MariaDbDataSource();
		source.setUrl(db.getJdbcUrl().replace("/" + db.getDatabaseName(), "/"));
		source.setUser(user);
		source.setPassword(password);
		return source.getConnection();
	}

	private static RoutinePrivilegeReader reader(final Dialect dialect) {
		return dialect.getCatalogReader().getRoutinePrivilegeReader();
	}

	private static List<RoutinePrivilege> read(final Connection connection, final Dialect dialect) {
		return reader(dialect).getAll(connection).stream()
				.filter(p -> DB.equals(p.getSchemaName()) && NAME.equals(p.getObjectName()))
				.filter(p -> p.getGranteeName().equals(MySqlAccount.name(USER, "%"))
						|| p.getGranteeName().equals(MySqlAccount.name(USER, "localhost")) || p.getGranteeName().equals(ROLE)
						|| p.getGranteeName().equals("PUBLIC")).toList();
	}

	private static List<String> snapshot(final List<RoutinePrivilege> privileges) {
		return privileges.stream().map(p -> p.getSchemaName() + "/" + p.getSpecificName() + "/"
				+ p.getGranteeName() + "/" + p.getPrivilege() + "/" + p.isGrantable() + "/"
				+ p.getSpecifics().get("GRANTEE_KIND")).sorted().toList();
	}
}
