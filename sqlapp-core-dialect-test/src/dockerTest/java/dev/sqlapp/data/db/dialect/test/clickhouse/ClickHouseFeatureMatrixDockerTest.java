/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.DriverManager;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.RoleMember;

/** Every target is owned by the disposable ClickHouse test harness. */
class ClickHouseFeatureMatrixDockerTest extends ClickHouseDockerTestSupport {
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
