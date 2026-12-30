/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.mysql.util.MySqlAccount;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.User;

class TiDbUserSqlTest {
	private final TiDb75 dialect = new TiDb75();

	private List<String> sql(final User user, final SqlType type) {
		return dialect.createSqlFactoryRegistry().createSqlRequired(user, type).stream()
				.map(SqlOperation::getSqlText).toList();
	}

	@Test
	void generatesCreateAndDropUserWithNativePasswordVerifier() {
		final String account = MySqlAccount.name("O'Reilly`User", "%");
		final User user = new User(account).setPassword("123");
		user.getSpecifics().put("host", "%");
		assertEquals(
				List.of("CREATE USER `O'Reilly``User`@`%` IDENTIFIED WITH mysql_native_password AS "
						+ "'*23AE809DDACAF96AF0FD78ED04B6A265E05AA257'"),
				sql(user, SqlType.CREATE));
		assertEquals(List.of("DROP USER `O'Reilly``User`@`%`"), sql(user, SqlType.DROP));
	}

	@Test
	void rejectsMissingPasswordAndUnsupportedAccountProperties() {
		final String account = MySqlAccount.name("app", "%");
		assertThrows(IllegalArgumentException.class, () -> sql(new User("bare_user").setPassword("secret"), SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> sql(new User(account), SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> sql(new User(account).setPassword(""), SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> sql(new User(account).setPassword("bad\0pw"), SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> sql(new User(MySqlAccount.name("a\0b", "%")).setPassword("secret"), SqlType.CREATE));

		final User hostMismatch = new User(account).setPassword("secret");
		hostMismatch.getSpecifics().put("host", "localhost");
		assertThrows(IllegalArgumentException.class, () -> sql(hostMismatch, SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> sql(hostMismatch, SqlType.DROP));

		final User extraSpecific = new User(account).setPassword("secret");
		extraSpecific.getSpecifics().put("plugin", "caching_sha2_password");
		assertThrows(IllegalArgumentException.class, () -> sql(extraSpecific, SqlType.CREATE));

		assertThrows(IllegalArgumentException.class, () -> sql(new User(account).setPassword("secret").setAdmin(true), SqlType.CREATE));
		assertThrows(IllegalArgumentException.class,
				() -> sql(new User(account).setPassword("secret").setLockedAt(LocalDateTime.now()), SqlType.CREATE));
		assertThrows(IllegalArgumentException.class,
				() -> sql(new User(account).setPassword("secret").setExpiredAt(LocalDateTime.now()), SqlType.CREATE));
		assertThrows(IllegalArgumentException.class,
				() -> sql(new User(account).setPassword("secret").setLoginUserName("ext"), SqlType.CREATE));
		assertThrows(IllegalArgumentException.class,
				() -> sql(new User(account).setPassword("secret").setDefaultSchemaName("db"), SqlType.CREATE));
	}
}
