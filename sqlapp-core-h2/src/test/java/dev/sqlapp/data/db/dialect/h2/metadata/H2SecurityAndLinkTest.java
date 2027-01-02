/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;

/** Roles, users, table privileges and linked tables. H2 folds user and role names to upper case. */
class H2SecurityAndLinkTest {

	@Test
	void recreatesRolesUsersAndPrivilegesOfACatalog() throws Exception {
		Catalog catalog;
		try (var connection = DriverManager.getConnection("jdbc:h2:mem:", "SA", "");
				var statement = connection.createStatement()) {
			for (String sql : List.of("CREATE ROLE \"R 1\"", "COMMENT ON ROLE \"R 1\" IS 'it''s'",
					"CREATE USER U1 PASSWORD 'old' ADMIN", "CREATE USER U2 PASSWORD 'old'", "CREATE SCHEMA \"s 1\"",
					"CREATE TABLE \"s 1\".\"t 1\" (ID INT)", "CREATE TABLE P (ID INT)", "CREATE VIEW \"s 1\".V AS SELECT ID FROM PUBLIC.P", "GRANT SELECT, DELETE ON \"s 1\".\"t 1\" TO \"R 1\"",
					"GRANT \"R 1\" TO U1", "GRANT INSERT ON \"s 1\".\"t 1\" TO U1")) {
				statement.execute(sql);
			}
			catalog = read(connection);
		}
		try (var connection = DriverManager.getConnection("jdbc:h2:mem:h2security", "SA", "");
				var statement = connection.createStatement()) {
			var registry = DialectResolver.getInstance().getDialect(connection).createSqlFactoryRegistry();
			var user = catalog.getUsers().get("U1");
			assertThrows(IllegalArgumentException.class, () -> registry.createSql(user, SqlType.CREATE));
			user.setPassword("it's").setRemarks("first");
			for (var operation : registry.createSql(catalog, SqlType.CREATE)) {
				statement.execute(operation.getSqlText());
			}
			DriverManager.getConnection("jdbc:h2:mem:h2security", "U1", "it's").close();
			var copy = read(connection);
			assertEquals(privileges(catalog), privileges(copy));
			assertNotNull(copy.getSchemas().get("s 1").getViews().get("V"));
			assertEquals(3, copy.getObjectPrivileges().size());
			assertEquals("it's", copy.getRoles().get("R 1").getRemarks());
			assertTrue(copy.getUsers().get("U1").isAdmin());
			assertEquals("first", copy.getUsers().get("U1").getRemarks());
			assertNull(copy.getUsers().get("U2"));
			for (var privilege : copy.getObjectPrivileges()) {
				statement.execute(registry.createSql(privilege, SqlType.REVOKE).getFirst().getSqlText());
			}
			assertTrue(read(connection).getObjectPrivileges().isEmpty());
			statement.execute(registry.createSql(copy.getUsers().get("U1"), SqlType.DROP).getFirst().getSqlText());
			statement.execute(registry.createSql(copy.getRoles().get("R 1"), SqlType.DROP).getFirst().getSqlText());
			assertThrows(IllegalArgumentException.class, () -> registry
					.createSql(copy.getObjectPrivileges().get(0).clone().setGrantable(true), SqlType.GRANT));
		}
	}

	@Test
	void recreatesLinkedTables() throws Exception {
		try (var other = DriverManager.getConnection("jdbc:h2:mem:h2link", "LINKER", "Link5ecret");
				var connection = DriverManager.getConnection("jdbc:h2:mem:h2links", "SA", "");
				var statement = connection.createStatement()) {
			other.createStatement().execute("CREATE SCHEMA S2; CREATE TABLE S2.T(ID INT)");
			other.createStatement().execute("CREATE TABLE \"表\"(ID INT)");
			statement.execute("CREATE LINKED TABLE \"l 1\"('org.h2.Driver', 'jdbc:h2:mem:h2link', 'LINKER',"
					+ " 'Link5ecret', 'S2', 'T') READONLY FETCH_SIZE 10");
			statement.execute("CREATE LINKED TABLE L2('org.h2.Driver', 'jdbc:h2:mem:h2link', 'LINKER',"
					+ " 'Link5ecret', '\"表\"')");
			statement.execute("COMMENT ON TABLE L2 IS 'remote'");
			String xml = read(connection).getSchemas().get("PUBLIC").asXml();
			assertFalse(xml.contains("Link5ecret"), xml);
			Schema schema = SchemaUtils.readXml(new StringReader(xml));
			var dialect = DialectResolver.getInstance().getDialect(connection);
			schema.setDialect(dialect);
			var registry = dialect.createSqlFactoryRegistry();
			assertEquals("\"表\"", schema.getTableLinks().get("L2").getTableName());
			assertThrows(IllegalArgumentException.class,
					() -> registry.createSql(schema.getTableLinks().get("L2"), SqlType.CREATE));
			for (var link : schema.getTableLinks()) {
				link.setPassword("Link5ecret");
				for (SqlType type : List.of(SqlType.DROP, SqlType.CREATE)) {
					for (var operation : registry.createSql(link, type)) {
						statement.execute(operation.getSqlText());
					}
				}
			}
			assertEquals(xml, read(connection).getSchemas().get("PUBLIC").asXml());
			assertThrows(java.sql.SQLException.class, () -> statement.execute("INSERT INTO \"l 1\" VALUES (1)"));
			statement.execute("INSERT INTO L2 VALUES (1)");
		}
	}

	/** Names are in the order in which H2 reports them: every user comes first. */
	@Test
	void createsObjectsThatUseALaterSchemaOrAView() throws Exception {
		Catalog catalog;
		try (var connection = DriverManager.getConnection("jdbc:h2:mem:", "SA", "");
				var statement = connection.createStatement()) {
			for (String sql : List.of("CREATE SCHEMA Z", "CREATE SEQUENCE Z.S", "CREATE DOMAIN Z.D AS INT CHECK (VALUE > 0)",
					"CREATE TABLE Z.T (ID INT PRIMARY KEY)", "CREATE VIEW Z.V2 AS SELECT ID FROM Z.T",
					"CREATE VIEW A1 AS SELECT ID FROM Z.V2", "CREATE VIEW A0 AS SELECT ID FROM A1",
					"CREATE TABLE A (ID Z.D DEFAULT NEXT VALUE FOR Z.S, T_ID INT)")) {
				statement.execute(sql);
			}
			catalog = read(connection);
			catalog.getSchemas().get("PUBLIC").getTables().get("A").getConstraints().addForeignKeyConstraint("FK_A",
					catalog.getSchemas().get("PUBLIC").getTables().get("A").getColumns().get("T_ID"),
					catalog.getSchemas().get("Z").getTables().get("T").getColumns().get("ID"));
		}
		try (var connection = DriverManager.getConnection("jdbc:h2:mem:", "SA", "");
				var statement = connection.createStatement()) {
			var registry = DialectResolver.getInstance().getDialect(connection).createSqlFactoryRegistry();
			for (var operation : registry.createSql(catalog, SqlType.CREATE)) {
				statement.execute(operation.getSqlText());
			}
			statement.execute("INSERT INTO Z.T VALUES (1)");
			statement.execute("INSERT INTO A (T_ID) VALUES (1)");
			assertThrows(java.sql.SQLException.class, () -> statement.execute("INSERT INTO A (T_ID) VALUES (2)"));
			try (var rows = statement.executeQuery("SELECT ID FROM A0")) {
				assertTrue(rows.next());
			}
		}
	}

	private static Catalog read(Connection connection) {
		return DialectResolver.getInstance().getDialect(connection).getCatalogReader().getAllFull(connection)
				.getFirst();
	}

	private static List<String> privileges(Catalog catalog) {
		return catalog.getObjectPrivileges().stream()
				.map(p -> p.getPrivilege() + " " + p.getSchemaName() + "." + p.getObjectName() + " " + p.getGranteeName())
				.sorted().toList();
	}
}
