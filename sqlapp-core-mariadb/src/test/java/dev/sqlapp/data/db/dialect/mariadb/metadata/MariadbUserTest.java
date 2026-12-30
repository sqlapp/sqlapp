/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.metadata;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mariadb.DialectHolder;
import dev.sqlapp.data.db.dialect.mariadb.sql.MariadbCreateUserFactory;
import dev.sqlapp.data.db.dialect.mariadb.sql.MariadbDropUserFactory;
import dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlAccount;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.User;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.JdbcQueryHandler;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

class MariadbUserTest {
	private static Dialect dialect(final int major, final int minor, final int patch) {
		return DialectResolver.getInstance().getDialect("MariaDB", major, minor, patch);
	}

	private static User user() {
		return new User(MySqlAccount.name("O'Reilly`User", "10.%")).setPassword("mariadb");
	}

	private static ExResultSet row(final String name, final String host) {
		return new ExResultSet(null) {
			@Override public String getString(final String column) { return "User".equals(column) ? name : host; }
		};
	}

	@Test
	void registersNativeReadersAndFactoriesAcrossVersionsAndNumericVariants() {
		for (final int[] v : new int[][] { {10,0,0}, {10,0,4}, {10,0,5}, {10,1,1}, {10,2,7},
				{10,3,0}, {10,5,0}, {11,4,0}, {11,8,0}, {12,1,0} }) {
			final var resolved = dialect(v[0], v[1], v[2]);
			for (final var d : List.of(resolved, DialectHolder.getDialect(resolved, MySqlTinyInt1Mapping.NUMERIC))) {
				assertInstanceOf(MariadbUserReader.class, d.getCatalogReader().getUserReader());
				final var registry = d.createSqlFactoryRegistry();
				assertEquals(MariadbCreateUserFactory.class, registry.getSqlFactory(user(), SqlType.CREATE).getClass());
				assertEquals(MariadbDropUserFactory.class, registry.getSqlFactory(user(), SqlType.DROP).getClass());
			}
		}
	}

	@Test
	void generatesModeIndependentNativeAuthenticationWithoutMutatingOrExportingCredentials() throws Exception {
		final var u = user();
		final var registry = dialect(11, 8, 0).createSqlFactoryRegistry();
		final String sql = registry.createSqlRequired(u, SqlType.CREATE).getFirst().getSqlText();
		// Published MariaDB PASSWORD('mariadb') interoperability vector.
		assertEquals("CREATE USER `O'Reilly``User`@`10.%` IDENTIFIED VIA mysql_native_password USING '*54958E764CE10E50764C2EECBB71D01F08549980'", sql);
		assertEquals("mariadb", u.getPassword());
		assertFalse(u.asXml().contains("password="));
		final User restored = SchemaUtils.readXml(new StringReader(u.asXml()));
		assertEquals(u.getName(), restored.getName());
		assertNull(restored.getPassword());
		assertThrows(IllegalArgumentException.class, () -> registry.createSqlRequired(restored, SqlType.CREATE));
		assertEquals("DROP USER `O'Reilly``User`@`10.%`", registry.createSqlRequired(restored, SqlType.DROP).getFirst().getSqlText());
		for (final String password : List.of("quote'\\line\n日本語", "  ", "supplementary\uD83D\uDD12")) {
			u.setPassword(password);
			final String generated = registry.createSqlRequired(u, SqlType.CREATE).getFirst().getSqlText();
			assertTrue(generated.matches("(?s).* USING '\\*[0-9A-F]{40}'"));
			assertFalse(generated.contains(password));
		}
	}

	@Test
	void rejectsAmbiguousAccountsMissingPasswordsAndUnsupportedSettingsWithoutEchoingCredentials() {
		final var registry = dialect(12, 1, 0).createSqlFactoryRegistry();
		for (final String name : new String[] {null, "", "reader", "reader@%", "'reader'", "'reader'@'%' trailing", MySqlAccount.name("u\0x", "%")})
			for (final var type : List.of(SqlType.CREATE, SqlType.DROP))
				assertThrows(IllegalArgumentException.class, () -> registry.createSqlRequired(user().setName(name), type));
		for (final String password : new String[] {null, "", "bad\0value", "bad\uD800"}) {
			final var error = assertThrows(IllegalArgumentException.class,
					() -> registry.createSqlRequired(user().setPassword(password), SqlType.CREATE));
			if (password != null && !password.isEmpty()) assertFalse(error.getMessage().contains(password));
		}
		final var conflicting = user(); conflicting.getSpecifics().put("host", "other");
		assertThrows(IllegalArgumentException.class, () -> registry.createSqlRequired(conflicting, SqlType.DROP));
		final var external = user(); external.getSpecifics().put("plugin", "unix_socket");
		for (final var u : List.of(user().setAdmin(true), user().setLockedAt(LocalDateTime.now()),
				user().setExpiredAt(LocalDateTime.now()), user().setLoginUserName("external"), user().setDefaultSchemaName("app"), external))
			assertThrows(IllegalArgumentException.class, () -> registry.createSqlRequired(u, SqlType.CREATE));
	}

	@Test
	void preservesHostQualifiedAnonymousAndQuotedIdentitiesInXml() throws Exception {
		final var reader = new MariadbUserReader(dialect(10, 0, 5));
		for (final String host : List.of("%", "localhost", "10.\\%")) {
			for (final String name : List.of("", "O'Reilly`User", "user@name")) {
				final var u = reader.createUser(row(name, host));
				assertEquals(MySqlAccount.name(name, host), u.getName());
				assertEquals(host, u.getSpecifics().get("host"));
				assertNull(u.getPassword());
				final User restored = SchemaUtils.readXml(new StringReader(u.asXml()));
				assertEquals(u.getName(), restored.getName());
			}
		}
		assertThrows(IllegalArgumentException.class, () -> reader.createUser(row(null, "%")));
		assertThrows(IllegalArgumentException.class, () -> reader.createUser(row("reader", null)));
	}

	@Test
	void readsUsersInOneBatchAndIsolatesTheRoleColumnToItsSupportedVersions() {
		final int[] queries = {0};
		final var reader = new MariadbUserReader(dialect(11, 8, 0)) {
			List<User> read(final ProductVersionInfo version) {
				return super.doGetAll(null, new ParametersContext(), version);
			}
			@Override protected JdbcQueryHandler execute(final Connection c, final SqlNode node, final ParametersContext p,
					final ResultSetNextHandler handler) {
				queries[0]++;
				final String sql = node.eval(p).getSql();
				assertTrue(sql.contains("mysql.user"));
				assertEquals(queries[0] > 1, sql.contains("u.is_role = 'N'"));
				assertFalse(sql.toLowerCase().contains("password"));
				assertFalse(sql.toLowerCase().contains("authentication"));
				assertFalse(sql.contains("SELECT *"));
				try { for (int i=0; i<50; i++) handler.handleResultSetNext(row("User"+i, "%")); }
				catch (final SQLException e) { throw new IllegalStateException(e); }
				return null;
			}
		};
		for (final int patch : List.of(4,5)) {
			final var version = new ProductVersionInfo().setMajorVersion(10).setMinorVersion(0).setRevision(patch);
			assertEquals(50, reader.read(version).size());
		}
		assertEquals(2, queries[0]);
	}
}
