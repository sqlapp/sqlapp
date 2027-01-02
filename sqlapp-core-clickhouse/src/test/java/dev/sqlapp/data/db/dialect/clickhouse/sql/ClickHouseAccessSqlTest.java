/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.clickhouse.DialectHolder;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.RoleMember;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.ColumnPrivilege;
import dev.sqlapp.data.schemas.PrivilegeState;

class ClickHouseAccessSqlTest {
	@Test
	void rendersSingleAccessObjectsWithoutInventingDatabaseScopes() {
		var registry = DialectHolder.clickhouse248.createSqlFactoryRegistry();
		for (String action : java.util.List.of("TABLE ENGINE", "NAMED COLLECTION", "CREATE NAMED COLLECTION", "ALTER NAMED COLLECTION",
				"DROP NAMED COLLECTION", "SHOW NAMED COLLECTIONS", "SHOW NAMED COLLECTIONS SECRETS", "NAMED COLLECTION ADMIN")) {
			var privilege = new ObjectPrivilege().setPrivilege(action).setGranteeName("reader").setHierarchy(false).setObjectName("quoted* name");
			assertTrue(registry.createSql(privilege, SqlType.CREATE).getFirst().getSqlText().contains(" ON `quoted* name` TO "));
			privilege.getSpecifics().put("clickhouse.access_object", "conflicting");
			assertThrows(IllegalArgumentException.class, () -> registry.createSql(privilege, SqlType.CREATE));
			privilege.getSpecifics().clear();
			privilege.setObjectName(null);
			assertThrows(IllegalArgumentException.class, () -> registry.createSql(privilege, SqlType.CREATE));
			privilege.getSpecifics().put("clickhouse.table_wildcard", "1");
			assertTrue(registry.createSql(privilege, SqlType.CREATE).getFirst().getSqlText().contains(" ON * TO "));
			privilege.setState(PrivilegeState.Revoke).setGrantable(true);
			assertTrue(registry.createSql(privilege, SqlType.CREATE).getFirst().getSqlText().startsWith("REVOKE GRANT OPTION FOR "));
			privilege.setSchemaName("wrong_database");
			assertThrows(IllegalArgumentException.class, () -> registry.createSql(privilege, SqlType.CREATE));
		}
	}

	@Test
	void prefixGrantsRequire2410AndKeepThePrefixAxis() {
		var privilege = new ObjectPrivilege().setPrivilege("SELECT").setGranteeName("reader")
				.setSchemaName("db").setObjectName("prefix quoted").setHierarchy(false);
		privilege.getSpecifics().put("clickhouse.is_wildcard", "1");
		assertThrows(UnsupportedOperationException.class,
				() -> DialectHolder.clickhouse248.createSqlFactoryRegistry().createSql(privilege, SqlType.CREATE));
		var registry = DialectHolder.clickhouse2410.createSqlFactoryRegistry();
		assertTrue(registry.createSql(privilege, SqlType.CREATE).getFirst().getSqlText().contains("`prefix quoted`*"));
		privilege.setObjectName(null);
		privilege.getSpecifics().put("clickhouse.table_wildcard", "1");
		assertTrue(registry.createSql(privilege, SqlType.CREATE).getFirst().getSqlText().contains("`db`*.*"));
		privilege.getSpecifics().put("clickhouse.table_wildcard", "bad");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(privilege, SqlType.CREATE));
		var column = new ColumnPrivilege().setSchemaName("db").setObjectName("t").setColumnName("c")
				.setPrivilege("SELECT").setGranteeName("reader");
		column.getSpecifics().put("clickhouse.is_wildcard", "1");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(column, SqlType.CREATE));
	}
	@Test
	void privilegesKeepWildcardsRevocationsAndRejectAmbiguousScopes() {
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		var privilege = new ObjectPrivilege().setPrivilege("SELECT").setGranteeName("reader").setHierarchy(false);
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(privilege, SqlType.GRANT));
		privilege.getSpecifics().put("clickhouse.database_wildcard", "1");
		privilege.getSpecifics().put("clickhouse.table_wildcard", "1");
		assertTrue(registry.createSql(privilege, SqlType.CREATE).getFirst().getSqlText().contains(" ON *.* "));
		privilege.setState(PrivilegeState.Revoke).setGrantable(true);
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(privilege, SqlType.GRANT));
		assertTrue(registry.createSql(privilege, SqlType.CREATE).getFirst().getSqlText().startsWith("REVOKE GRANT OPTION FOR SELECT"));
		privilege.setState(PrivilegeState.Deny);
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(privilege, SqlType.CREATE));
		privilege.setState(PrivilegeState.Grant).setPrivilege("SELECT; DROP ROLE reader");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(privilege, SqlType.CREATE));
		var column = new ColumnPrivilege().setSchemaName("db").setObjectName("table").setPrivilege("SELECT").setGranteeName("reader");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(column, SqlType.CREATE));
		column.setColumnName("quoted column");
		assertTrue(registry.createSql(column, SqlType.CREATE).getFirst().getSqlText().contains("`quoted column`"));
	}
	@Test
	void quotesNamesAndRetainsAuthoritativeSettings() {
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		var role = new Role("reader role");
		assertTrue(registry.createSql(role, SqlType.CREATE).getFirst().getSqlText().contains("`reader role`"));
		role.setDefinition("CREATE ROLE `reader role` SETTINGS max_threads = 2");
		assertEquals("CREATE ROLE `reader role` SETTINGS max_threads = 2",
				registry.createSql(role, SqlType.CREATE).getFirst().getSqlText());
		var member = new RoleMember().setGranteeName("parent").setMemberRoleName(role.getName()).setAdmin(true);
		assertTrue(registry.createSql(member, SqlType.GRANT).getFirst().getSqlText().endsWith(" WITH ADMIN OPTION"));
		assertTrue(registry.createSql(member, SqlType.REVOKE).getFirst().getSqlText().startsWith("REVOKE "));
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(member.setDefault(true), SqlType.GRANT));
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(new Role(" "), SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(new RoleMember(), SqlType.GRANT));
	}
}
