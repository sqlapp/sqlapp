/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.ColumnPrivilege;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.PrivilegeState;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.RoleMember;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.TableSpace;
import dev.sqlapp.data.schemas.User;

/** Privileges, roles, users and tablespaces. */
class PostgresSecurityFactoryTest {

	private static SqlFactoryRegistry registry(int major, int minor) {
		SqlFactoryRegistry registry = DialectResolver.getInstance().getDialect("PostgreSQL", major, minor, null)
				.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		return registry;
	}

	private static List<String> sql(int major, Object object, SqlType type) {
		return registry(major, 0).createSql(object, type).stream().map(SqlOperation::getSqlText).toList();
	}

	private static ObjectPrivilege privilege(String type, String privilege) {
		ObjectPrivilege result = new ObjectPrivilege().setSchemaName("app").setObjectName("items")
				.setPrivilege(privilege).setGranteeName("Reader");
		if (type != null) {
			result.getSpecifics().put(PostgresGrantObjectPrivilegeFactory.OBJECT_TYPE, type);
		}
		return result;
	}

	@Test
	void objectPrivilegesNameTheKindOfTheObject() {
		assertEquals(List.of("GRANT SELECT ON TABLE \"app\".\"items\" TO \"Reader\" WITH GRANT OPTION"),
				sql(18, privilege(null, "SELECT").setGrantable(true), SqlType.GRANT));
		assertEquals(List.of("REVOKE SELECT ON TABLE \"app\".\"items\" FROM PUBLIC"),
				sql(18, privilege(null, "SELECT").setGranteeName("PUBLIC"), SqlType.REVOKE));
		assertEquals(List.of("GRANT USAGE ON SEQUENCE \"app\".\"items\" TO \"Reader\""),
				sql(18, privilege("SEQUENCE", "USAGE"), SqlType.GRANT));
		assertEquals(List.of("GRANT USAGE ON FOREIGN SERVER \"items\" TO \"Reader\""),
				sql(18, privilege("FOREIGN SERVER", "USAGE"), SqlType.GRANT));
		assertEquals(List.of("GRANT USAGE ON SCHEMA \"app\" TO \"Reader\""),
				sql(18, privilege("SCHEMA", "USAGE").setObjectName(null), SqlType.GRANT));
	}

	@Test
	void rejectsPrivilegesTheServerDoesNotHave() {
		for (ObjectPrivilege invalid : List.of(privilege(null, "EXECUTE"), privilege("SEQUENCE", "INSERT"),
				privilege("COLLATION", "USAGE"), privilege(null, null), privilege(null, "SELECT").setGranteeName(null),
				privilege(null, "SELECT").setGranteeName("PUBLIC").setGrantable(true),
				privilege(null, "SELECT").setState(PrivilegeState.Deny))) {
			assertThrows(IllegalArgumentException.class, () -> sql(18, invalid, SqlType.GRANT));
		}
		assertEquals(1, sql(17, privilege(null, "MAINTAIN"), SqlType.GRANT).size());
		assertThrows(IllegalArgumentException.class, () -> sql(16, privilege(null, "MAINTAIN"), SqlType.GRANT));
	}

	@Test
	void columnPrivileges() {
		ColumnPrivilege privilege = new ColumnPrivilege().setSchemaName("app").setObjectName("items")
				.setColumnName("a\"b").setPrivilege("UPDATE").setGranteeName("Reader");
		assertEquals(List.of("GRANT UPDATE (\"a\"\"b\") ON TABLE \"app\".\"items\" TO \"Reader\""),
				sql(18, privilege, SqlType.GRANT));
		assertEquals(List.of("REVOKE UPDATE (\"a\"\"b\") ON TABLE \"app\".\"items\" FROM \"Reader\""),
				sql(18, privilege, SqlType.REVOKE));
		privilege.setPrivilege("DELETE");
		assertThrows(IllegalArgumentException.class, () -> sql(18, privilege, SqlType.GRANT));
	}

	@Test
	void roleMembershipOptionsByVersion() {
		RoleMember member = new RoleMember().setGranteeName("alice").setAdmin(true);
		member.setMemberRoleName("writers");
		assertEquals(List.of("GRANT \"writers\" TO \"alice\" WITH ADMIN OPTION"), sql(15, member, SqlType.GRANT));
		assertEquals(List.of("GRANT \"writers\" TO \"alice\" WITH ADMIN TRUE"), sql(16, member, SqlType.GRANT));
		member.getSpecifics().put("inherit_option", "false");
		member.getSpecifics().put("set_option", "false");
		assertEquals(List.of("GRANT \"writers\" TO \"alice\" WITH ADMIN TRUE, INHERIT FALSE, SET FALSE"),
				sql(16, member, SqlType.GRANT));
		assertThrows(IllegalArgumentException.class, () -> sql(15, member, SqlType.GRANT));
		assertEquals(List.of("REVOKE \"writers\" FROM \"alice\""), sql(15, member, SqlType.REVOKE));
	}

	@Test
	void roleWritesOnlyAttributesThatDifferFromTheDefault() {
		assertEquals(List.of("CREATE ROLE \"writers\""), sql(18, new Role("writers"), SqlType.CREATE));
		Role role = new Role("writers");
		role.getSpecifics().put("createdb", "true");
		role.getSpecifics().put("inherit", "false");
		role.getSpecifics().put("superuser", "false");
		role.getSpecifics().put("connection limit", "5");
		role.getSpecifics().put("valid until", "2030-01-01 00:00:00+00");
		role.getSpecifics().put("config", "{\"search_path=app, public\",statement_timeout=5s}");
		role.setRemarks("it's");
		assertEquals(List.of(
				"CREATE ROLE \"writers\" WITH CREATEDB NOINHERIT CONNECTION LIMIT 5 VALID UNTIL '2030-01-01 00:00:00+00'",
				"ALTER ROLE \"writers\" SET \"search_path\" TO app, public",
				"ALTER ROLE \"writers\" SET \"statement_timeout\" TO '5s'", "COMMENT ON ROLE \"writers\" IS 'it''s'"),
				sql(18, role, SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> sql(18, new Role("pg_monitor"), SqlType.CREATE));
		Role forever = new Role("forever");
		forever.getSpecifics().put("valid until", "infinity");
		assertEquals(List.of("CREATE ROLE \"forever\" WITH VALID UNTIL 'infinity'"),
				sql(18, forever, SqlType.CREATE));
		role.getSpecifics().put("bypassrls", "true");
		assertThrows(IllegalArgumentException.class,
				() -> registry(9, 4).createSql(role, SqlType.CREATE));
	}

	@Test
	void userWritesAPasswordOnlyWhenTheCallerSetsOne() {
		User user = new User("alice");
		assertEquals(List.of("CREATE USER \"alice\""), sql(18, user, SqlType.CREATE));
		user.setPassword("se'cret");
		assertEquals(List.of("CREATE USER \"alice\" WITH PASSWORD 'se''cret'"), sql(18, user, SqlType.CREATE));
		user.setAdmin(true);
		assertThrows(IllegalArgumentException.class, () -> sql(18, user, SqlType.CREATE));
	}

	@Test
	void tableSpaceNeedsALocation() {
		TableSpace space = new TableSpace("fast");
		assertThrows(IllegalArgumentException.class, () -> sql(18, space, SqlType.CREATE));
		space.setLocation("/data/fast").setOwnerName("alice");
		space.getSpecifics().put("spcoptions", "{random_page_cost=1.1}");
		assertEquals(List.of(
				"CREATE TABLESPACE \"fast\" OWNER \"alice\" LOCATION '/data/fast' WITH (\"random_page_cost\" = '1.1')"),
				sql(18, space, SqlType.CREATE));
		TableSpace builtIn = new TableSpace("pg_default").setLocation("/data");
		assertThrows(IllegalArgumentException.class, () -> sql(18, builtIn, SqlType.CREATE));
	}

	private static List<String> diff(Role original, Role target) {
		return registry(18, 0).createSql(original.diff(target)).stream().map(SqlOperation::getSqlText).toList();
	}

	@Test
	void changedRoleWritesOnlyTheDifference() {
		Role original = new Role("writers");
		original.getSpecifics().put("createdb", "true");
		original.getSpecifics().put("valid until", "2030-01-01");
		original.getSpecifics().put("config", "{work_mem=8MB,search_path=app}");
		original.setRemarks("old");
		Role target = new Role("writers");
		target.getSpecifics().put("inherit", "false");
		target.getSpecifics().put("connection limit", "2");
		target.getSpecifics().put("config", "{\"search_path=app, public\"}");
		assertEquals(List.of(
				"ALTER ROLE \"writers\" WITH NOCREATEDB NOINHERIT CONNECTION LIMIT 2 VALID UNTIL 'infinity'",
				"ALTER ROLE \"writers\" RESET \"work_mem\"",
				"ALTER ROLE \"writers\" SET \"search_path\" TO app, public", "COMMENT ON ROLE \"writers\" IS NULL"),
				diff(original, target));
		assertEquals(List.of("ALTER ROLE \"writers\" RENAME TO \"authors\""),
				diff(new Role("writers"), new Role("authors")));
		assertThrows(UnsupportedOperationException.class, () -> sql(18, target, SqlType.ALTER));
	}

	@Test
	void changedUserWritesANewPasswordOnly() {
		User original = new User("alice");
		original.setPassword("a");
		User target = original.clone();
		target.getSpecifics().put("createrole", "true");
		assertEquals(List.of("ALTER ROLE \"alice\" WITH CREATEROLE"), registry(18, 0)
				.createSql(original.diff(target)).stream().map(SqlOperation::getSqlText).toList());
		target.setPassword("b");
		assertEquals(List.of("ALTER ROLE \"alice\" WITH CREATEROLE PASSWORD 'b'"), registry(18, 0)
				.createSql(original.diff(target)).stream().map(SqlOperation::getSqlText).toList());
	}

	@Test
	void changedTableSpace() {
		TableSpace original = new TableSpace("fast").setLocation("/a").setOwnerName("alice");
		original.getSpecifics().put("spcoptions", "{random_page_cost=1.1}");
		TableSpace target = new TableSpace("fast").setLocation("/a").setOwnerName("bob");
		target.getSpecifics().put("spcoptions", "{seq_page_cost=2}");
		assertEquals(List.of("ALTER TABLESPACE \"fast\" OWNER TO \"bob\"",
				"ALTER TABLESPACE \"fast\" RESET (\"random_page_cost\")",
				"ALTER TABLESPACE \"fast\" SET (\"seq_page_cost\" = '2')"),
				registry(18, 0).createSql(original.diff(target)).stream().map(SqlOperation::getSqlText).toList());
		target.setLocation("/b");
		assertThrows(IllegalArgumentException.class, () -> registry(18, 0).createSql(original.diff(target)));
	}

	@Test
	void databaseAndTableSpacePrivileges() {
		assertEquals(List.of("GRANT CONNECT ON DATABASE \"items\" TO \"Reader\""),
				sql(18, privilege("DATABASE", "CONNECT"), SqlType.GRANT));
		assertEquals(List.of("REVOKE CREATE ON TABLESPACE \"items\" FROM \"Reader\""),
				sql(18, privilege("TABLESPACE", "CREATE"), SqlType.REVOKE));
	}

	@Test
	void catalogSqlLeavesClusterWideObjectsOut() {
		Catalog catalog = new Catalog("db");
		catalog.getSchemas().add(new Schema("app"));
		catalog.getRoles().add(new Role("pg_monitor"));
		catalog.getUsers().add(new User("postgres"));
		catalog.getTableSpaces().add(new TableSpace("pg_default"));
		List<String> create = sql(18, catalog, SqlType.CREATE);
		assertTrue(create.stream().anyMatch(s -> s.contains("CREATE SCHEMA")), create.toString());
		assertFalse(create.stream().anyMatch(s -> s.matches("(?s).*(ROLE|USER|TABLESPACE).*")), create.toString());
		Catalog other = new Catalog("db");
		other.getSchemas().add(new Schema("app"));
		for (var diff : List.of(catalog.diff(other), other.diff(catalog))) {
			assertEquals(List.of(),
					registry(18, 0).createSql(diff).stream().map(SqlOperation::getSqlText).toList());
		}
		assertEquals(1, catalog.getRoles().size());
	}
}
