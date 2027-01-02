/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.clickhouse.DialectHolder;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.RoleMember;

class ClickHouseAccessSqlTest {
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
