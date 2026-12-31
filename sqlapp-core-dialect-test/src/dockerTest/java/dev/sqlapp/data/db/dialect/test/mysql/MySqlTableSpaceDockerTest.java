package dev.sqlapp.data.db.dialect.test.mysql;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mysql.MySQLContainer;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;
import com.mysql.cj.jdbc.MysqlDataSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mysql.MySql8023;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlTableSpaces;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.TableSpace;
import dev.sqlapp.data.schemas.TableSpaceFile;

/** Destructive DDL is confined to newly created disposable local containers. */
class MySqlTableSpaceDockerTest {
	private static MySQLContainer database(String version) {
		return new MySQLContainer("mysql:" + version)
				.withUrlParam("allowPublicKeyRetrieval", "true").withUrlParam("sslMode", "DISABLED")
				.withUrlParam("characterEncoding", "UTF-8").withUrlParam("connectionCollation", "utf8mb4_unicode_ci")
				.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
						new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(3306))));
	}

	private static Connection connect(MySQLContainer db, String user, String password) throws SQLException {
		final var source = new MysqlDataSource();
		source.setURL(db.getJdbcUrl().replace("/" + db.getDatabaseName(), "/")); source.setUser(user); source.setPassword(password);
		return source.getConnection();
	}

	@ParameterizedTest
	@ValueSource(strings = {"5.7", "8.0.11", "8.0", "8.4", "9", "8.4-case1"})
	void readsAndRecreatesGeneralTablespaces(String version) throws Exception {
		try (var db = database(version.replace("-case1", ""))) {
			if (version.endsWith("-case1")) db.withCommand("--lower-case-table-names=1");
			db.start();
			try (var connection = connect(db, "root", db.getPassword()); var statement = connection.createStatement()) {
				System.out.println("MySQL tablespaces: " + connection.getMetaData().getDatabaseProductVersion());
				final var dialect = DialectResolver.getInstance().getDialect(connection);
				final String name = "Ts`表";
				statement.execute("CREATE DATABASE IF NOT EXISTS test");
				statement.execute("USE test");
				final var space = new TableSpace(name);
				space.getTableSpaceFiles().add(new TableSpaceFile("sqlapp'general.ibd", "sqlapp'general.ibd"));
				if (dialect instanceof MySql8023) space.getSpecifics().put("AUTOEXTEND_SIZE", "4194304");
				for (String mode : List.of("", "ANSI_QUOTES,NO_BACKSLASH_ESCAPES")) {
					statement.execute("SET SESSION sql_mode='" + mode + "'");
					MySqlTableSpaces.create(connection, space);
					assertThrows(SQLException.class, () -> MySqlTableSpaces.create(connection, space));
					MySqlTableSpaces.create(connection, "ts`表", "sqlapp_lower.ibd");
					final var queries = new ArrayList<String>();
					final var counted = counting(connection, queries);
					final var reader = dialect.getCatalogReader().getTableSpaceReader();
					final var spaces = reader.getAll(counted);
					assertEquals(1, queries.size(), queries.toString());
					assertEquals(2, spaces.size());
					assertTrue(spaces.stream().noneMatch(value -> "mysql".equals(value.getName())));
					final Catalog catalog = new Catalog(); spaces.forEach(catalog.getTableSpaces()::add);
					final Catalog restored = SchemaUtils.readXml(new StringReader(catalog.asXml()));
					assertEquals(2, restored.getTableSpaces().size());
					final var replay = restored.getTableSpaces().get(name);
					assertNotNull(replay);
					assertEquals("InnoDB", replay.getSpecifics().get("ENGINE"));
					assertEquals("16384", replay.getSpecifics().get("PAGE_SIZE"));
					assertEquals("16384", replay.getSpecifics().get("FILE_BLOCK_SIZE"));
					assertEquals("N", replay.getSpecifics().get("ENCRYPTION"));
					assertEquals(dialect instanceof MySql8023 ? "4194304" : "0", replay.getSpecifics().get("AUTOEXTEND_SIZE"));
					final String nativePath = spaces.stream().filter(value -> name.equals(value.getName())).findFirst()
							.orElseThrow().getTableSpaceFiles().getFirst().getFilePath();
					assertTrue(List.of("sqlapp'general.ibd", "./sqlapp'general.ibd").contains(nativePath));
					assertEquals(nativePath, replay.getTableSpaceFiles().getFirst().getName());
					assertNull(replay.getTableSpaceFiles().getFirst().getFilePath()); // compact Schema XML
					reader.setObjectName(name);
					assertEquals(List.of(name), reader.getAll(connection).stream().map(TableSpace::getName).toList());
					final Catalog filtered = new Catalog(); reader.loadFull(connection, filtered);
					assertEquals(name, reader.getObjectName());
					assertEquals(1, filtered.getTableSpaces().size());
					reader.setObjectName("Ts`表' OR 1=1 --"); assertTrue(reader.getAll(connection).isEmpty());
					reader.setObjectName(name);
					statement.execute("CREATE TABLE member_table(id INT) TABLESPACE `Ts``表` ENGINE=InnoDB");
					final var nonempty = assertThrows(SQLException.class, () -> MySqlTableSpaces.drop(connection, replay));
					// 5.7 reports generic DROP failure; 8.x has a dedicated nonempty-space error.
					assertTrue(List.of(1529, 3120).contains(nonempty.getErrorCode()), nonempty.getMessage());
					statement.execute("DROP TABLE member_table");
					MySqlTableSpaces.drop(connection, replay);
					assertThrows(SQLException.class, () -> MySqlTableSpaces.drop(connection, replay));
					MySqlTableSpaces.create(connection, replay);
					assertEquals(replay.getSpecifics(), reader.getAll(connection).getFirst().getSpecifics());
					MySqlTableSpaces.drop(connection, replay);
					MySqlTableSpaces.drop(connection, "ts`表");
				}
				MySqlTableSpaces.create(connection, "compressed", "sqlapp_compressed.ibd");
				MySqlTableSpaces.drop(connection, "compressed");
				final var compressed = new TableSpace("compressed");
				compressed.getTableSpaceFiles().add(new TableSpaceFile("sqlapp_compressed.ibd", "sqlapp_compressed.ibd"));
				compressed.getSpecifics().put("FILE_BLOCK_SIZE", "8192");
				MySqlTableSpaces.create(connection, compressed);
				final var reader = dialect.getCatalogReader().getTableSpaceReader(); reader.setObjectName("compressed");
				final var read = reader.getAll(connection).getFirst();
				assertEquals("8192", read.getSpecifics().get("FILE_BLOCK_SIZE"));
				MySqlTableSpaces.drop(connection, read); MySqlTableSpaces.create(connection, read); MySqlTableSpaces.drop(connection, read);
				statement.execute("CREATE USER 'limited'@'%' IDENTIFIED BY 'test-only-tablespaces'");
				try (var limited = connect(db, "limited", "test-only-tablespaces")) {
					assertThrows(RuntimeException.class, () -> reader.getAll(limited));
					assertThrows(SQLException.class, () -> MySqlTableSpaces.create(limited, "denied", "denied.ibd"));
				}
				connection.setAutoCommit(false);
				assertThrows(IllegalArgumentException.class, () -> MySqlTableSpaces.create(connection, "denied", "denied.ibd"));
				connection.rollback(); connection.setAutoCommit(true);
				statement.execute("START TRANSACTION");
				assertThrows(IllegalArgumentException.class, () -> MySqlTableSpaces.create(connection, "denied", "denied.ibd"));
				statement.execute("ROLLBACK");
				final var mismatch = new TableSpace("mismatch");
				mismatch.getTableSpaceFiles().add(new TableSpaceFile("mismatch.ibd", "mismatch.ibd"));
				mismatch.getSpecifics().put("PAGE_SIZE", "8192");
				assertThrows(IllegalArgumentException.class, () -> MySqlTableSpaces.create(connection, mismatch));
				statement.execute("SET NAMES latin1");
				assertThrows(IllegalArgumentException.class, () -> MySqlTableSpaces.create(connection, "denied", "denied.ibd"));
			}
		}
	}

	@Test
	void oldServerDoesNotEnableGeneralTablespaces() throws Exception {
		try (var db = database("5.6")) {
			db.start();
			try (var connection = connect(db, "root", db.getPassword())) {
				assertNull(DialectResolver.getInstance().getDialect(connection).getCatalogReader().getTableSpaceReader());
				assertThrows(IllegalArgumentException.class, () -> MySqlTableSpaces.create(connection, "denied", "denied.ibd"));
			}
		}
	}

	@Test
	void preservesEncryptedTablespacesWithAnOwnedTestKeyring() throws Exception {
		try (var db = database("8.0").withCommand("--early-plugin-load=keyring_file.so", "--keyring-file-data=/tmp/sqlapp-ts-keyring")) {
			db.start();
			try (var connection = connect(db, "root", db.getPassword())) {
				final var space = new TableSpace("encrypted");
				space.getTableSpaceFiles().add(new TableSpaceFile("sqlapp_encrypted.ibd", "sqlapp_encrypted.ibd"));
				space.getSpecifics().put("ENCRYPTION", "Y");
				MySqlTableSpaces.create(connection, space);
				final var reader = DialectResolver.getInstance().getDialect(connection).getCatalogReader().getTableSpaceReader();
				reader.setObjectName("encrypted");
				final var read = reader.getAll(connection).getFirst();
				assertEquals("Y", read.getSpecifics().get("ENCRYPTION"));
				final Catalog catalog = new Catalog(); catalog.getTableSpaces().add(read);
				final Catalog restored = SchemaUtils.readXml(new StringReader(catalog.asXml()));
				MySqlTableSpaces.drop(connection, read);
				MySqlTableSpaces.create(connection, restored.getTableSpaces().getFirst());
				assertEquals("Y", reader.getAll(connection).getFirst().getSpecifics().get("ENCRYPTION"));
				MySqlTableSpaces.drop(connection, read);
			}
		}
	}

	private static Connection counting(Connection connection, List<String> queries) {
		return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, args) -> {
			if (method.getName().equals("prepareStatement") && args[0] instanceof String sql && sql.contains("JOIN information_schema.INNODB")) queries.add(sql);
			try { return method.invoke(connection, args); }
			catch (InvocationTargetException exception) { throw exception.getCause(); }
		});
	}
}
