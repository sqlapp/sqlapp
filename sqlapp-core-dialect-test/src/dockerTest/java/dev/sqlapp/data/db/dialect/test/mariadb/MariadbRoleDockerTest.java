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
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.RoleMember;
import dev.sqlapp.data.schemas.SchemaUtils;

/** Role lifecycle tests own their disposable local containers only. */
class MariadbRoleDockerTest {
	private static final List<String> NAMES = List.of("Select", "O'Reilly`Role", "role@host", "日本語", "role\\path");
	private static final String USER = "`O'Reilly``member`@`%`";

	@ParameterizedTest
	@ValueSource(strings = { "10.0", "10.1", "10.5", "11.4", "11.8", "12.1" })
	void recreatesRolesThenRestoresMembershipsAndPrivileges(final String version) throws Exception {
		try (var db = new MariaDBContainer("mariadb:" + version).withUrlParam("sslMode", "disable")
				.withUrlParam("connectTimeout", "5000").withUrlParam("socketTimeout", "10000")
				.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
						.withPortBindings(new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(3306))))) {
			db.start();
			try (var connection = connect(db, "root", db.getPassword()); var statement = connection.createStatement()) {
				final var dialect = DialectResolver.getInstance().getDialect(connection);
				final var registry = dialect.createSqlFactoryRegistry();
				final boolean defaults = !version.equals("10.0");
				System.out.println("MariaDB role verification: " + connection.getMetaData().getDatabaseProductVersion()
						+ "; JDBC " + connection.getMetaData().getDriverVersion());
				for (final String name : NAMES) execute(statement, registry.createSqlRequired(new Role(name), SqlType.CREATE));
				assertEquals(NAMES.size(), members(connection, dialect).size());
				assertTrue(members(connection, dialect).stream().allMatch(RoleMember::isAdmin));
				final var creatorEdges = members(connection, dialect);
				statement.execute("CREATE USER " + USER + " IDENTIFIED BY 'role-test-only'");
				statement.execute("CREATE TABLE test.role_fixture (id INT)");
				execute(statement, registry.createSqlRequired(new RoleMember().setMemberRoleName(NAMES.getFirst())
						.setGranteeName("'O''Reilly`member'@'%'").setAdmin(true), SqlType.GRANT));
				execute(statement, registry.createSqlRequired(new RoleMember().setMemberRoleName(NAMES.getFirst())
						.setGrantee(new Role(NAMES.getLast())), SqlType.GRANT));
				if (defaults) {
					final MariadbGrantRoleMemberFactory grants = registry.getSqlFactory(new RoleMember(), SqlType.GRANT);
					execute(statement, grants.createDefaultRoleSql("'O''Reilly`member'@'%'", NAMES.getFirst()));
				}
				execute(statement, registry.createSqlRequired(new ObjectPrivilege().setSchemaName("test")
						.setObjectName("role_fixture").setPrivilege("SELECT").setGrantee(new Role(NAMES.getFirst())), SqlType.GRANT));
				for (final var edge : creatorEdges) execute(statement, registry.createSqlRequired(edge, SqlType.REVOKE));
				final var roles = roles(connection, dialect);
				assertEquals(NAMES.stream().sorted().toList(), roles.stream().map(Role::getName).sorted().toList());
				final var memberships = members(connection, dialect);
				assertEquals(2, memberships.size());
				final var privileges = privileges(connection, dialect);
				assertEquals(1, privileges.size());
				final var catalog = new Catalog();
				for (final var role : roles) catalog.getRoles().add(role);
				for (final var edge : memberships) catalog.getRoleMembers().add(edge);
				for (final var privilege : privileges) catalog.getObjectPrivileges().add(privilege);
				final Catalog restored = SchemaUtils.readXml(new StringReader(catalog.asXml()));
				assertEquals(catalog.asXml(), restored.asXml());
				final var filter = dialect.getCatalogReader().getRoleReader();
				filter.setObjectName(NAMES.get(1));
				assertEquals(List.of(NAMES.get(1)), filter.getAll(connection).stream().map(Role::getName).toList());
				filter.setObjectName("not-present' OR 1=1");
				assertTrue(filter.getAll(connection).isEmpty());
				assertThrows(SQLException.class,
						() -> execute(statement, registry.createSqlRequired(roles.getFirst(), SqlType.CREATE)));
				for (final var role : restored.getRoles()) execute(statement, registry.createSqlRequired(role, SqlType.DROP));
				assertTrue(roles(connection, dialect).isEmpty());
				assertTrue(members(connection, dialect).isEmpty());
				assertTrue(privileges(connection, dialect).isEmpty());
				assertThrows(SQLException.class,
						() -> execute(statement, registry.createSqlRequired(roles.getFirst(), SqlType.DROP)));
				statement.execute("SET SESSION sql_mode = 'NO_BACKSLASH_ESCAPES'");
				for (final var role : restored.getRoles()) execute(statement, registry.createSqlRequired(role, SqlType.CREATE));
				final var newCreatorEdges = members(connection, dialect);
				assertEquals(NAMES.size(), newCreatorEdges.size());
				final MariadbGrantRoleMemberFactory grants = registry.getSqlFactory(new RoleMember(), SqlType.GRANT);
				execute(statement, grants.createRestoreSql(restored.getRoleMembers()));
				for (final var edge : newCreatorEdges) execute(statement, registry.createSqlRequired(edge, SqlType.REVOKE));
				for (final var privilege : restored.getObjectPrivileges()) execute(statement, registry.createSqlRequired(privilege, SqlType.GRANT));
				assertEquals(roles.stream().map(Role::getName).sorted().toList(), roles(connection, dialect).stream().map(Role::getName).sorted().toList());
				assertEquals(snapshot(memberships), snapshot(members(connection, dialect)));
				assertEquals(privilegeSnapshot(privileges), privilegeSnapshot(privileges(connection, dialect)));
				statement.execute("CREATE USER limited@'%' IDENTIFIED BY 'role-test-only'");
				try (var limited = connect(db, "limited", "role-test-only"); var denied = limited.createStatement()) {
					assertThrows(RuntimeException.class, () -> roles(limited, dialect));
					statement.execute("GRANT SELECT (User, is_role) ON mysql.user TO limited@'%'");
					assertEquals(NAMES.size(), roles(limited, dialect).size());
					assertThrows(SQLException.class,
							() -> execute(denied, registry.createSqlRequired(new Role("denied_role"), SqlType.CREATE)));
					assertThrows(SQLException.class,
							() -> execute(denied, registry.createSqlRequired(roles.getFirst(), SqlType.DROP)));
				}
			}
		}
	}

	private static List<Role> roles(final Connection connection, final Dialect dialect) {
		return dialect.getCatalogReader().getRoleReader().getAll(connection).stream()
				.filter(r -> NAMES.contains(r.getName())).toList();
	}

	private static List<RoleMember> members(final Connection connection, final Dialect dialect) {
		return dialect.getCatalogReader().getRoleMemberReader().getAll(connection).stream()
				.filter(m -> NAMES.contains(m.getMemberRoleName())).toList();
	}

	private static List<ObjectPrivilege> privileges(final Connection connection, final Dialect dialect) {
		final var reader = dialect.getCatalogReader().getObjectPrivilegeReader();
		reader.setSchemaName("test"); reader.setObjectName("role_fixture");
		return reader.getAll(connection);
	}

	private static List<String> snapshot(final List<RoleMember> members) {
		return members.stream().map(m -> m.getMemberRoleName()+"/"+m.getGranteeName()+"/"+m.isAdmin()+"/"
				+m.isDefault()+"/"+m.getSpecifics().get("GRANTEE_KIND")).sorted().toList();
	}

	private static List<String> privilegeSnapshot(final List<ObjectPrivilege> privileges) {
		return privileges.stream().map(p -> p.getSchemaName()+"/"+p.getObjectName()+"/"+p.getGranteeName()+"/"
				+p.getPrivilege()+"/"+p.isGrantable()+"/"+p.isHierarchy()+"/"+p.getSpecifics().get("GRANTEE_KIND")).sorted().toList();
	}

	private static void execute(final Statement statement, final List<SqlOperation> sql) throws SQLException {
		for (final var operation : sql) statement.execute(operation.getSqlText());
	}

	private static Connection connect(final MariaDBContainer db, final String user, final String password) throws SQLException {
		final var source = new MariaDbDataSource();
		source.setUrl(db.getJdbcUrl().replace("/" + db.getDatabaseName(), "/"));
		source.setUser(user); source.setPassword(password); return source.getConnection();
	}
}
