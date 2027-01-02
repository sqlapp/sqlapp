/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.firebird.util.FirebirdUsers;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.User;

class Firebird30UserTest {
	private static List<String> sql(int major, User user, SqlType type) {
		return DialectResolver.getInstance().getDialect("Firebird", major, 0).createSqlFactoryRegistry()
				.createSqlRequired(user, type).stream().map(SqlOperation::getSqlText).toList();
	}

	@ParameterizedTest
	@ValueSource(ints = { 3, 4, 5 })
	void createsAndDropsUsers(int major) {
		var user = new User("app \"1").setPassword("it's");
		assertEquals(List.of("CREATE USER \"app \"\"1\" PASSWORD 'it''s'"), sql(major, user, SqlType.CREATE));
		assertEquals(List.of("DROP USER \"app \"\"1\""), sql(major, user, SqlType.DROP));
		user.setAdmin(true).setRemarks("note");
		user.getSpecifics().put(FirebirdUsers.ACTIVE, "false");
		user.getSpecifics().put(FirebirdUsers.LAST_NAME, "Doe");
		user.getSpecifics().put(FirebirdUsers.PLUGINS, "Srp,Legacy_UserManager");
		assertEquals(
				List.of("CREATE USER \"app \"\"1\" PASSWORD 'it''s' LASTNAME 'Doe' INACTIVE USING PLUGIN Srp"
						+ " GRANT ADMIN ROLE", "COMMENT ON USER \"app \"\"1\" USING PLUGIN Srp IS 'note'"),
				sql(major, user, SqlType.CREATE).subList(0, 2));
		assertEquals(4, sql(major, user, SqlType.CREATE).size());
		assertEquals("DROP USER \"app \"\"1\" USING PLUGIN Legacy_UserManager",
				sql(major, user, SqlType.DROP).get(1));
	}

	@Test
	void rejectsIncompleteUsersAndOlderVersions() {
		assertThrows(IllegalArgumentException.class, () -> sql(5, new User("A"), SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> sql(5, new User(), SqlType.DROP));
		var user = new User("A").setPassword("p");
		user.getSpecifics().put(FirebirdUsers.PLUGINS, "Srp; DROP");
		assertThrows(IllegalArgumentException.class, () -> sql(5, user, SqlType.CREATE));
		assertNull(DialectResolver.getInstance().getDialect("Firebird", 2, 5).getCatalogReader().getUserReader());
		assertTrue(DialectResolver.getInstance().getDialect("Firebird", 3, 0).getCatalogReader()
				.getUserReader() != null);
	}
}
