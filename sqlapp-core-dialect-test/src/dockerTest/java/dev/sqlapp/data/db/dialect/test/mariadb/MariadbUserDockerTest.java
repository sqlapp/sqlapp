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
import dev.sqlapp.data.db.dialect.mariadb.sql.MariadbGrantRoleMemberFactory;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlAccount;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.RoleMember;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.User;

/** Credential provisioning and replay use only owned disposable local containers. */
class MariadbUserDockerTest {
	private static final String LOGIN = "O'Reilly`User";
	private static final String ACCOUNT = MySqlAccount.name(LOGIN, "%");
	private static final String LOCAL = MySqlAccount.name(LOGIN, "localhost");
	private static final String PASSWORD = "p'\\日本語\uD83D\uDD12\n-test-only";
	private static final List<String> ACCOUNTS = List.of(ACCOUNT, LOCAL, MySqlAccount.name("weird@user", "%"),
			MySqlAccount.name("ユーザー", "%"), MySqlAccount.name("", "%"));

	@ParameterizedTest
	@ValueSource(strings = { "10.0", "10.1", "10.3", "10.5", "11.4", "11.8", "12.1" })
	void recreatesAccountsWithRuntimeCredentialsAndRestoresTheirGrants(final String version) throws Exception {
		try (var db = new MariaDBContainer("mariadb:" + version).withUrlParam("sslMode", "disable")
				.withUrlParam("connectTimeout", "5000").withUrlParam("socketTimeout", "10000")
				.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
						.withPortBindings(new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(3306))))) {
			db.start();
			try (var connection = connect(db, "root", db.getPassword()); var statement = connection.createStatement()) {
				final var dialect = DialectResolver.getInstance().getDialect(connection);
				final var registry = dialect.createSqlFactoryRegistry();
				final boolean defaults = !version.equals("10.0");
				System.out.println("MariaDB user verification: " + connection.getMetaData().getDatabaseProductVersion()
						+ "; JDBC " + connection.getMetaData().getDriverVersion());
				statement.execute("SET SESSION old_passwords = 1");
				for (final String account : ACCOUNTS) execute(statement, registry.createSqlRequired(
						new User(account).setPassword(MySqlAccount.user(account).isEmpty() ? PASSWORD+"-anonymous" : PASSWORD), SqlType.CREATE));
				try (var authenticated = connect(db, LOGIN, PASSWORD); var query = authenticated.createStatement();
						var rows = query.executeQuery("SELECT 1")) {
					assertTrue(rows.next()); assertEquals(1, rows.getInt(1));
				}
				assertThrows(SQLException.class, () -> { try (var denied = connect(db, LOGIN, "incorrect-test-password")) { } });
				statement.execute("CREATE TABLE test.user_fixture (id INT)");
				execute(statement, registry.createSqlRequired(new Role("account_role"), SqlType.CREATE));
				execute(statement, registry.createSqlRequired(new RoleMember().setMemberRoleName("account_role")
						.setGrantee(new User(ACCOUNT)).setAdmin(true), SqlType.GRANT));
				if (defaults) {
					final MariadbGrantRoleMemberFactory grants = registry.getSqlFactory(new RoleMember(), SqlType.GRANT);
					execute(statement, grants.createDefaultRoleSql(ACCOUNT, "account_role"));
				}
				execute(statement, registry.createSqlRequired(new ObjectPrivilege().setSchemaName("test").setObjectName("user_fixture")
						.setGrantee(new User(ACCOUNT)).setPrivilege("SELECT").setGrantable(true), SqlType.GRANT));
				final var users = users(connection, dialect);
				assertEquals(ACCOUNTS.stream().sorted().toList(), users.stream().map(User::getName).sorted().toList());
				assertTrue(users.stream().allMatch(u -> u.getPassword() == null));
				final var catalog = new Catalog();
				for (final var user : users) catalog.getUsers().add(user);
				for (final var edge : members(connection, dialect)) catalog.getRoleMembers().add(edge);
				for (final var privilege : privileges(connection, dialect)) catalog.getObjectPrivileges().add(privilege);
				final String xml = catalog.asXml();
				assertFalse(xml.contains("password="));
				final Catalog restored = SchemaUtils.readXml(new StringReader(xml));
				assertEquals(xml, restored.asXml());
				final var full = new Catalog();
				dialect.getCatalogReader().getUserReader().loadFull(connection, full);
				assertTrue(full.getUsers().stream().noneMatch(u -> "account_role".equals(u.getName())));
				assertTrue(full.getUsers().stream().anyMatch(u -> ACCOUNT.equals(u.getName())));
				assertTrue(full.getUsers().stream().anyMatch(u -> LOCAL.equals(u.getName())));
				final var filter = dialect.getCatalogReader().getUserReader();
				filter.setObjectName(ACCOUNT);
				assertEquals(List.of(ACCOUNT), filter.getAll(connection).stream().map(User::getName).toList());
				filter.setObjectName(LOGIN);
				assertEquals(2, filter.getAll(connection).size());
				filter.setObjectName(MySqlAccount.name("", "%"));
				assertEquals(1, filter.getAll(connection).size());
				filter.setObjectName("missing' OR 1=1");
				assertTrue(filter.getAll(connection).isEmpty());
				filter.setObjectName(" ");
				assertThrows(IllegalArgumentException.class, () -> filter.getAll(connection));
				final var saved = restored.getUsers().stream().filter(u -> ACCOUNT.equals(u.getName())).findFirst().orElseThrow();
				assertThrows(IllegalArgumentException.class, () -> registry.createSqlRequired(saved, SqlType.CREATE));
				assertThrows(SQLException.class, () -> execute(statement, registry.createSqlRequired(new User(ACCOUNT).setPassword(PASSWORD), SqlType.CREATE)));
				execute(statement, registry.createSqlRequired(saved, SqlType.DROP));
				assertEquals(ACCOUNTS.size()-1, users(connection, dialect).size());
				assertTrue(users(connection, dialect).stream().anyMatch(u -> LOCAL.equals(u.getName())));
				assertTrue(members(connection, dialect).isEmpty());
				assertTrue(privileges(connection, dialect).isEmpty());
				assertThrows(SQLException.class, () -> { try (var denied = connect(db, LOGIN, PASSWORD)) { } });
				assertThrows(SQLException.class, () -> execute(statement, registry.createSqlRequired(saved, SqlType.DROP)));
				statement.execute("SET SESSION sql_mode = 'NO_BACKSLASH_ESCAPES'");
				execute(statement, registry.createSqlRequired(saved.clone().setPassword(PASSWORD), SqlType.CREATE));
				final MariadbGrantRoleMemberFactory grants = registry.getSqlFactory(new RoleMember(), SqlType.GRANT);
				execute(statement, grants.createRestoreSql(restored.getRoleMembers()));
				for (final var privilege : restored.getObjectPrivileges()) execute(statement, registry.createSqlRequired(privilege, SqlType.GRANT));
				assertEquals(ACCOUNTS.stream().sorted().toList(), users(connection, dialect).stream().map(User::getName).sorted().toList());
				assertEquals(memberSnapshot(restored.getRoleMembers()), memberSnapshot(members(connection, dialect)));
				assertEquals(privilegeSnapshot(restored.getObjectPrivileges()), privilegeSnapshot(privileges(connection, dialect)));
				try (var authenticated = connect(db, LOGIN, PASSWORD); var query = authenticated.createStatement();
						var rows = query.executeQuery("SELECT * FROM test.user_fixture")) {
					assertFalse(rows.next());
				}
				execute(statement, registry.createSqlRequired(new User("'limited'@'%'").setPassword("limited-test-only"), SqlType.CREATE));
				try (var limited = connect(db, "limited", "limited-test-only"); var denied = limited.createStatement()) {
					assertThrows(RuntimeException.class, () -> users(limited, dialect));
					statement.execute("GRANT SELECT (User, Host, is_role) ON mysql.user TO limited@'%'");
					assertEquals(ACCOUNTS.size(), users(limited, dialect).size());
					assertThrows(SQLException.class, () -> execute(denied, registry.createSqlRequired(new User("'denied'@'%'").setPassword("denied-test-only"), SqlType.CREATE)));
					assertThrows(SQLException.class, () -> execute(denied, registry.createSqlRequired(saved, SqlType.DROP)));
				}
			}
		}
	}

	private static List<User> users(final Connection connection, final Dialect dialect) {
		return dialect.getCatalogReader().getUserReader().getAll(connection).stream().filter(u -> ACCOUNTS.contains(u.getName())).toList();
	}

	private static List<RoleMember> members(final Connection connection, final Dialect dialect) {
		return dialect.getCatalogReader().getRoleMemberReader().getAll(connection).stream().filter(m -> ACCOUNT.equals(m.getGranteeName())).toList();
	}

	private static List<ObjectPrivilege> privileges(final Connection connection, final Dialect dialect) {
		final var reader = dialect.getCatalogReader().getObjectPrivilegeReader();
		reader.setSchemaName("test"); reader.setObjectName("user_fixture");
		return reader.getAll(connection).stream().filter(p -> ACCOUNT.equals(p.getGranteeName())).toList();
	}

	private static List<String> memberSnapshot(final List<RoleMember> members) {
		return members.stream().map(m -> m.getMemberRoleName()+"/"+m.getGranteeName()+"/"+m.isAdmin()+"/"+m.isDefault()).sorted().toList();
	}

	private static List<String> privilegeSnapshot(final List<ObjectPrivilege> privileges) {
		return privileges.stream().map(p -> p.getSchemaName()+"/"+p.getObjectName()+"/"+p.getGranteeName()+"/"+p.getPrivilege()+"/"+p.isGrantable()).sorted().toList();
	}

	private static void execute(final Statement statement, final List<SqlOperation> sql) throws SQLException {
		for (final var operation : sql) statement.execute(operation.getSqlText());
	}

	private static Connection connect(final MariaDBContainer db, final String user, final String password) throws SQLException {
		final var source = new MariaDbDataSource(); source.setUrl(db.getJdbcUrl().replace("/"+db.getDatabaseName(), "/"));
		source.setUser(user); source.setPassword(password); return source.getConnection();
	}
}
