/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.metadata;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mariadb.DialectHolder;
import dev.sqlapp.data.db.dialect.mariadb.Mariadb10_05;
import dev.sqlapp.data.db.dialect.mariadb.Mariadb10_11;
import dev.sqlapp.data.db.dialect.mariadb.sql.MariadbGrantRoleMemberFactory;
import dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.RoleMember;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.JdbcQueryHandler;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

class MariadbRoleMemberTest {
	private static Dialect dialect(final int major, final int minor, final Integer patch) {
		return DialectResolver.getInstance().getDialect("MariaDB", major, minor, patch);
	}

	private static MariadbGrantRoleMemberFactory factory(final Dialect dialect) {
		return dialect.createSqlFactoryRegistry().getSqlFactory(member("r", false, false), SqlType.GRANT);
	}

	private static RoleMember member(final String role, final boolean admin, final boolean defaultRole) {
		return new RoleMember().setMemberRoleName(role).setGranteeName("'O''Reilly`reader'@'localhost'")
				.setAdmin(admin).setDefault(defaultRole);
	}

	private static List<String> sql(final List<SqlOperation> operations) {
		return operations.stream().map(SqlOperation::getSqlText).toList();
	}

	private static ExResultSet row(final String role, final String user, final String host,
			final String kind, final String admin, final String defaultRole) {
		final Map<String, String> values = new HashMap<>();
		values.put("Role", role); values.put("User", user); values.put("Host", host);
		values.put("is_role", kind); values.put("Admin_option", admin); values.put("IS_DEFAULT", defaultRole);
		return new ExResultSet(null) {
			@Override public String getString(final String name) { return values.get(name); }
		};
	}

	@Test
	void versionBoundariesAndNumericVariantsRetainCapabilities() {
		for (final int[] v : new int[][] { { 10, 0, 5 }, { 10, 1, 0 }, { 10, 1, 1 }, { 10, 2, 0 },
				{ 10, 2, 7 }, { 10, 3, 0 }, { 10, 5, 0 }, { 11, 4, 0 }, { 11, 8, 0 }, { 12, 1, 0 } }) {
			final var d = dialect(v[0], v[1], v[2]);
			assertInstanceOf(MariadbRoleMemberReader.class, d.getCatalogReader().getRoleMemberReader());
			assertInstanceOf(MariadbGrantRoleMemberFactory.class, factory(d));
		}
		assertNull(dialect(10, 0, 4).getCatalogReader().getRoleMemberReader());
		assertThrows(UnsupportedOperationException.class, () -> dialect(10, 0, 4).createSqlFactoryRegistry()
				.createSqlRequired(member("r", false, false), SqlType.GRANT));
		assertEquals(Mariadb10_05.class, dialect(10, 1, 0).getClass());
		assertEquals(Mariadb10_05.class, dialect(10, 1, null).getClass());
		assertEquals(Mariadb10_11.class, dialect(10, 1, 1).getClass());
		for (final var d : List.of(dialect(10, 0, 5), dialect(10, 1, 0), dialect(10, 1, null))) {
			assertThrows(IllegalArgumentException.class, () -> factory(d).createDefaultRoleSql("'u'@'%'", "r"));
			assertThrows(IllegalArgumentException.class, () -> factory(d).createSql(member("r", false, true)));
			assertTrue(sql(factory(d).createRestoreSql(List.of(member("r", false, false)))).stream()
					.noneMatch(s -> s.contains("SET DEFAULT ROLE")));
		}
		final var numeric = DialectHolder.getDialect(dialect(10, 1, 1), MySqlTinyInt1Mapping.NUMERIC);
		assertEquals(Mariadb10_11.class, numeric.getClass());
		assertEquals(List.of("SET DEFAULT ROLE `r` FOR `u`@`%`"), sql(factory(numeric).createDefaultRoleSql("'u'@'%'", "r")));
	}

	@Test
	void additiveMembershipAndExplicitOptionChangesUseNativeSyntax() {
		final var d = dialect(11, 8, 0);
		final var factory = factory(d);
		final var member = member("read`role", true, false);
		assertEquals(List.of("GRANT `read``role` TO `O'Reilly``reader`@`localhost` WITH ADMIN OPTION"), sql(factory.createSql(member)));
		assertEquals(List.of("REVOKE ADMIN OPTION FOR `read``role` FROM `O'Reilly``reader`@`localhost`"),
				sql(factory.createAdminOptionSql(member, false)));
		assertEquals(List.of("SET DEFAULT ROLE NONE FOR `O'Reilly``reader`@`localhost`"),
				sql(factory.createDefaultRoleSql(member.getGranteeName(), null)));
		final MariadbGrantRoleMemberFactory revoke = d.createSqlFactoryRegistry().getSqlFactory(member, SqlType.REVOKE);
		assertEquals(List.of("REVOKE `read``role` FROM `O'Reilly``reader`@`localhost`"), sql(revoke.createSql(member)));
		member.setDefault(true);
		assertTrue(factory.createSql(member).getFirst().getSqlText().contains("WARNING:"));
		assertFalse(factory.createSql(member).getFirst().getSqlText().contains("SET DEFAULT ROLE"));
	}

	@Test
	void restoresExactAdminFlagsAndOneDefaultPerUser() {
		final var factory = factory(dialect(11, 8, 0));
		final var a = member("a", true, true);
		final var b = member("b", false, false);
		final var c = member("c", false, false).setGrantee(new Role("parent`role"));
		final var expected = List.of("GRANT `a` TO `O'Reilly``reader`@`localhost` WITH ADMIN OPTION",
				"GRANT `b` TO `O'Reilly``reader`@`localhost`", "REVOKE ADMIN OPTION FOR `b` FROM `O'Reilly``reader`@`localhost`",
				"GRANT `c` TO `parent``role`", "REVOKE ADMIN OPTION FOR `c` FROM `parent``role`",
				"SET DEFAULT ROLE `a` FOR `O'Reilly``reader`@`localhost`");
		assertEquals(expected, sql(factory.createRestoreSql(List.of(c, b, a, a))));
		assertTrue(factory.createRestoreSql(List.of()).isEmpty());
		assertThrows(IllegalArgumentException.class, () -> factory.createRestoreSql(List.of(a, b.clone().setDefault(true))));
		assertThrows(IllegalArgumentException.class, () -> factory.createRestoreSql(List.of(a, a.clone().setAdmin(false))));
		assertThrows(IllegalArgumentException.class, () -> factory.createSql(c.clone().setDefault(true)));
		assertThrows(IllegalArgumentException.class, () -> factory.createSql(c.clone().setMemberRoleName("parent`role")));
		assertThrows(IllegalArgumentException.class, () -> factory.createSql(a.clone().setGranteeName("ambiguous-user")));
	}

	@Test
	void rowMappingAndXmlKeepAccountHostRoleKindAndFlags() throws Exception {
		final var reader = new MariadbRoleMemberReader(dialect(11, 8, 0));
		final var user = reader.createMember(row("r", "O'Reilly`reader", "localhost", "N", "Y", "Y"));
		assertEquals("'O''Reilly`reader'@'localhost'", user.getGranteeName());
		assertTrue(user.isAdmin()); assertTrue(user.isDefault());
		final var role = reader.createMember(row("r", "parent`role", "", "Y", "N", "N"));
		final RoleMember restored = SchemaUtils.readXml(new StringReader(role.asXml()));
		assertEquals("ROLE", restored.getSpecifics().get("GRANTEE_KIND"));
		assertEquals(List.of("GRANT `r` TO `parent``role`"), sql(factory(dialect(11, 8, 0)).createSql(restored)));
		for (final var invalid : List.of(row("r", "u", "%", null, "Y", "N"), row("r", "u", "%", "N", null, "N"),
				row("r", "u", "%", "N", "N", null), row("r", "role", "", "Y", "N", "Y"),
				row("", "u", "%", "N", "N", "N")))
			assertThrows(IllegalArgumentException.class, () -> reader.createMember(invalid));
	}

	@Test
	void readsOneBatchWithVersionSpecificColumnsAndBoundFilters() {
		final int[] queries = { 0 };
		final var reader = new MariadbRoleMemberReader(dialect(11, 8, 0)) {
			@Override protected JdbcQueryHandler execute(final Connection c, final SqlNode node, final ParametersContext p,
					final ResultSetNextHandler handler) {
				queries[0]++;
				final String sql = node.eval(p).getSql();
				assertEquals(queries[0] > 1, sql.contains("u.default_role"));
				assertTrue(sql.contains("mysql.roles_mapping"));
				assertFalse(sql.contains("SELECT *"));
				if (queries[0] == 2) { assertEquals("O'Reilly`reader", p.get("granteeUser")); assertEquals("localhost", p.get("granteeHost")); }
				if (queries[0] == 3) { assertEquals("`odd-role", p.get("granteeUser")); assertEquals("", p.get("granteeHost")); }
				try { for (int i = 0; i < 50; i++) handler.handleResultSetNext(row("r"+i, "u", "%", "N", "N", "N")); }
				catch (final SQLException e) { throw new IllegalStateException(e); }
				return null;
			}
		};
		final var legacy = new ProductVersionInfo().setMajorVersion(10).setMinorVersion(0).setRevision(38);
		final var modern = new ProductVersionInfo().setMajorVersion(10).setMinorVersion(1).setRevision(1);
		assertEquals(50, reader.doGetAll(null, new ParametersContext(), legacy).size());
		final var context = new ParametersContext(); context.put("grantee", "'O''Reilly`reader'@'localhost'");
		assertEquals(50, reader.doGetAll(null, context, modern).size());
		assertNull(context.get("granteeUser"));
		reader.setGranteeRoleName("`odd-role");
		assertEquals(50, reader.doGetAll(null, new ParametersContext(), modern).size());
		assertThrows(IllegalArgumentException.class, () -> reader.doGetAll(null, context, modern));
		reader.setGranteeRoleName(null);
		context.put("grantee", 42);
		assertThrows(IllegalArgumentException.class, () -> reader.doGetAll(null, context, modern));
		assertEquals(3, queries[0]);
	}
}
