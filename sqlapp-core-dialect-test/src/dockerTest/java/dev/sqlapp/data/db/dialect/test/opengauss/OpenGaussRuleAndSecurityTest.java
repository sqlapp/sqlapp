/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.opengauss;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.ColumnPrivilege;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.User;

/** The inherited PostgreSQL rules, users and privileges on openGauss. */
class OpenGaussRuleAndSecurityTest {

	@Test
	void recreatesRulesAndRunsSecuritySql() throws Exception {
		OpenGaussTestDatabase database = new OpenGaussTestDatabase();
		try {
			database.start();
			try (Connection connection = database.connect(OpenGaussTestDatabase.PG_DATABASE, "");
					Statement statement = connection.createStatement()) {
				verify(connection, statement);
			}
		} finally {
			database.stop();
		}
	}

	private static void verify(Connection connection, Statement statement) throws SQLException {
		for (String sql : List.of("CREATE SCHEMA app", "CREATE TABLE app.items (id int, note text)",
				"CREATE TABLE app.log (id int)", "CREATE VIEW app.v AS SELECT id FROM app.items",
				"CREATE RULE audit AS ON DELETE TO app.items DO ALSO INSERT INTO app.log VALUES (old.id)",
				"CREATE RULE v_insert AS ON INSERT TO app.v DO INSTEAD INSERT INTO app.items VALUES (new.id)",
				"COMMENT ON RULE v_insert ON app.v IS 'a rule'")) {
			statement.execute(sql);
		}
		String rules = "SELECT c.relname || '|' || r.rulename || '|' || pg_get_ruledef(r.oid) || '|' "
				+ "|| coalesce(obj_description(r.oid, 'pg_rewrite'), '') FROM pg_rewrite r "
				+ "JOIN pg_class c ON c.oid = r.ev_class JOIN pg_namespace n ON n.oid = c.relnamespace "
				+ "WHERE n.nspname = 'app' AND r.rulename <> '_RETURN' ORDER BY 1";
		List<String> before = rows(statement, rules);
		assertEquals(2, before.size());
		var dialect = DialectResolver.getInstance().getDialect(connection);
		var reader = dialect.getCatalogReader().getSchemaReader();
		reader.setSchemaName("app");
		var schema = reader.getAllFull(connection).stream().filter(s -> "app".equals(s.getName())).findFirst()
				.orElseThrow();
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		assertEquals(2, schema.getRules().size());
		for (SqlType type : List.of(SqlType.DROP, SqlType.CREATE)) {
			for (var rule : schema.getRules()) {
				execute(statement, registry.createSql(rule, type));
			}
			assertEquals(type == SqlType.DROP ? List.of() : before, rows(statement, rules));
		}

		User user = new User("t_user");
		user.setPassword("Sqlapp@Test1");
		user.getSpecifics().put("connection limit", "3");
		execute(statement, registry.createSql(user, SqlType.CREATE));
		ObjectPrivilege select = new ObjectPrivilege().setSchemaName("app").setObjectName("items")
				.setPrivilege("SELECT").setGranteeName("t_user");
		ColumnPrivilege update = new ColumnPrivilege().setSchemaName("app").setObjectName("items")
				.setColumnName("note").setPrivilege("UPDATE").setGranteeName("t_user");
		execute(statement, registry.createSql(select, SqlType.GRANT));
		execute(statement, registry.createSql(update, SqlType.GRANT));
		String privileges = "SELECT has_table_privilege('t_user', 'app.items', 'SELECT')::text || "
				+ "has_column_privilege('t_user', 'app.items', 'note', 'UPDATE')::text";
		assertEquals(List.of("truetrue"), rows(statement, privileges));
		execute(statement, registry.createSql(select, SqlType.REVOKE));
		execute(statement, registry.createSql(update, SqlType.REVOKE));
		assertEquals(List.of("falsefalse"), rows(statement, privileges));
		User changed = user.clone();
		changed.getSpecifics().put("connection limit", "4");
		List<SqlOperation> alter = registry.createSql(user.diff(changed));
		assertEquals(1, alter.size());
		execute(statement, alter);
		assertTrue(rows(statement, "SELECT rolconnlimit::text FROM pg_roles WHERE rolname = 't_user'").contains("4"));
	}

	private static void execute(Statement statement, List<SqlOperation> operations) {
		for (SqlOperation operation : operations) {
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
