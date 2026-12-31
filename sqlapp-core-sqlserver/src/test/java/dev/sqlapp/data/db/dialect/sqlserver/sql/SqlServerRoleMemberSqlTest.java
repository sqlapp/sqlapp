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
import dev.sqlapp.data.schemas.RoleMember;
import dev.sqlapp.data.schemas.SchemaUtils;

class SqlServerRoleMemberSqlTest {
	private static RoleMember edge() {
		return new RoleMember().setMemberRoleName("読取].role").setGranteeName("member]; DROP TABLE t;--");
	}

	private static String sql(RoleMember edge, int major, SqlType type) {
		return DialectResolver.getInstance().getDialect("Microsoft SQL Server", major, 0, 0)
				.createSqlFactoryRegistry().createSqlRequired(edge, type).getFirst().getSqlText();
	}

	@ParameterizedTest
	@ValueSource(ints = {11, 12, 13, 14, 15, 16, 17})
	void generatesOneDirectEdgeFrom2012(int major) {
		assertEquals("ALTER ROLE [読取]].role] ADD MEMBER [member]]; DROP TABLE t;--]", sql(edge(), major, SqlType.GRANT));
		assertEquals("ALTER ROLE [読取]].role] DROP MEMBER [member]]; DROP TABLE t;--]", sql(edge(), major, SqlType.REVOKE));
	}

	@ParameterizedTest
	@ValueSource(ints = {8, 9, 10})
	void leavesOlderDialectFactoriesUnchanged(int major) {
		final var registry = DialectResolver.getInstance().getDialect("Microsoft SQL Server", major, 0, 0).createSqlFactoryRegistry();
		assertFalse(registry.getSqlFactory(edge(), SqlType.GRANT) instanceof SqlServer2012GrantRoleMemberFactory);
		assertFalse(registry.getSqlFactory(edge(), SqlType.REVOKE) instanceof SqlServer2012RevokeRoleMemberFactory);
	}

	@Test
	void preservesUserAndNestedRoleEdgesThroughXml() throws Exception {
		final Catalog catalog = new Catalog("source");
		catalog.getRoles().add(new Role("parent")); catalog.getRoles().add(new Role("child"));
		catalog.getRoleMembers().add(new RoleMember(new Role("child"), new Role("parent")));
		catalog.getRoleMembers().add(edge());
		final Catalog restored = SchemaUtils.readXml(new StringReader(catalog.asXml()));
		assertEquals(2, restored.getRoleMembers().size());
		final var nested = restored.getRoleMembers().stream().filter(value -> "child".equals(value.getGranteeName())).findFirst().orElseThrow();
		assertEquals("ALTER ROLE [parent] ADD MEMBER [child]", sql(nested, 17, SqlType.GRANT));
	}

	@Test
	void refusesUnsupportedEdgeSettingsAndTargetKinds() {
		for (var edge : List.of(edge().setAdmin(true), edge().setDefault(true))) {
			for (var type : List.of(SqlType.GRANT, SqlType.REVOKE))
				assertThrows(IllegalArgumentException.class, () -> sql(edge, 17, type));
		}
		final var unknown = edge(); unknown.getSpecifics().put("unknown", "value");
		assertThrows(IllegalArgumentException.class, () -> sql(unknown, 17, SqlType.GRANT));
		for (String kind : List.of("APPLICATION_ROLE", "SERVER_ROLE", "A")) {
			final var edge = edge(); edge.getMemberRole().getSpecifics().put("type", kind);
			assertThrows(IllegalArgumentException.class, () -> sql(edge, 17, SqlType.GRANT));
		}
		assertThrows(IllegalArgumentException.class, () -> sql(edge().setMemberRoleName("PUBLIC"), 17, SqlType.GRANT));
		assertEquals("ALTER ROLE [db_datareader] ADD MEMBER [user]", sql(new RoleMember().setMemberRoleName("db_datareader").setGranteeName("user"), 17, SqlType.GRANT));
	}

	@Test
	void validatesBothIdentifiers() {
		for (String name : new String[] {null, "", "bad\0name", "bad\uD800", "x".repeat(129)}) {
			assertThrows(IllegalArgumentException.class, () -> sql(new RoleMember().setMemberRoleName("role").setGranteeName(name), 17, SqlType.GRANT));
			assertThrows(IllegalArgumentException.class, () -> sql(new RoleMember().setGranteeName("user").setMemberRoleName(name), 17, SqlType.GRANT));
		}
	}
}
