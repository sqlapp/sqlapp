/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;

/**
 * Rules, roles, users, memberships, privileges and tablespaces read from a
 * PostgreSQL-compatible server, restored from XML, created again and altered.
 */
public final class PostgresFamilySecurityAssertions {

	private PostgresFamilySecurityAssertions() {
	}

	private static final String RULES = "SELECT c.relname || '|' || r.rulename || '|' || r.ev_enabled::text || '|' "
			+ "|| coalesce(obj_description(r.oid, 'pg_rewrite'), '') || '|' || pg_get_ruledef(r.oid) "
			+ "FROM pg_rewrite r JOIN pg_class c ON c.oid = r.ev_class JOIN pg_namespace n ON n.oid = c.relnamespace "
			+ "WHERE n.nspname = 'app' AND r.rulename <> '_RETURN' ORDER BY 1";
	private static final String ROLES = "SELECT rolname || '|' || rolsuper || rolinherit || rolcreaterole || rolcreatedb "
			+ "|| rolcanlogin || rolreplication || rolbypassrls || rolconnlimit || '|' || coalesce(rolvaliduntil::text, '') "
			+ "|| '|' || coalesce(rolconfig::text, '') || '|' || coalesce(shobj_description(oid, 'pg_authid'), '') "
			+ "FROM pg_roles WHERE rolname LIKE 't %' ORDER BY 1";
	private static final String ACLS = "SELECT o || '|' || x::text FROM ("
			+ "SELECT c.relname::text AS o, c.relacl AS acl FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace "
			+ "WHERE n.nspname = 'app' "
			+ "UNION ALL SELECT c.relname || '.' || a.attname, a.attacl FROM pg_attribute a "
			+ "JOIN pg_class c ON c.oid = a.attrelid JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 'app' "
			+ "UNION ALL SELECT t.typname, t.typacl FROM pg_type t JOIN pg_namespace n ON n.oid = t.typnamespace "
			+ "WHERE n.nspname = 'app' UNION ALL SELECT nspname, nspacl FROM pg_namespace "
			+ "UNION ALL SELECT datname, datacl FROM pg_database WHERE datname = current_database() "
			+ "UNION ALL SELECT spcname, spcacl FROM pg_tablespace) a CROSS JOIN LATERAL unnest(acl) x "
			+ "WHERE x::text LIKE '\"t %' ORDER BY 1";
	private static final String TRIGGERS = "SELECT tgname FROM pg_trigger WHERE tgrelid = 'app.v'::regclass";
	private static final String SPACES = "SELECT spcname || '|' || pg_get_userbyid(spcowner) || '|' "
			+ "|| pg_tablespace_location(oid) || '|' || coalesce(spcoptions::text, '') || '|' "
			+ "|| coalesce(shobj_description(oid, 'pg_tablespace'), '') FROM pg_tablespace WHERE spcname LIKE 't %'";

	/** @param location an existing directory of the server, or null without tablespaces */
	public static void verify(Connection connection, String location) throws Exception {
		try (Statement statement = connection.createStatement()) {
			int major = connection.getMetaData().getDatabaseMajorVersion();
			boolean v16 = major >= 16;
			String database = rows(statement, "SELECT quote_ident(current_database())")
					.getFirst();
			List<String> setup = new ArrayList<>(List.of("CREATE SCHEMA app", "CREATE TABLE app.items (id int, note text)",
					"CREATE TABLE app.log (id int)", "CREATE TABLE app.other (id int)",
					"CREATE SEQUENCE app.numbers", "CREATE VIEW app.v AS SELECT id FROM app.items",
					"CREATE RULE audit AS ON INSERT TO app.items DO ALSO INSERT INTO app.log VALUES (new.id)",
					"CREATE RULE audit AS ON DELETE TO app.other DO INSTEAD NOTHING",
					"CREATE RULE v_insert AS ON INSERT TO app.v DO INSTEAD (INSERT INTO app.items VALUES (new.id); "
							+ "INSERT INTO app.log VALUES (new.id))",
					"CREATE FUNCTION app.skip() RETURNS trigger LANGUAGE plpgsql AS 'BEGIN RETURN NULL; END'",
					"CREATE TRIGGER v_update INSTEAD OF UPDATE ON app.v FOR EACH ROW EXECUTE PROCEDURE app.skip()",
					"CREATE TYPE app.mood AS ENUM ('a', 'b')", "COMMENT ON RULE v_insert ON app.v IS 'it''s; a rule'",
					"CREATE ROLE \"t group\" CREATEDB NOINHERIT", "COMMENT ON ROLE \"t group\" IS 'a ''group'' role'",
					"CREATE USER \"t user\" CREATEROLE REPLICATION BYPASSRLS CONNECTION LIMIT 3 "
							+ "VALID UNTIL '2030-01-01 00:00:00+00'",
					"CREATE USER \"t forever\" VALID UNTIL 'infinity'",
					"ALTER ROLE \"t user\" SET search_path TO app, \"Odd, name\", public",
					"ALTER ROLE \"t user\" SET statement_timeout TO '5s'",
					"GRANT \"t group\" TO \"t user\" WITH ADMIN OPTION",
					"GRANT \"t group\" TO \"t forever\"" + (v16 ? " WITH INHERIT FALSE, SET FALSE" : ""),
					"GRANT SELECT, INSERT ON app.items TO \"t group\" WITH GRANT OPTION",
					"GRANT UPDATE (note) ON app.items TO \"t user\"",
					"GRANT USAGE, SELECT ON SEQUENCE app.numbers TO \"t user\"",
					"GRANT USAGE ON SCHEMA app TO \"t group\" WITH GRANT OPTION",
					"GRANT CONNECT, TEMPORARY ON DATABASE " + database + " TO \"t user\"",
					"GRANT USAGE ON TYPE app.mood TO \"t user\""));
			if (major >= 17) {
				setup.add("GRANT MAINTAIN ON app.items TO \"t user\"");
			}
			if (location != null) {
				// YugabyteDB has no DISABLE RULE
				setup.add("ALTER TABLE app.other DISABLE RULE audit");
				setup.add("CREATE TABLESPACE \"t space\" OWNER \"t group\" LOCATION '" + location
						+ "' WITH (random_page_cost=1.5)");
				setup.add("COMMENT ON TABLESPACE \"t space\" IS 'fast'");
				setup.add("GRANT CREATE ON TABLESPACE \"t space\" TO \"t user\"");
			}
			for (String sql : setup) {
				statement.execute(sql);
			}
			String members = "SELECT m.rolname || '|' || am.admin_option"
					+ (v16 ? " || am.inherit_option || am.set_option" : "")
					+ " FROM pg_auth_members am JOIN pg_roles g ON g.oid = am.roleid "
					+ "JOIN pg_roles m ON m.oid = am.member WHERE g.rolname = 't group' ORDER BY 1";
			List<String> queries = location == null ? List.of(RULES, ROLES, members, ACLS)
					: List.of(RULES, ROLES, members, ACLS, SPACES);
			List<List<String>> before = new ArrayList<>();
			for (String query : queries) {
				before.add(rows(statement, query));
			}
			assertEquals(3, before.get(0).size());
			assertEquals(3, before.get(1).size());
			if (location != null) {
				assertEquals(1, before.get(4).size());
			}

			Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			Catalog catalog = read(connection, dialect);

			if (location != null) {
				statement.execute("DROP TABLESPACE \"t space\"");
			}
			for (String sql : List.of("DROP SCHEMA app CASCADE",
					"REVOKE ALL ON DATABASE " + database + " FROM \"t user\"", "DROP ROLE \"t user\"", "DROP ROLE \"t forever\"", "DROP ROLE \"t group\"")) {
				statement.execute(sql);
			}
			var registry = dialect.createSqlFactoryRegistry();
			registry.getOptions().setDecorateSchemaName(true);
			List<SqlOperation> plan = new ArrayList<>();
			catalog.getRoles().stream().filter(r -> r.getName().startsWith("t "))
					.forEach(r -> plan.addAll(registry.createSql(r, SqlType.CREATE)));
			catalog.getUsers().stream().filter(u -> u.getName().startsWith("t "))
					.forEach(u -> plan.addAll(registry.createSql(u, SqlType.CREATE)));
			catalog.getTableSpaces().stream().filter(t -> t.getName().startsWith("t "))
					.forEach(t -> plan.addAll(registry.createSql(t, SqlType.CREATE)));
			catalog.getRoleMembers().stream().filter(m -> "t group".equals(m.getMemberRoleName()))
					.filter(m -> m.getGranteeName().startsWith("t "))
					.forEach(m -> plan.addAll(registry.createSql(m, SqlType.GRANT)));
			plan.addAll(registry.createSql(catalog.getSchemas().get("app"), SqlType.CREATE));
			catalog.getObjectPrivileges().stream()
					.filter(p -> p.getGranteeName().startsWith("t "))
					.forEach(p -> plan.addAll(registry.createSql(p, SqlType.GRANT)));
			catalog.getColumnPrivileges().stream().filter(p -> p.getGranteeName().startsWith("t "))
					.forEach(p -> plan.addAll(registry.createSql(p, SqlType.GRANT)));
			execute(statement, plan);
			for (int i = 0; i < queries.size(); i++) {
				assertEquals(before.get(i), rows(statement, queries.get(i)));
			}

			alter(connection, statement, dialect, catalog, location != null);

			// the generated DROP runs, for the table and the view
			Schema schema = catalog.getSchemas().get("app");
			for (var rule : schema.getRules()) {
				for (SqlOperation operation : registry.createSql(rule, SqlType.DROP)) {
					statement.execute(operation.getSqlText());
				}
			}
			assertTrue(rows(statement, RULES).isEmpty());
		}
	}

	private static Catalog read(Connection connection, Dialect dialect) throws Exception {
		var reader = dialect.getCatalogReader();
		reader.setCatalogName(connection.getCatalog());
		reader.getSchemaReader().setSchemaName("app");
		String name = connection.getCatalog();
		Catalog read = reader.getAllFull(connection).stream().filter(c -> c.getName().equals(name)).findFirst()
				.orElseThrow();
		return SchemaUtils.readXml(new StringReader(read.asXml()));
	}

	private static void alter(Connection connection, Statement statement, Dialect dialect, Catalog original,
			boolean tableSpace) throws Exception {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		Catalog target = original.clone();
		var group = target.getRoles().get("t group");
		group.getSpecifics().put("createdb", "false");
		group.getSpecifics().put("connection limit", "2");
		group.setRemarks(null);
		var user = target.getUsers().get("t user");
		user.getSpecifics().put("config", "{search_path=app,work_mem=8MB}");
		user.getSpecifics().remove("valid until");
		List<SqlOperation> plan = new ArrayList<>();
		plan.addAll(registry.createSql(original.getRoles().get("t group").diff(group)));
		plan.addAll(registry.createSql(original.getUsers().get("t user").diff(user)));
		if (tableSpace) {
			var space = target.getTableSpaces().get("t space");
			space.setOwnerName("t user");
			space.getSpecifics().put("spcoptions", "{seq_page_cost=2}");
			plan.addAll(registry.createSql(original.getTableSpaces().get("t space").diff(space)));
		}
		// the changed view is dropped and created: its rule and trigger come back
		var view = target.getSchemas().get("app").getViews().get("v");
		view.setDefinition((String) null);
		view.setStatement("SELECT id FROM app.items WHERE id > 0");
		List<SqlOperation> viewPlan = registry
				.createSql(original.getSchemas().get("app").diff(target.getSchemas().get("app")));
		List<String> rules = rows(statement, RULES);
		plan.addAll(viewPlan);
		execute(statement, plan);
		assertEquals(rules, rows(statement, RULES));
		assertEquals(List.of("v_update"), rows(statement, TRIGGERS));
		assertTrue(rows(statement, "SELECT pg_get_viewdef('app.v'::regclass)").getFirst().contains("> 0"));

		Catalog altered = read(connection, dialect);
		assertEquals(List.of(), registry.createSql(altered.getRoles().get("t group").diff(group)).stream()
				.map(SqlOperation::getSqlText).toList());
		// infinity is the text of an expiry that was removed
		assertEquals("infinity", altered.getUsers().get("t user").getSpecifics().get("valid until"));
		assertEquals("{search_path=app,work_mem=8MB}",
				altered.getUsers().get("t user").getSpecifics().get("config"));
		if (tableSpace) {
			assertEquals("t user", altered.getTableSpaces().get("t space").getOwnerName());
			assertEquals("{seq_page_cost=2}",
					altered.getTableSpaces().get("t space").getSpecifics().get("spcoptions"));
		}
	}

	private static void execute(Statement statement, List<SqlOperation> plan) {
		for (SqlOperation operation : plan) {
			try {
				statement.execute(operation.getSqlText());
			} catch (SQLException e) {
				throw new AssertionError(operation.getSqlText(), e);
			}
		}
	}

	private static List<String> rows(Statement statement, String sql) throws SQLException {
		List<String> result = new ArrayList<>();
		try (ResultSet rs = statement.executeQuery(sql)) {
			while (rs.next()) {
				result.add(rs.getString(1));
			}
		}
		return result;
	}
}
