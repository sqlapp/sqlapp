/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.SchemaUtils;

class SqlServerRoleSqlTest {
	private static String sql(Role role, int major, SqlType type) {
		return DialectResolver.getInstance().getDialect("Microsoft SQL Server", major, 0, 0)
				.createSqlFactoryRegistry().createSqlRequired(role, type).getFirst().getSqlText();
	}

	@ParameterizedTest
	@ValueSource(ints = {9, 10, 11, 12, 13, 14, 15, 16, 17})
	void supportsDatabaseRolesFrom2005(int major) {
		final Role role = new Role("読取]; DROP TABLE items;--");
		assertEquals("CREATE ROLE [読取]]; DROP TABLE items;--]", sql(role, major, SqlType.CREATE));
		assertEquals("DROP ROLE [読取]]; DROP TABLE items;--]", sql(role, major, SqlType.DROP));
		role.getSpecifics().put("owning_user_name", "owner].group");
		assertEquals("CREATE ROLE [読取]]; DROP TABLE items;--] AUTHORIZATION [owner]].group]", sql(role, major, SqlType.CREATE));
	}

	@Test
	void leavesSqlServer2000Unsupported() {
		final var registry = DialectResolver.getInstance().getDialect("Microsoft SQL Server", 8, 0, 0).createSqlFactoryRegistry();
		assertFalse(registry.getSqlFactory(new Role("app"), SqlType.CREATE) instanceof SqlServer2005CreateRoleFactory);
		assertFalse(registry.getSqlFactory(new Role("app"), SqlType.DROP) instanceof SqlServer2005DropRoleFactory);
	}

	@Test
	void replaysOwnerThroughXmlWithoutUsingSourcePrincipalIds() throws Exception {
		final Role role = new Role("app").setCatalogName("source").setId("100");
		role.getSpecifics().put("type", "DATABASE_ROLE");
		role.getSpecifics().put("owning_user_name", "owner");
		role.getSpecifics().put("owning_principal_id", "5");
		role.getSpecifics().put("is_fixed_role", "false");
		final Catalog catalog = new Catalog("source"); catalog.getRoles().add(role);
		final Catalog restored = SchemaUtils.readXml(new StringReader(catalog.asXml()));
		assertEquals("CREATE ROLE [app] AUTHORIZATION [owner]", sql(restored.getRoles().getFirst(), 17, SqlType.CREATE));
		assertEquals("DROP ROLE [app]", sql(restored.getRoles().getFirst(), 17, SqlType.DROP));
		role.getSpecifics().remove("owning_user_name");
		assertThrows(IllegalArgumentException.class, () -> sql(role, 17, SqlType.CREATE));
		assertEquals("DROP ROLE [app]", sql(role, 17, SqlType.DROP));
	}

	@Test
	void refusesFixedAndApplicationRolesAndUnclassifiedMetadata() {
		for (String name : List.of("public", "db_owner", "DB_DATAREADER", "db_securityadmin")) {
			for (var type : List.of(SqlType.CREATE, SqlType.DROP))
				assertThrows(IllegalArgumentException.class, () -> sql(new Role(name), 17, type));
		}
		for (String kind : List.of("APPLICATION_ROLE", "A", "SERVER_ROLE", "other")) {
			final var role = new Role("app"); role.getSpecifics().put("type", kind);
			for (var type : List.of(SqlType.CREATE, SqlType.DROP))
				assertThrows(IllegalArgumentException.class, () -> sql(role, 17, type));
		}
		final var unclassified = new Role("app").setId("12");
		assertThrows(IllegalArgumentException.class, () -> sql(unclassified, 17, SqlType.CREATE));
	}

	@Test
	void rejectsInvalidNamesAndOptionsWithoutSilentlyDroppingThem() {
		for (String name : new String[] {null, "", "a\0b", "bad\uD800", "x".repeat(129)}) {
			assertThrows(IllegalArgumentException.class, () -> sql(new Role(name), 17, SqlType.CREATE));
			final Role role = new Role("app"); role.getSpecifics().put("owning_user_name", name == null ? "" : name);
			assertThrows(IllegalArgumentException.class, () -> sql(role, 17, SqlType.CREATE));
		}
		assertEquals("CREATE ROLE [" + "x".repeat(128) + "]", sql(new Role("x".repeat(128)), 17, SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> sql(new Role("app").setGrantable(true), 17, SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> sql(new Role("app").setRemarks("comment"), 17, SqlType.CREATE));
		for (String key : List.of("unknown", "is_fixed_role")) {
			final var role = new Role("app"); role.getSpecifics().put(key, "true");
			assertThrows(IllegalArgumentException.class, () -> sql(role, 17, SqlType.CREATE));
		}
	}
}
