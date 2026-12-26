/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.postgres;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;

/**
 * Rules, roles, users, memberships, privileges and tablespaces read from a
 * server, restored from XML and created again.
 */
class PostgresRuleAndSecurityRoundTripTest {

	private static final String RULES = "SELECT c.relname || '|' || r.rulename || '|' || r.ev_enabled::text || '|' "
			+ "|| coalesce(obj_description(r.oid, 'pg_rewrite'), '') || '|' || pg_get_ruledef(r.oid) "
			+ "FROM pg_rewrite r JOIN pg_class c ON c.oid = r.ev_class JOIN pg_namespace n ON n.oid = c.relnamespace "
			+ "WHERE n.nspname = 'app' AND r.rulename <> '_RETURN' ORDER BY 1";
	private static final String ROLES = "SELECT rolname || '|' || rolsuper || rolinherit || rolcreaterole || rolcreatedb "
			+ "|| rolcanlogin || rolreplication || rolbypassrls || rolconnlimit || '|' || coalesce(rolvaliduntil::text, '') "
			+ "|| '|' || coalesce(rolconfig::text, '') || '|' || coalesce(shobj_description(oid, 'pg_authid'), '') "
			+ "FROM pg_roles WHERE rolname LIKE 't %' ORDER BY 1";
	private static final String ACLS = "SELECT c.relname || coalesce('.' || a.attname, '') || '|' || x::text FROM pg_class c "
			+ "JOIN pg_namespace n ON n.oid = c.relnamespace LEFT JOIN pg_attribute a ON a.attrelid = c.oid "
			+ "AND a.attacl IS NOT NULL CROSS JOIN LATERAL unnest(c.relacl || coalesce(a.attacl, '{}')) x "
			+ "WHERE n.nspname = 'app' AND x::text LIKE '%t %' ORDER BY 1";
	private static final String SPACES = "SELECT spcname || '|' || pg_get_userbyid(spcowner) || '|' "
			+ "|| pg_tablespace_location(oid) || '|' || coalesce(spcoptions::text, '') || '|' "
			+ "|| coalesce(shobj_description(oid, 'pg_tablespace'), '') FROM pg_tablespace WHERE spcname LIKE 't %'";

	@ParameterizedTest
	@ValueSource(strings = { "postgres:10.23-bullseye", "postgres:18.4" })
	void readsAndRecreates(String image) throws Exception {
		try (PostgreSQLContainer container = new PostgreSQLContainer(image)) {
			container.start();
			container.execInContainer("install", "-d", "-o", "postgres", "/tmp/t space");
			try (Connection connection = container.createConnection("");
					Statement statement = connection.createStatement()) {
				boolean v16 = connection.getMetaData().getDatabaseMajorVersion() >= 16;
				for (String sql : List.of("CREATE SCHEMA app", "CREATE TABLE app.items (id int, note text)",
						"CREATE TABLE app.log (id int)", "CREATE TABLE app.other (id int)",
						"CREATE SEQUENCE app.numbers", "CREATE VIEW app.v AS SELECT id FROM app.items",
						"CREATE RULE audit AS ON INSERT TO app.items DO ALSO INSERT INTO app.log VALUES (new.id)",
						"CREATE RULE audit AS ON DELETE TO app.other DO INSTEAD NOTHING",
						"CREATE RULE v_insert AS ON INSERT TO app.v DO INSTEAD (INSERT INTO app.items VALUES (new.id); "
								+ "INSERT INTO app.log VALUES (new.id))",
						"COMMENT ON RULE v_insert ON app.v IS 'it''s; a rule'",
						"ALTER TABLE app.other DISABLE RULE audit",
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
						"GRANT USAGE ON SEQUENCE app.numbers TO \"t user\"",
						"CREATE TABLESPACE \"t space\" OWNER \"t group\" LOCATION '/tmp/t space' WITH (random_page_cost=1.5)",
						"COMMENT ON TABLESPACE \"t space\" IS 'fast'")) {
					statement.execute(sql);
				}
				String members = "SELECT m.rolname || '|' || am.admin_option"
						+ (v16 ? " || am.inherit_option || am.set_option" : "")
						+ " FROM pg_auth_members am JOIN pg_roles g ON g.oid = am.roleid "
						+ "JOIN pg_roles m ON m.oid = am.member WHERE g.rolname = 't group' ORDER BY 1";
				List<String> queries = List.of(RULES, ROLES, members, ACLS, SPACES);
				List<List<String>> before = new ArrayList<>();
				for (String query : queries) {
					before.add(rows(statement, query));
				}
				assertEquals(3, before.get(0).size());
				assertEquals(3, before.get(1).size());
				assertEquals(1, before.get(4).size());

				Dialect dialect = DialectResolver.getInstance().getDialect(connection);
				var reader = dialect.getCatalogReader();
				reader.setCatalogName(connection.getCatalog());
				reader.getSchemaReader().setSchemaName("app");
				Catalog read = reader.getAllFull(connection).stream()
						.filter(c -> c.getName().equals(container.getDatabaseName())).findFirst().orElseThrow();
				Catalog catalog = SchemaUtils.readXml(new StringReader(read.asXml()));

				for (String sql : List.of("DROP SCHEMA app CASCADE", "DROP TABLESPACE \"t space\"",
						"DROP ROLE \"t user\"", "DROP ROLE \"t forever\"", "DROP ROLE \"t group\"")) {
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
						.filter(p -> "app".equals(p.getSchemaName()) && p.getGranteeName().startsWith("t "))
						.forEach(p -> plan.addAll(registry.createSql(p, SqlType.GRANT)));
				// column_privileges also lists the columns of a table privilege
				Set<String> columnOnly = Set.of("UPDATE");
				catalog.getColumnPrivileges().stream()
						.filter(p -> "app".equals(p.getSchemaName()) && p.getGranteeName().startsWith("t ")
								&& columnOnly.contains(p.getPrivilege()))
						.forEach(p -> plan.addAll(registry.createSql(p, SqlType.GRANT)));
				for (SqlOperation operation : plan) {
					try {
						statement.execute(operation.getSqlText());
					} catch (SQLException e) {
						throw new AssertionError(operation.getSqlText(), e);
					}
				}
				for (int i = 0; i < queries.size(); i++) {
					assertEquals(before.get(i), rows(statement, queries.get(i)));
				}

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
