/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.mariadb;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mariadb.jdbc.MariaDbDataSource;
import org.testcontainers.mariadb.MariaDBContainer;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mariadb.metadata.MariadbRoleMemberReader;
import dev.sqlapp.data.db.dialect.mariadb.sql.MariadbGrantRoleMemberFactory;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlAccount;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.RoleMember;
import dev.sqlapp.data.schemas.SchemaUtils;

/** Each test owns its local container and changes no external database. */
class MariadbRoleMemberDockerTest {
	private static final String USER = "O'Reilly`member";
	private static final String PARENT = "parent`role";
	private static final String ACCOUNT = "`O'Reilly``member`@`%`";
	private static final String LOCAL_ACCOUNT = "`O'Reilly``member`@`localhost`";

	@ParameterizedTest
	@ValueSource(strings = { "10.0", "10.1", "10.5", "11.4", "11.8", "12.1" })
	void roundTripsDirectEdgesAdminOptionsAndDefaults(final String version) throws Exception {
		try (var db = new MariaDBContainer("mariadb:" + version).withUrlParam("sslMode", "disable")
				.withUrlParam("connectTimeout", "5000").withUrlParam("socketTimeout", "10000")
				.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
						.withPortBindings(new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(3306))))) {
			db.start();
			try (var connection = connect(db, "root", db.getPassword()); var statement = connection.createStatement()) {
				final var dialect = DialectResolver.getInstance().getDialect(connection);
				final var registry = dialect.createSqlFactoryRegistry();
				final boolean defaults = !version.equals("10.0");
				System.out.println("MariaDB membership verification: " + connection.getMetaData().getDatabaseProductVersion()
						+ "; JDBC " + connection.getMetaData().getDriverVersion());
				statement.execute("CREATE ROLE `reader``role`");
				statement.execute("CREATE ROLE other_role");
				statement.execute("CREATE ROLE `parent``role`");
				statement.execute("CREATE USER " + ACCOUNT + " IDENTIFIED BY 'member-test-only'");
				statement.execute("CREATE USER " + LOCAL_ACCOUNT + " IDENTIFIED BY 'member-test-only'");
				statement.execute("CREATE USER outside@'%'");
				statement.execute("GRANT `reader``role` TO " + ACCOUNT + " WITH ADMIN OPTION");
				statement.execute("GRANT other_role TO " + ACCOUNT);
				statement.execute("GRANT `reader``role` TO " + LOCAL_ACCOUNT);
				statement.execute("GRANT `reader``role` TO `parent``role` WITH ADMIN OPTION");
				statement.execute("GRANT other_role TO outside@'%'");
				if (defaults) {
					statement.execute("SET DEFAULT ROLE `reader``role` FOR " + ACCOUNT);
					statement.execute("SET DEFAULT ROLE other_role FOR outside@'%'");
				}
				final var before = read(connection, dialect);
				assertEquals(4, before.size());
				assertEquals(2, before.stream().filter(RoleMember::isAdmin).count());
				assertEquals(defaults ? 1 : 0, before.stream().filter(RoleMember::isDefault).count());
				final var catalog = new Catalog();
				for (final var member : before) catalog.getRoleMembers().add(member);
				final Catalog restored = SchemaUtils.readXml(new StringReader(catalog.asXml()));
				assertEquals(snapshot(before), snapshot(restored.getRoleMembers()));
				final var filter = reader(dialect);
				filter.setGrantee(MySqlAccount.name(USER, "%"));
				assertEquals(2, filter.getAll(connection).size());
				filter.setGrantee(MySqlAccount.name(USER, "localhost"));
				assertEquals(1, filter.getAll(connection).size());
				filter.setGrantee(PARENT);
				assertEquals(1, filter.getAll(connection).size());
				filter.setGrantee("not-present' OR 1=1");
				assertTrue(filter.getAll(connection).isEmpty());
				for (final var member : before)
					execute(statement, registry.createSqlRequired(member, SqlType.REVOKE));
				assertTrue(read(connection, dialect).isEmpty());
				if (defaults) assertEquals("reader`role", defaultRole(connection, USER));
				for (final var member : before)
					execute(statement, registry.createSqlRequired(member, SqlType.GRANT));
				final MariadbGrantRoleMemberFactory factory = registry.getSqlFactory(before.getFirst(), SqlType.GRANT);
				statement.execute("GRANT other_role TO " + ACCOUNT + " WITH ADMIN OPTION");
				if (defaults) {
					execute(statement, factory.createDefaultRoleSql(MySqlAccount.name(USER, "%"), "other_role"));
					execute(statement, factory.createDefaultRoleSql(MySqlAccount.name(USER, "localhost"), "reader`role"));
				}
				assertNotEquals(snapshot(before), snapshot(read(connection, dialect)));
				execute(statement, factory.createRestoreSql(restored.getRoleMembers()));
				assertEquals(snapshot(before), snapshot(read(connection, dialect)));
				final var adminEdge = before.stream().filter(RoleMember::isAdmin).findFirst().orElseThrow();
				execute(statement, factory.createAdminOptionSql(adminEdge, false));
				assertEquals(4, read(connection, dialect).size());
				assertEquals(1, read(connection, dialect).stream().filter(RoleMember::isAdmin).count());
				execute(statement, factory.createAdminOptionSql(adminEdge, true));
				assertEquals(snapshot(before), snapshot(read(connection, dialect)));
				if (defaults) {
					assertEquals("reader`role", defaultRole(connection, USER));
					assertEquals("other_role", defaultRole(connection, "outside"));
					execute(statement, factory.createDefaultRoleSql(MySqlAccount.name(USER, "%"), null));
					assertEquals("", defaultRole(connection, USER));
				} else {
					assertThrows(IllegalArgumentException.class,
							() -> factory.createDefaultRoleSql(MySqlAccount.name(USER, "%"), "reader`role"));
				}
				statement.execute("CREATE USER limited@'%' IDENTIFIED BY 'member-test-only'");
				try (var limited = connect(db, "limited", "member-test-only")) {
					assertThrows(RuntimeException.class, () -> reader(dialect).getAll(limited));
					statement.execute("GRANT SELECT (Host, User, Role, Admin_option) ON mysql.roles_mapping TO limited@'%'");
					statement.execute("GRANT SELECT (Host, User, is_role" + (defaults ? ", default_role" : "")
							+ ") ON mysql.user TO limited@'%'");
					assertEquals(snapshot(read(connection, dialect)), snapshot(read(limited, dialect)));
					try (var deniedGrant = limited.createStatement()) {
						assertThrows(SQLException.class, () -> execute(deniedGrant,
								registry.createSqlRequired(before.getFirst(), SqlType.GRANT)));
					}
				}
			}
		}
	}

	private static String defaultRole(final Connection connection, final String user) throws SQLException {
		try (var query = connection.prepareStatement("SELECT default_role FROM mysql.user WHERE User=? AND Host='%'");) {
			query.setString(1, user);
			try (var rows = query.executeQuery()) { assertTrue(rows.next()); return rows.getString(1); }
		}
	}

	private static void execute(final Statement statement, final List<SqlOperation> sql) throws SQLException {
		for (final var operation : sql) statement.execute(operation.getSqlText());
	}

	private static Connection connect(final MariaDBContainer db, final String user, final String password) throws SQLException {
		final var source = new MariaDbDataSource();
		source.setUrl(db.getJdbcUrl().replace("/" + db.getDatabaseName(), "/"));
		source.setUser(user); source.setPassword(password);
		return source.getConnection();
	}

	private static MariadbRoleMemberReader reader(final Dialect dialect) {
		return (MariadbRoleMemberReader) dialect.getCatalogReader().getRoleMemberReader();
	}

	private static List<RoleMember> read(final Connection connection, final Dialect dialect) {
		return reader(dialect).getAll(connection).stream()
				.filter(m -> m.getGranteeName().equals(MySqlAccount.name(USER, "%"))
						|| m.getGranteeName().equals(MySqlAccount.name(USER, "localhost")) || m.getGranteeName().equals(PARENT)).toList();
	}

	private static List<String> snapshot(final List<RoleMember> members) {
		return members.stream().map(m -> m.getMemberRoleName() + "/" + m.getGranteeName() + "/"
				+ m.isAdmin() + "/" + m.isDefault() + "/" + m.getSpecifics().get("GRANTEE_KIND")).sorted().toList();
	}
}
