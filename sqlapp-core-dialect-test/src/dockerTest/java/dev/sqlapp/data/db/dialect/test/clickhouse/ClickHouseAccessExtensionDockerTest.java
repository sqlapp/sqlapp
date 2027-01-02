/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.clickhouse.ClickHouseDefaultRoles;
import dev.sqlapp.data.db.dialect.clickhouse.ClickHouseUserHosts;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.RoleMember;
import dev.sqlapp.data.schemas.User;
import dev.sqlapp.data.db.slowquery.SlowQueryReadOptions;
import dev.sqlapp.data.db.slowquery.StatementTextStatus;

class ClickHouseAccessExtensionDockerTest extends ClickHouseDockerTestSupport {
	@Test
	void restoresHostPoliciesAndDefaultDatabaseOnBothVersions() throws Exception {
		for (String url : new String[] { sourceUrl(), peerUrl() }) {
			try (var connection = DriverManager.getConnection(url, "default", ""); var statement = connection.createStatement()) {
				var dialect = DialectResolver.getInstance().getDialect(connection);
				var registry = dialect.createSqlFactoryRegistry();
				String name = "sqlapp_test_host_policy", copy = "sqlapp_test_host_copy";
				var hosts = new ClickHouseUserHosts(List.of("192.0.2.0/24", "2001:db8::/32"),
						List.of("fixture.example"), List.of("^fixture[.]example$"));
				try {
					statement.execute("CREATE DATABASE sqlapp_test_host_database");
					var user = hosts.setOn(new User(name).setPassword("fixture-password").setDefaultSchemaName("sqlapp_test_host_database"));
					statement.execute(registry.createSql(user, SqlType.CREATE).getFirst().getSqlText());
					var reader = dialect.getCatalogReader().getUserReader();
					reader.setObjectName(name);
					var read = reader.getAllFull(connection).getFirst();
					String originalHosts = hostDefinition(statement, name);
					for (String component : List.of("192.0.2.0/24", "2001:db8::/32", "fixture.example", "^fixture[.]example$"))
						assertTrue(originalHosts.contains(component));
					assertEquals("sqlapp_test_host_database", read.getDefaultSchemaName());
					assertNull(read.getPassword());
					// Fresh credentials and an explicit selection of modeled policies, not a full account export.
					var recreated = hosts.setOn(new User(copy).setPassword("fresh-fixture").setDefaultSchemaName(read.getDefaultSchemaName()));
					statement.execute(registry.createSql(recreated, SqlType.CREATE).getFirst().getSqlText());
					reader.setObjectName(copy);
					var reread = reader.getAllFull(connection).getFirst();
					assertEquals(originalHosts, hostDefinition(statement, copy));
					assertEquals(read.getDefaultSchemaName(), reread.getDefaultSchemaName());
					for (var operation : registry.createSql(read, SqlType.ALTER))
						statement.execute(operation.getSqlText());
					new ClickHouseUserHosts(List.of(), List.of(), List.of()).setOn(read);
					for (var operation : registry.createSql(read, SqlType.ALTER))
						statement.execute(operation.getSqlText());
					reader.setObjectName(name);
					assertTrue(hostDefinition(statement, name).startsWith("HOST NONE"));
					hosts.setOn(read);
					for (var operation : registry.createSql(read, SqlType.ALTER))
						statement.execute(operation.getSqlText());
					assertEquals(originalHosts, hostDefinition(statement, name));
				} finally {
					statement.execute("DROP USER IF EXISTS " + name + ", " + copy);
					statement.execute("DROP DATABASE IF EXISTS sqlapp_test_host_database SYNC");
				}
			}
		}
	}

	@Test
	void masksRealNativeQueryTextAndWithholdsInsertBodiesOnBothVersions() throws Exception {
		for (String url : new String[] { sourceUrl(), peerUrl() }) {
			try (var connection = DriverManager.getConnection(url, "default", ""); var statement = connection.createStatement()) {
				var dialect = DialectResolver.getInstance().getDialect(connection);
				String query = "SELECT 'private-marker' AS v, 123 AS n, $tag$heredoc-private$tag$ AS doc, "
						+ "'escape\\'private' AS escaped /* outer /* private */ hidden */ "
						+ "SETTINGS log_queries=1, log_queries_probability=1, param_mask_value=bare_private_marker";
				try (var rows = statement.executeQuery(query)) { assertTrue(rows.next()); }
				try {
					statement.execute("CREATE TABLE default.sqlapp_test_mask (v String) ENGINE = Memory");
					statement.execute("INSERT INTO default.sqlapp_test_mask SETTINGS log_queries=1, log_queries_probability=1 VALUES ('insert-private')");
					statement.execute("SYSTEM FLUSH LOGS");
					String hash;
					try (var hashQuery = connection.prepareStatement("SELECT toString(normalizedQueryHash(?))")) {
						hashQuery.setString(1, query);
						try (var rows = hashQuery.executeQuery()) { assertTrue(rows.next()); hash = rows.getString(1); }
					}
					String insertHash;
					try (var rows = statement.executeQuery("SELECT toString(normalized_query_hash) FROM system.query_log "
							+ "WHERE type='QueryFinish' AND query_kind='Insert' AND has(tables, 'default.sqlapp_test_mask') "
							+ "ORDER BY event_time_microseconds DESC LIMIT 1")) {
						assertTrue(rows.next()); insertHash = rows.getString(1);
					}
					var report = dialect.createSlowQueryReader().read(connection, SlowQueryReadOptions.defaults());
					var entry = report.statements().stream().filter(s -> s.identifier().equals(hash)).findFirst().orElseThrow();
					assertEquals(StatementTextStatus.SHOWN, entry.textStatus());
					for (String secret : List.of("private-marker", "heredoc-private", "private", "123"))
						assertFalse(entry.maskedText().contains(secret));
					var insert = report.statements().stream().filter(s -> s.identifier().equals(insertHash)).findFirst().orElseThrow();
					assertEquals(StatementTextStatus.NOT_MASKABLE, insert.textStatus());
					assertNull(insert.maskedText());
				} finally {
					statement.execute("DROP TABLE IF EXISTS default.sqlapp_test_mask SYNC");
				}
			}
		}
	}
	@Test
	void createsAuthenticatedUsersAndRestoresDefaultRoleModesOnBothVersions() throws Exception {
		for (String url : new String[] { sourceUrl(), peerUrl() }) {
			try (var connection = DriverManager.getConnection(url, "default", ""); var statement = connection.createStatement()) {
				var dialect = DialectResolver.getInstance().getDialect(connection);
				var registry = dialect.createSqlFactoryRegistry();
				String name = "sqlapp_test_auth user", password = "fixture'\\Password1";
				String r1 = "sqlapp_test_role one", r2 = "sqlapp_test_role_two", r3 = "sqlapp_test_role_three";
				try {
					var catalog = new Catalog("ClickHouse");
					for (String role : List.of(r1, r2, r3))
						catalog.getRoles().add(new Role(role));
					catalog.getUsers().add(new User(name).setPassword(password));
					for (String role : List.of(r1, r2))
						catalog.getRoleMembers().add(new RoleMember().setGranteeName(name).setMemberRoleName(role).setDefault(true));
					for (var sql : registry.createSql(catalog, SqlType.CREATE))
						statement.execute(sql.getSqlText());
					assertDefault(url, name, password, r1, true);
					assertDefault(url, name, password, r2, true);
					assertThrows(SQLException.class, () -> {
						try (var restricted = DriverManager.getConnection(url, name, password); var request = restricted.createStatement()) {
							request.execute(registry.createSql(new User("sqlapp_test_forbidden").setPassword("fixture-only"), SqlType.CREATE).getFirst().getSqlText());
						}
					});
					assertThrows(SQLException.class, () -> assertDefault(url, name, "wrong-fixture-password", r1, true));
					for (var selection : List.of(ClickHouseDefaultRoles.none(), ClickHouseDefaultRoles.only(r2),
							ClickHouseDefaultRoles.allExcept(r2), ClickHouseDefaultRoles.all())) {
						var user = selection.setOn(new User(name));
						statement.execute(registry.createSql(user, SqlType.ALTER).getFirst().getSqlText());
						var reader = dialect.getCatalogReader().getUserReader();
						reader.setObjectName(name);
						User read = reader.getAllFull(connection).getFirst();
						assertEquals(selection, ClickHouseDefaultRoles.get(read).orElseThrow());
						assertNull(read.getPassword());
						assertFalse(read.asXml().contains(password));
						for (var operation : registry.createSql(read, SqlType.ALTER))
							statement.execute(operation.getSqlText());
						assertDefault(url, name, password, r2, selection.allGranted() ? !selection.roles().contains(r2) : selection.roles().contains(r2));
					}
					statement.execute(registry.createSql(new RoleMember().setGranteeName(name).setMemberRoleName(r3), SqlType.GRANT).getFirst().getSqlText());
					assertDefault(url, name, password, r3, true); // ALL retains future membership semantics.
				} finally {
					statement.execute("DROP USER IF EXISTS `sqlapp_test_auth user`");
					statement.execute("DROP USER IF EXISTS sqlapp_test_forbidden");
					statement.execute("DROP ROLE IF EXISTS `sqlapp_test_role one`, sqlapp_test_role_two, sqlapp_test_role_three");
				}
			}
		}
	}

	private static String hostDefinition(java.sql.Statement statement, String user) throws SQLException {
		try (var rows = statement.executeQuery("SHOW CREATE USER " + user)) {
			assertTrue(rows.next());
			String definition = rows.getString(1);
			int start = definition.indexOf(" HOST ");
			assertTrue(start > 0);
			return definition.substring(start + 1);
		}
	}

	private static void assertDefault(String url, String user, String password, String role, boolean expected) throws SQLException {
		try (var connection = DriverManager.getConnection(url, user, password); var statement = connection.prepareStatement("SELECT has(currentRoles(), ?)")) {
			statement.setString(1, role);
			try (var rows = statement.executeQuery()) {
				assertTrue(rows.next());
				assertEquals(expected, rows.getBoolean(1));
			}
		}
	}
}
