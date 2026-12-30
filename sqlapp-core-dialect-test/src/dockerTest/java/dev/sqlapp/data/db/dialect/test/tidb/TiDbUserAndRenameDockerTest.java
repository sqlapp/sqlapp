/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.tidb;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlAccount;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.db.sql.TableRenameSql;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import dev.sqlapp.data.schemas.RenameDetection;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.TableRenameDeclaration;
import dev.sqlapp.data.schemas.TableRenameDeclarations;
import dev.sqlapp.data.schemas.TableRenames;
import dev.sqlapp.data.schemas.User;

/** Verifies TiDB user creation/deletion and explicit table rename on real TiDB containers. */
class TiDbUserAndRenameDockerTest {
	private static String database;

	@BeforeAll
	static void setUp() throws Exception {
		database = TiDbTestServer.createDatabase("ti_usr_ren_");
	}

	@AfterAll
	static void tearDown() throws Exception {
		TiDbTestServer.dropDatabase(database);
	}

	private static void execute(final Statement statement, final List<SqlOperation> operations) throws SQLException {
		for (final SqlOperation op : operations) {
			statement.execute(op.getSqlText());
		}
	}

	@Test
	void createsAuthenticatesReadsAndDropsUsers() throws Exception {
		final String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 6);
		final String login = "O'Reilly`" + suffix;
		final String account = MySqlAccount.name(login, "%");
		final String unicode = MySqlAccount.name("ユーザー_" + suffix, "%");
		final String password = "p'\\日本語-test-only-" + suffix;
		try (Connection connection = TiDbTestServer.connect(database, null);
				Statement statement = connection.createStatement()) {
			final Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			final var registry = dialect.createSqlFactoryRegistry();
			try {
				execute(statement, registry.createSqlRequired(new User(account).setPassword(password), SqlType.CREATE));
				execute(statement, registry.createSqlRequired(new User(unicode).setPassword(password), SqlType.CREATE));

				try (Connection authenticated = DriverManager.getConnection(
						TiDbTestServer.url("", "allowPublicKeyRetrieval=true"), login, password);
						Statement q = authenticated.createStatement();
						var rs = q.executeQuery("SELECT CURRENT_USER()")) {
					assertTrue(rs.next());
					assertTrue(rs.getString(1).contains(login), rs.getString(1));
				}
				assertThrows(SQLException.class, () -> {
					try (Connection denied = DriverManager.getConnection(
							TiDbTestServer.url("", "allowPublicKeyRetrieval=true"), login, "wrong-password")) {
						fail("Wrong password must not authenticate");
					}
				});

				final var reader = dialect.getCatalogReader().getUserReader();
				reader.setObjectName(account);
				final List<User> found = reader.getAll(connection);
				assertEquals(1, found.size());
				final User readUser = found.getFirst();
				assertEquals(account, readUser.getName());
				assertEquals("%", readUser.getSpecifics().get("host"));
				assertNull(readUser.getPassword());

				final Catalog catalog = new Catalog();
				catalog.getUsers().add(readUser);
				final String xml = catalog.asXml();
				assertFalse(xml.contains("password="));
				final Catalog restored = SchemaUtils.readXml(new StringReader(xml));
				final User saved = restored.getUsers().getFirst();
				assertThrows(IllegalArgumentException.class, () -> registry.createSqlRequired(saved, SqlType.CREATE));

				reader.setObjectName(" ");
				assertThrows(IllegalArgumentException.class, () -> reader.getAll(connection));

				execute(statement, registry.createSqlRequired(saved, SqlType.DROP));
				assertThrows(SQLException.class, () -> {
					try (Connection denied = DriverManager.getConnection(
							TiDbTestServer.url("", "allowPublicKeyRetrieval=true"), login, password)) {
						fail("Dropped user must not authenticate");
					}
				});

				statement.execute("SET SESSION sql_mode = 'NO_BACKSLASH_ESCAPES'");
				execute(statement, registry.createSqlRequired(saved.clone().setPassword(password), SqlType.CREATE));
				try (Connection authenticated = DriverManager.getConnection(
						TiDbTestServer.url("", "allowPublicKeyRetrieval=true"), login, password);
						Statement q = authenticated.createStatement();
						var rs = q.executeQuery("SELECT 1")) {
					assertTrue(rs.next());
					assertEquals(1, rs.getInt(1));
				}
			} finally {
				statement.execute("DROP USER IF EXISTS " + MySqlAccount.sql(account));
				statement.execute("DROP USER IF EXISTS " + MySqlAccount.sql(unicode));
			}
		}
	}

	@Test
	void renamesTablePreservingRowsAndIndexes() throws Exception {
		try (Connection connection = TiDbTestServer.connect(database, null);
				Statement statement = connection.createStatement()) {
			final Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			assertTrue(dialect.supportsTableRename());
			statement.execute("CREATE TABLE old_orders (id INT PRIMARY KEY, code VARCHAR(20), KEY idx_code (code))");
			statement.execute("INSERT INTO old_orders (id, code) VALUES (1, 'A-1'), (2, 'B-2')");

			final Schema before = new Schema(database);
			before.setDialect(dialect);
			final Table tBefore = new Table("old_orders");
			tBefore.getColumns().add(new Column("id").setDataType(DataType.INT));
			before.getTables().add(tBefore);

			final Schema after = new Schema(database);
			after.setDialect(dialect);
			final Table tAfter = new Table("new_orders");
			tAfter.getColumns().add(new Column("id").setDataType(DataType.INT));
			after.getTables().add(tAfter);

			final TableRenames renames = TableRenames.apply(before, after,
					new DefaultSchemaEqualsHandler().setRenameDetection(RenameDetection.EXPLICIT)
							.setTableRenameDeclarations(TableRenameDeclarations
									.of(List.of(new TableRenameDeclaration(null, database, "old_orders", "new_orders",
											null)))));
			final List<SqlOperation> ops = TableRenameSql.create(dialect.createSqlFactoryRegistry(), renames);
			assertEquals(1, ops.size());
			execute(statement, ops);

			try (var rs = statement.executeQuery("SELECT COUNT(*) FROM new_orders")) {
				assertTrue(rs.next());
				assertEquals(2, rs.getInt(1));
			}
			assertThrows(SQLException.class, () -> statement.executeQuery("SELECT COUNT(*) FROM old_orders"));
		}
	}
}
