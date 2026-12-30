/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.mysql;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mysql.MySQLContainer;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;
import com.mysql.cj.jdbc.MysqlDataSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlAccount;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlUsers;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.User;

/** All account creation and destructive checks are confined to owned disposable containers. */
class MySqlUserDockerTest {
	private static final String LOGIN = "O'Reilly`user";
	private static final String ACCOUNT = MySqlAccount.name(LOGIN, "%");
	private static final String PASSWORD = "p'\\日本語\uD83D\uDD12\n-test-only";

	@ParameterizedTest
	@ValueSource(strings = {"5.6", "5.7", "8.0", "8.4", "9"})
	void provisionsWithServerDefaultAuthenticationAndReplaysMetadata(final String version) throws Exception {
		try (var db = new MySQLContainer("mysql:" + version)
				.withUrlParam("allowPublicKeyRetrieval", "true").withUrlParam("sslMode", "DISABLED")
				.withUrlParam("characterEncoding", "UTF-8").withUrlParam("connectionCollation", "utf8mb4_unicode_ci")
				.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
						new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(3306))))) {
			db.start();
			try (var connection = connect(db, "root", db.getPassword()); var statement = connection.createStatement()) {
				final var dialect = DialectResolver.getInstance().getDialect(connection);
				final var registry = dialect.createSqlFactoryRegistry();
				System.out.println("MySQL users: " + connection.getMetaData().getDatabaseProductVersion()
						+ "; JDBC " + connection.getMetaData().getDriverVersion());
				final User user = new User(ACCOUNT).setPassword(PASSWORD);
				final User local = new User(MySqlAccount.name(LOGIN, "localhost")).setPassword(PASSWORD);
				MySqlUsers.create(connection, local);
				for (final String mode : List.of("", "ANSI_QUOTES,NO_BACKSLASH_ESCAPES")) {
					statement.execute("SET SESSION sql_mode = '" + mode + "'");
					final var operations = MySqlUsers.create(connection, user);
					assertEquals(1, operations.size());
					assertTrue(operations.getFirst().getSqlText().contains(" IDENTIFIED BY "));
					assertNull(user.getSpecifics().get("mysql_sql_mode"));
					try (var loggedIn = connect(db, LOGIN, PASSWORD); var check = loggedIn.createStatement()) {
						try (var rows = check.executeQuery("SELECT CURRENT_USER()")) {
							assertTrue(rows.next()); assertEquals(LOGIN + "@%", rows.getString(1));
						}
						assertThrows(SQLException.class, () -> MySqlUsers.create(loggedIn, new User("'denied'@'%'").setPassword("test-only")));
						assertThrows(SQLException.class, () -> MySqlUsers.drop(loggedIn, user));
						assertThrows(RuntimeException.class, () -> dialect.getCatalogReader().getUserReader().getAll(loggedIn));
					}
					assertThrows(SQLException.class, () -> { try (var denied = connect(db, LOGIN, "incorrect-test-only")) { } });
					assertThrows(SQLException.class, () -> MySqlUsers.create(connection, user));
					try (var rows = statement.executeQuery("SELECT plugin FROM mysql.user WHERE User = 'O''Reilly`user' AND Host = '%'")) {
						assertTrue(rows.next());
						assertEquals(version.startsWith("5.") ? "mysql_native_password" : "caching_sha2_password", rows.getString(1));
					}
					final var reader = dialect.getCatalogReader().getUserReader(); reader.setObjectName(ACCOUNT);
					final var users = reader.getAll(connection);
					assertEquals(List.of(ACCOUNT), users.stream().map(User::getName).toList());
					assertNull(users.getFirst().getPassword());
					final Catalog catalog = new Catalog(); catalog.getUsers().add(users.getFirst());
					final String xml = catalog.asXml(); assertFalse(xml.contains("password="));
					final User restored = SchemaUtils.<Catalog>readXml(new StringReader(xml)).getUsers().getFirst();
					assertThrows(IllegalArgumentException.class, () -> registry.createSqlRequired(restored, SqlType.CREATE));
					MySqlUsers.drop(connection, restored);
					assertThrows(SQLException.class, () -> MySqlUsers.drop(connection, restored));
					assertTrue(reader.getAll(connection).isEmpty());
					assertThrows(SQLException.class, () -> { try (var denied = connect(db, LOGIN, PASSWORD)) { } });
					reader.setObjectName(local.getName());
					assertEquals(List.of(local.getName()), reader.getAll(connection).stream().map(User::getName).toList());
					MySqlUsers.create(connection, restored.setPassword(PASSWORD));
					MySqlUsers.drop(connection, restored);
					try (var rows = statement.executeQuery("SELECT @@SESSION.sql_mode")) {
						assertTrue(rows.next()); assertEquals(mode, rows.getString(1));
					}
				}
				MySqlUsers.drop(connection, local);
				for (final String account : List.of(MySqlAccount.name("", "%"),
						MySqlAccount.name("ユーザー", "%"), MySqlAccount.name("weird@user", "%"))) {
					MySqlUsers.create(connection, new User(account).setPassword(PASSWORD));
					final var reader = dialect.getCatalogReader().getUserReader(); reader.setObjectName(account);
					assertEquals(List.of(account), reader.getAll(connection).stream().map(User::getName).toList());
					MySqlUsers.drop(connection, new User(account));
				}
				statement.execute("SET NAMES latin1");
				assertThrows(IllegalArgumentException.class, () -> MySqlUsers.create(connection, user));
			}
		}
	}

	private static Connection connect(final MySQLContainer db, final String user, final String password) throws SQLException {
		final var source = new MysqlDataSource();
		source.setURL(db.getJdbcUrl().replace("/" + db.getDatabaseName(), "/"));
		source.setUser(user); source.setPassword(password);
		return source.getConnection();
	}
}
