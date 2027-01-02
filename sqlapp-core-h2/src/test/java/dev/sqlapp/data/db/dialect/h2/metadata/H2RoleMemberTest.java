/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.DriverManager;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.RoleMember;

class H2RoleMemberTest {
	/** H2 stores the names of users and roles in upper case, quoted or not. */
	@Test
	void readsAndRecreatesMemberships() throws Exception {
		try (var connection = DriverManager.getConnection("jdbc:h2:mem:", "SA", "");
				var statement = connection.createStatement()) {
			for (String sql : List.of("CREATE ROLE PARENT", "CREATE ROLE \"child role\"", "CREATE USER \"u\"\"1\" PASSWORD 'x'",
					"CREATE TABLE T (ID INT)", "GRANT SELECT ON T TO PARENT", "GRANT PARENT TO \"child role\"",
					"GRANT \"child role\" TO \"u\"\"1\"", "GRANT PARENT TO PUBLIC")) {
				statement.execute(sql);
			}
			var dialect = DialectResolver.getInstance().getDialect(connection);
			var reader = dialect.getCatalogReader().getRoleMemberReader();
			var members = reader.getAll(connection);
			assertEquals(List.of("CHILD ROLE<PARENT", "PUBLIC<PARENT", "U\"1<CHILD ROLE"), names(members));
			assertEquals(3, dialect.getCatalogReader().getAllFull(connection).getFirst().getRoleMembers().size());

			var registry = dialect.createSqlFactoryRegistry();
			for (var member : members) {
				statement.execute(registry.createSql(member, SqlType.REVOKE).getFirst().getSqlText());
			}
			assertTrue(reader.getAll(connection).isEmpty());
			for (var member : members) {
				statement.execute(registry.createSql(member, SqlType.CREATE).getFirst().getSqlText());
			}
			assertEquals(names(members), names(reader.getAll(connection)));
			assertThrows(IllegalArgumentException.class,
					() -> registry.createSql(members.getFirst().clone().setAdmin(true), SqlType.GRANT));
		}
	}

	private static List<String> names(List<RoleMember> members) {
		return members.stream().map(member -> member.getGranteeName() + "<" + member.getMemberRoleName()).sorted()
				.toList();
	}
}
