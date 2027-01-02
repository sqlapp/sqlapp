/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import java.util.List;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.clickhouse.ClickHouseDefaultRoles;
import dev.sqlapp.data.db.dialect.clickhouse.ClickHouseUserHosts;
import dev.sqlapp.data.db.dialect.clickhouse.DialectHolder;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.RoleMember;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.User;

class ClickHouseUserSqlTest {
	@Test
	void altersOnlyExplicitOptionsAndRejectsEmptyRequests() {
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		var user = new User("reader").setDefaultSchemaName("quoted database");
		String sql = registry.createSql(user, SqlType.ALTER).getFirst().getSqlText();
		assertTrue(sql.contains("DEFAULT DATABASE `quoted database`"));
		assertFalse(sql.contains("HOST"));
		assertEquals(1, registry.createSql(user, SqlType.ALTER).size());
		user.setDefaultSchemaName(" ");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(user, SqlType.ALTER));
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(new User("reader"), SqlType.ALTER));
		assertThrows(NullPointerException.class, () -> new ClickHouseUserHosts(null, List.of(), List.of()));
		assertThrows(IllegalArgumentException.class, () -> new ClickHouseUserHosts(List.of(""), List.of(), List.of()));
	}

	@Test
	void preservesAndRendersCompleteHostPolicies() throws Exception {
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		var hosts = new ClickHouseUserHosts(List.of("192.0.2.0/24"), List.of("host'example"), List.of("^test\\.example$"));
		var user = hosts.setOn(new User("reader").setPassword("fixture"));
		User restored = SchemaUtils.readXml(new StringReader(user.asXml()));
		assertEquals(hosts, ClickHouseUserHosts.get(restored).orElseThrow());
		String sql = registry.createSql(user, SqlType.CREATE).getFirst().getSqlText();
		assertTrue(sql.contains("HOST IP '192.0.2.0/24', NAME "));
		assertTrue(sql.contains("REGEXP "));
		user.setPassword(null);
		assertTrue(registry.createSql(user, SqlType.ALTER).getFirst().getSqlText().startsWith("ALTER USER "));
		new ClickHouseUserHosts(List.of(), List.of(), List.of()).setOn(user);
		assertTrue(registry.createSql(user, SqlType.ALTER).getFirst().getSqlText().contains("HOST NONE"));
		user.getSpecifics().put("clickhouse.host", "ANY");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(user, SqlType.ALTER));
		user.getSpecifics().remove("clickhouse.host");
		for (String invalid : List.of("null", "{}", "{\"ip\":[],\"names\":[],\"regexps\":[],\"unknown\":true}")) {
			user.getSpecifics().put(ClickHouseUserHosts.SPECIFICS_KEY, invalid);
			assertThrows(RuntimeException.class, () -> registry.createSql(user, SqlType.ALTER));
		}
	}

	@Test
	void requiresExplicitCredentialsAndNeverExportsThemByDefault() throws Exception {
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		var user = new User("quoted user");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(user, SqlType.CREATE));
		user.setPassword("test'\\password").setDefaultSchemaName("quoted database");
		String sql = registry.createSql(user, SqlType.CREATE).getFirst().getSqlText();
		assertTrue(sql.contains("CREATE USER `quoted user` IDENTIFIED WITH sha256_password BY "));
		assertTrue(sql.contains("DEFAULT ROLE NONE"));
		assertTrue(sql.contains("DEFAULT DATABASE `quoted database`"));
		assertFalse(user.asXml().contains("password="));
		assertNull(((User) SchemaUtils.readXml(new StringReader(user.asXml()))).getPassword());
		user.getSpecifics().put("clickhouse.host", "NONE");
		assertTrue(registry.createSql(user, SqlType.CREATE).getFirst().getSqlText().contains("HOST NONE"));
		user.getSpecifics().put("clickhouse.host", "invalid");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(user, SqlType.CREATE));
		user.getSpecifics().clear();
		user.setAdmin(true);
		assertThrows(UnsupportedOperationException.class, () -> registry.createSql(user, SqlType.CREATE));
		assertTrue(registry.createSql(user, SqlType.DROP).getFirst().getSqlText().startsWith("DROP USER "));
	}

	@Test
	void appliesCompleteSelectionsAndPreservesThemThroughXml() throws Exception {
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		var user = new User("reader");
		for (var selection : List.of(ClickHouseDefaultRoles.none(), ClickHouseDefaultRoles.all(),
				ClickHouseDefaultRoles.only("first role", "second"), ClickHouseDefaultRoles.allExcept("second"))) {
			selection.setOn(user);
			User restored = SchemaUtils.readXml(new StringReader(user.asXml()));
			assertEquals(selection, ClickHouseDefaultRoles.get(restored).orElseThrow());
			assertTrue(registry.createSql(restored, SqlType.ALTER).getFirst().getSqlText().startsWith("SET DEFAULT ROLE "));
		}
		assertThrows(IllegalArgumentException.class, () -> ClickHouseDefaultRoles.only("duplicate", "duplicate"));
		user.getSpecifics().put(ClickHouseDefaultRoles.SPECIFICS_KEY, "{\"roles\":[]}");
		assertThrows(RuntimeException.class, () -> registry.createSql(user, SqlType.ALTER));
		user.getSpecifics().put(ClickHouseDefaultRoles.SPECIFICS_KEY, "{\"allGranted\":false,\"roles\":[],\"typo\":true}");
		assertThrows(RuntimeException.class, () -> registry.createSql(user, SqlType.ALTER));
	}


	@Test
	void catalogGrantsEveryMembershipBeforeSelectingDefaultsOnce() {
		var registry = DialectHolder.defaultDialect.createSqlFactoryRegistry();
		var catalog = new Catalog("ClickHouse");
		catalog.getRoles().add(new Role("r1"));
		catalog.getRoles().add(new Role("r2"));
		catalog.getUsers().add(new User("reader").setPassword("fixture-password"));
		for (String role : List.of("r1", "r2"))
			catalog.getRoleMembers().add(new RoleMember().setGranteeName("reader").setMemberRoleName(role).setDefault(true));
		var sql = registry.createSql(catalog, SqlType.CREATE).stream().map(o -> o.getSqlText()).toList();
		assertEquals(1, sql.stream().filter(s -> s.startsWith("SET DEFAULT ROLE ")).count());
		assertTrue(sql.getLast().contains("`r1`, `r2`"));
		assertTrue(sql.get(sql.size() - 2).startsWith("GRANT "));
		ClickHouseDefaultRoles.allExcept("r2").setOn(catalog.getUsers().getFirst());
		assertTrue(registry.createSql(catalog, SqlType.CREATE).getLast().getSqlText().contains("ALL EXCEPT `r2`"));
	}
}
