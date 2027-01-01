/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.sqlserver.metadata.SqlServer2012UserReader;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.User;

class SqlServerUserSqlTest {
	private static String sql(User user, int major, SqlType type) {
		return DialectResolver.getInstance().getDialect("Microsoft SQL Server", major, 0, 0)
				.createSqlFactoryRegistry().createSqlRequired(user, type).getFirst().getSqlText();
	}

	@ParameterizedTest
	@ValueSource(ints = {9, 10, 11, 12, 13, 14, 15, 16, 17})
	void createsAndDropsUsersWithRawIdentifiers(int major) {
		var user = new User("app].名");
		assertEquals("CREATE USER [app]].名] WITHOUT LOGIN", sql(user, major, SqlType.CREATE));
		assertEquals("DROP USER [app]].名]", sql(user, major, SqlType.DROP));
		user.setLoginUserName("login].名").setDefaultSchemaName("sales].名");
		assertEquals("CREATE USER [app]].名] FOR LOGIN [login]].名] WITH DEFAULT_SCHEMA = [sales]].名]",
				sql(user, major, SqlType.CREATE));
	}

	@Test
	void retainsAuthenticationAndMappingThroughXml() throws Exception {
		for (String authentication : List.of("NONE", "INSTANCE")) {
			var user = new User("app").setId("100").setDefaultSchemaName("sales");
			user.getSpecifics().put("type", "SQL_USER");
			user.getSpecifics().put("authentication_type", authentication);
			if (authentication.equals("INSTANCE")) user.setLoginUserName("login");
			var catalog = new Catalog("source"); catalog.getUsers().add(user);
			final Catalog restored = SchemaUtils.readXml(new StringReader(catalog.asXml()));
			assertEquals(sql(user, 17, SqlType.CREATE), sql(restored.getUsers().getFirst(), 17, SqlType.CREATE));
		}
	}

	@Test
	void rejectsAmbiguousOrConflictingAuthenticationRatherThanChangingIt() {
		var user = new User("app").setId("100");
		assertThrows(IllegalArgumentException.class, () -> sql(user, 17, SqlType.CREATE));
		user.getSpecifics().put("type", "SQL_USER");
		assertThrows(IllegalArgumentException.class, () -> sql(user, 17, SqlType.CREATE));
		user.getSpecifics().put("authentication_type", "INSTANCE");
		assertThrows(IllegalArgumentException.class, () -> sql(user, 17, SqlType.CREATE));
		user.setLoginUserName("login");
		assertEquals("CREATE USER [app] FOR LOGIN [login]", sql(user, 17, SqlType.CREATE));
		user.getSpecifics().put("authentication_type", "NONE");
		assertThrows(IllegalArgumentException.class, () -> sql(user, 17, SqlType.CREATE));
		for (String authentication : List.of("DATABASE", "WINDOWS", "EXTERNAL", "unknown")) {
			user.getSpecifics().put("authentication_type", authentication);
			assertThrows(IllegalArgumentException.class, () -> sql(user, 17, SqlType.CREATE));
		}
	}

	@Test
	void protectsBuiltinsAndUnsupportedPrincipalKindsAndOptions() {
		for (String name : List.of("dbo", "guest", "sys", "INFORMATION_SCHEMA"))
			for (var type : List.of(SqlType.CREATE, SqlType.DROP))
				assertThrows(IllegalArgumentException.class, () -> sql(new User(name), 17, type));
		for (String kind : List.of("WINDOWS_USER", "WINDOWS_GROUP", "DATABASE_ROLE", "CERTIFICATE_MAPPED_USER")) {
			var user = new User("app"); user.getSpecifics().put("type", kind);
			for (var type : List.of(SqlType.CREATE, SqlType.DROP))
				assertThrows(IllegalArgumentException.class, () -> sql(user, 17, type));
		}
		for (String name : new String[] {null, "", " ", "a\0b", "x".repeat(129)})
			assertThrows(IllegalArgumentException.class, () -> sql(new User(name), 17, SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> sql(new User("app").setPassword("secret"), 17, SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> sql(new User("app").setAdmin(true), 17, SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> sql(new User("app").setLoginUserName(""), 17, SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> sql(new User("app").setDefaultSchemaName(" "), 17, SqlType.CREATE));
	}

	@Test
	void usesAuthenticationCatalogOnlyFrom2012AndLeaves2000Unchanged() {
		for (int major : new int[] {9, 10, 11, 17}) {
			var dialect = DialectResolver.getInstance().getDialect("Microsoft SQL Server", major, 0, 0);
			assertEquals(major >= 11, dialect.getCatalogReader().getUserReader() instanceof SqlServer2012UserReader);
		}
		var registry = DialectResolver.getInstance().getDialect("Microsoft SQL Server", 8, 0, 0).createSqlFactoryRegistry();
		assertFalse(registry.getSqlFactory(new User("app"), SqlType.CREATE) instanceof SqlServer2005CreateUserFactory);
	}
}
