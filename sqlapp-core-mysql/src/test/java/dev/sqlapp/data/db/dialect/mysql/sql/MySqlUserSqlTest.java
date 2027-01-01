/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlAccount;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.User;

class MySqlUserSqlTest {
	private String sql(final User user, final SqlType type) {
		return DialectResolver.getInstance().getDialect("MySQL", 8, 4, 0)
				.createSqlFactoryRegistry().createSqlRequired(user, type).getFirst().getSqlText();
	}

	@ParameterizedTest
	@CsvSource({"5,6,4", "5,6,5", "5,7,0", "8,0,0", "8,4,0", "9,0,0"})
	void resolvesFactoriesAcrossSupportedVersions(final int major, final int minor, final int revision) {
		final var registry = DialectResolver.getInstance().getDialect("MySQL", major, minor, revision).createSqlFactoryRegistry();
		final User user = new User(MySqlAccount.name("O'Reilly`user", "%")).setPassword("pass'word日本語");
		assertEquals("CREATE USER `O'Reilly``user`@`%` IDENTIFIED BY 'pass''word日本語'",
				registry.createSqlRequired(user, SqlType.CREATE).getFirst().getSqlText());
		assertEquals("DROP USER `O'Reilly``user`@`%`", registry.createSqlRequired(user, SqlType.DROP).getFirst().getSqlText());
	}

	@Test
	void doesNotEnableUnresolvedOlderServers() {
		final var registry = DialectResolver.getInstance().getDialect("MySQL", 5, 6, 3).createSqlFactoryRegistry();
		assertFalse(registry.getSqlFactory(new User("'app'@'%'"), SqlType.CREATE) instanceof MySqlCreateUserFactory);
	}

	@Test
	void resolvesModeSensitivePasswordsOnlyWithExplicitContext() {
		final User user = new User(MySqlAccount.name("slash\\user", "%")).setPassword("a\\'b");
		assertThrows(IllegalArgumentException.class, () -> sql(user, SqlType.CREATE));
		user.getSpecifics().put(MySqlCreateUserFactory.SQL_MODE, "");
		assertEquals("CREATE USER `slash\\user`@`%` IDENTIFIED BY 'a\\\\''b'", sql(user, SqlType.CREATE));
		user.getSpecifics().put(MySqlCreateUserFactory.SQL_MODE, "ANSI_QUOTES, no_backslash_escapes ");
		assertEquals("CREATE USER `slash\\user`@`%` IDENTIFIED BY 'a\\''b'", sql(user, SqlType.CREATE));
		assertEquals("DROP USER `slash\\user`@`%`", sql(user.setPassword(null), SqlType.DROP));
	}

	@Test
	void rejectsInvalidCredentialsAndUnsupportedOptionsWithoutExposingThePassword() throws Exception {
		final String account = MySqlAccount.name("app", "%");
		assertThrows(IllegalArgumentException.class, () -> sql(new User("app").setPassword("secret"), SqlType.CREATE));
		for (final String password : new String[] {null, "", "bad\0pw", "bad\uD800"}) {
			assertThrows(IllegalArgumentException.class, () -> sql(new User(account).setPassword(password), SqlType.CREATE));
		}
		for (final User user : List.of(new User(account).setAdmin(true), new User(account).setLockedAt(LocalDateTime.now()),
				new User(account).setExpiredAt(LocalDateTime.now()), new User(account).setLoginUserName("external"),
				new User(account).setDefaultSchemaName("db"))) {
			user.setPassword("private-test-only");
			assertFalse(assertThrows(IllegalArgumentException.class, () -> sql(user, SqlType.CREATE)).getMessage().contains(user.getPassword()));
		}
		final User user = new User(account).setPassword("private-test-only");
		user.getSpecifics().put("host", "localhost");
		assertThrows(IllegalArgumentException.class, () -> sql(user, SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> sql(user, SqlType.DROP));
		user.getSpecifics().clear(); user.getSpecifics().put("plugin", "mysql_native_password");
		assertThrows(IllegalArgumentException.class, () -> sql(user, SqlType.CREATE));
		assertFalse(user.asXml().contains("private-test-only"));
		assertFalse(user.toString().contains("private-test-only"));
		assertEquals("CREATE USER ``@`%` IDENTIFIED BY 'test'", sql(new User("''@'%'").setPassword("test"), SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> sql(new User(MySqlAccount.name("a\0b", "%")), SqlType.DROP));
		assertThrows(IllegalArgumentException.class,
				() -> sql(new User(MySqlAccount.name("\uD800", "\uDC00")), SqlType.DROP));
	}
}
