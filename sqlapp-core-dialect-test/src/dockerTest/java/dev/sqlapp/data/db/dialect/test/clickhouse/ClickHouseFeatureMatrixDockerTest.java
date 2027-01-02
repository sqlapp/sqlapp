/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.DriverManager;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.RoleMember;
import dev.sqlapp.data.schemas.ColumnPrivilege;
import dev.sqlapp.data.schemas.PrivilegeState;
import dev.sqlapp.data.db.slowquery.SlowQueryReadOptions;
import dev.sqlapp.data.db.slowquery.SlowQueryAggregation;
import dev.sqlapp.data.db.slowquery.SlowQueryException;

/** Every target is owned by the disposable ClickHouse test harness. */
class ClickHouseFeatureMatrixDockerTest extends ClickHouseDockerTestSupport {
	@Test
	void reportsOnlyLoggedInitialCompletionsAndSurfacesMissingPrivileges() throws Exception {
		for (String url : new String[] { sourceUrl(), peerUrl() }) {
			try (var connection = DriverManager.getConnection(url, "default", "");
					var statement = connection.createStatement()) {
				var reader = DialectResolver.getInstance().getDialect(connection).createSlowQueryReader();
				String query = "SELECT sum(number) FROM numbers(100) SETTINGS log_queries=1, log_queries_probability=1";
				for (int i = 0; i < 2; i++)
					try (var rows = statement.executeQuery(query)) {
						assertTrue(rows.next());
					}
				statement.execute("SYSTEM FLUSH LOGS"); // Test fixture only; the reader never flushes.
				String hash;
				try (var rows = statement.executeQuery("SELECT toString(normalizedQueryHash('" + query + "'))")) {
					assertTrue(rows.next());
					hash = rows.getString(1);
				}
				var report = reader.read(connection, SlowQueryReadOptions.defaults());
				assertEquals(SlowQueryAggregation.INTERVAL, report.aggregation());
				assertTrue(report.databaseIdentity().isComplete());
				assertFalse(report.complete());
				var entry = report.statements().stream().filter(s -> s.identifier().equals(hash)).findFirst().orElseThrow();
				assertTrue(entry.executions() >= 2);
				assertNotNull(entry.maskedText());
				assertFalse(entry.maskedText().contains("100"));
				assertNull(entry.totalLogicalReads());
				try {
					statement.execute("CREATE USER sqlapp_test_report IDENTIFIED WITH no_password");
					statement.execute("GRANT SELECT ON system.databases TO sqlapp_test_report");
					try (var restricted = DriverManager.getConnection(url, "sqlapp_test_report", "")) {
						assertThrows(SlowQueryException.class, () -> reader.read(restricted, SlowQueryReadOptions.defaults()));
					}
					statement.execute("CREATE DATABASE sqlapp_test_empty_log");
					try (var empty = DriverManager.getConnection(url.replace("/default", "/sqlapp_test_empty_log"), "default", "")) {
						assertThrows(SlowQueryException.class, () -> reader.read(empty, SlowQueryReadOptions.defaults()));
					}
				} finally {
					statement.execute("DROP USER IF EXISTS sqlapp_test_report");
					statement.execute("DROP DATABASE IF EXISTS sqlapp_test_empty_log SYNC");
				}
			}
		}
	}
	@Test
	void roundTripsExplicitColumnGrantsAndPartialRevokesOnBothVersions() throws Exception {
		for (String url : new String[] { sourceUrl(), peerUrl() }) {
			try (var connection = DriverManager.getConnection(url, "default", "");
					var statement = connection.createStatement()) {
				var dialect = DialectResolver.getInstance().getDialect(connection);
				var registry = dialect.createSqlFactoryRegistry();
				try {
					statement.execute("CREATE DATABASE sqlapp_test_access");
					statement.execute("CREATE TABLE sqlapp_test_access.`t quoted` (`a quoted` UInt64, b UInt64) ENGINE = Memory");
					statement.execute("CREATE ROLE sqlapp_test_grants");
					statement.execute("GRANT SELECT ON sqlapp_test_access.* TO sqlapp_test_grants");
					statement.execute("REVOKE SELECT(b) ON sqlapp_test_access.`t quoted` FROM sqlapp_test_grants");
					var columns = dialect.getCatalogReader().getColumnPrivilegeReader();
					columns.setSchemaName("sqlapp_test_access");
					columns.setTableName("t quoted");
					var revoked = columns.getAllFull(connection).stream()
							.filter(p -> p.getGranteeName().equals("sqlapp_test_grants")).toList();
					assertEquals(1, revoked.size());
					assertEquals(PrivilegeState.Revoke, revoked.getFirst().getState());
					assertTrue(registry.createSql(revoked.getFirst(), SqlType.CREATE).getFirst().getSqlText().startsWith("REVOKE "));
					var objects = dialect.getCatalogReader().getObjectPrivilegeReader();
					objects.setSchemaName("sqlapp_test_access");
					var grants = objects.getAllFull(connection).stream()
							.filter(p -> p.getGranteeName().equals("sqlapp_test_grants")).toList();
					assertEquals(1, grants.size());
					assertNull(grants.getFirst().getObjectName());
					statement.execute("DROP ROLE sqlapp_test_grants");
					statement.execute("CREATE ROLE sqlapp_test_grants");
					statement.execute(registry.createSql(grants.getFirst(), SqlType.CREATE).getFirst().getSqlText());
					statement.execute(registry.createSql(revoked.getFirst(), SqlType.CREATE).getFirst().getSqlText());
					assertEquals(revoked.getFirst().getState(), columns.getAllFull(connection).stream()
							.filter(p -> p.getGranteeName().equals("sqlapp_test_grants")).findFirst().orElseThrow().getState());
					var column = new ColumnPrivilege().setSchemaName("sqlapp_test_access").setObjectName("t quoted")
							.setColumnName("a quoted").setPrivilege("INSERT").setGranteeName("sqlapp_test_grants").setGrantable(true);
					statement.execute(registry.createSql(column, SqlType.GRANT).getFirst().getSqlText());
					statement.execute(registry.createSql(column, SqlType.REVOKE).getFirst().getSqlText());
					if (connection.getMetaData().getDatabaseMajorVersion() >= 25) {
						statement.execute("GRANT INSERT ON sqlapp_test_access.prefix* TO sqlapp_test_grants");
						var all = objects.getAllFull(connection);
						var prefix = all.stream().filter(p -> p.getGranteeName().equals("sqlapp_test_grants")
								&& "1".equals(p.getSpecifics().get("clickhouse.is_wildcard"))).findFirst()
								.orElseThrow(() -> new AssertionError("Prefix metadata: " + all.stream().map(p -> p.getSpecifics()).toList()));
						statement.execute(registry.createSql(prefix, SqlType.CREATE).getFirst().getSqlText());
						statement.execute(registry.createSql(prefix.clone().setState(PrivilegeState.Revoke), SqlType.REVOKE).getFirst().getSqlText());
						statement.execute(registry.createSql(prefix, SqlType.GRANT).getFirst().getSqlText());
						statement.execute("GRANT INSERT ON sqlapp_test_database_prefix*.* TO sqlapp_test_grants");
						objects.setSchemaName("sqlapp_test_database_prefix");
						var databasePrefix = objects.getAllFull(connection).stream()
								.filter(p -> p.getGranteeName().equals("sqlapp_test_grants")).findFirst().orElseThrow();
						assertNull(databasePrefix.getObjectName());
						assertEquals("1", databasePrefix.getSpecifics().get("clickhouse.is_wildcard"));
						statement.execute(registry.createSql(databasePrefix, SqlType.CREATE).getFirst().getSqlText());
					}
				} finally {
					statement.execute("DROP ROLE IF EXISTS sqlapp_test_grants");
					statement.execute("DROP DATABASE IF EXISTS sqlapp_test_access SYNC");
				}
			}
		}
	}
	@Test
	void readsAndRecreatesRolesAndMembershipOnBothVersions() throws Exception {
		for (String url : new String[] { sourceUrl(), peerUrl() }) {
			try (var connection = DriverManager.getConnection(url, "default", "");
					var statement = connection.createStatement()) {
				var dialect = DialectResolver.getInstance().getDialect(connection);
				var registry = dialect.createSqlFactoryRegistry();
				Role role = new Role("sqlapp_test_role quoted");
				Role parent = new Role("sqlapp_test_parent");
				try {
					statement.execute(registry.createSql(role, SqlType.CREATE).getFirst().getSqlText());
					statement.execute(registry.createSql(parent, SqlType.CREATE).getFirst().getSqlText());
					statement.execute("ALTER ROLE `sqlapp_test_role quoted` SETTINGS max_threads = 2");
					var member = new RoleMember().setGranteeName(parent.getName()).setMemberRoleName(role.getName()).setAdmin(true);
					statement.execute(registry.createSql(member, SqlType.GRANT).getFirst().getSqlText());
					var reader = dialect.getCatalogReader().getRoleReader();
					reader.setObjectName(role.getName());
					var restored = reader.getAllFull(connection);
					assertEquals(1, restored.size());
					assertTrue(String.join(" ", restored.getFirst().getDefinition()).contains("max_threads"));
					var memberships = dialect.getCatalogReader().getRoleMemberReader();
					memberships.setGrantee(parent.getName());
					assertTrue(memberships.getAllFull(connection).getFirst().isAdmin());
					statement.execute(registry.createSql(member, SqlType.REVOKE).getFirst().getSqlText());
					statement.execute(registry.createSql(role, SqlType.DROP).getFirst().getSqlText());
					statement.execute(registry.createSql(restored.getFirst(), SqlType.CREATE).getFirst().getSqlText());
					assertEquals(restored.getFirst().getDefinition(), reader.getAllFull(connection).getFirst().getDefinition());
					var users = dialect.getCatalogReader().getUserReader();
					users.setObjectName("default");
					assertEquals("default", users.getAllFull(connection).getFirst().getName());
				} finally {
					statement.execute("DROP ROLE IF EXISTS `sqlapp_test_role quoted`, sqlapp_test_parent");
				}
			}
		}
	}
	@Test
	void readsNodeServerSettingsOnOldestAndNewest() throws Exception {
		for (String url : new String[] { sourceUrl(), peerUrl() }) {
			try (var connection = DriverManager.getConnection(url, "default", "")) {
				var dialect = DialectResolver.getInstance().getDialect(connection);
				var reader = dialect.getCatalogReader().getSettingReader();
				reader.setObjectName("max_connections");
				var settings = reader.getAllFull(connection);
				assertEquals(1, settings.size());
				assertEquals("max_connections", settings.getFirst().getName());
				assertNotNull(settings.getFirst().getValue());
				assertEquals("system.server_settings", settings.getFirst().getSpecifics().get("clickhouse.source"));
			}
		}
	}
}
