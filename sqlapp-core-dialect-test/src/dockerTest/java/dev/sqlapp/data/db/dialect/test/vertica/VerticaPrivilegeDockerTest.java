/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.vertica;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DbObject;

/** Reads object and routine grants and replays them. Disposable container only. */
class VerticaPrivilegeDockerTest {
	private static final Set<String> GRANTEES = Set.of("u 1", "u2", "r1", "public");
	private static final String GRANTS = "SELECT object_id || '|' || object_type || '|' || grantee || '|' "
			+ "|| grantor || '|' || privileges_description FROM v_catalog.grants WHERE grantee IN ('u 1', 'u2', 'r1') "
			+ "OR object_schema = 'My S' AND grantee = 'public' ORDER BY 1";

	@Test
	void replaysGrants() throws Exception {
		try (var container = new GenericContainer<>("ratiopbc/vertica-ce:v25.1.0-0").withExposedPorts(5433).waitingFor(
				Wait.forLogMessage(".*Vertica is now running.*\\n", 1).withStartupTimeout(Duration.ofMinutes(5)))) {
			container.start();
			try (var connection = DriverManager.getConnection(
					"jdbc:vertica://" + container.getHost() + ":" + container.getMappedPort(5433) + "/", "dbadmin", "")) {
				for (String sql : new String[] { "CREATE USER \"u 1\"", "CREATE USER u2", "CREATE ROLE r1",
						"CREATE SCHEMA \"My S\"", "CREATE RESOURCE POOL \"rp 1\"",
						"CREATE TABLE \"My S\".\"t 1\" (a INT)", "CREATE VIEW \"My S\".v AS SELECT a FROM \"My S\".\"t 1\"",
						"CREATE SEQUENCE \"My S\".sq",
						"CREATE FUNCTION \"My S\".f(x INT) RETURN INT AS BEGIN RETURN x; END",
						"CREATE FUNCTION \"My S\".f(\"x 1\" VARCHAR(10), y NUMERIC(10,2)) RETURN INT AS BEGIN RETURN 1; END",
						"CREATE PROCEDURE \"My S\".p(x INT, y VARCHAR(20)) LANGUAGE PLvSQL AS $$ BEGIN RETURN; END; $$",
						"GRANT USAGE, CREATE ON SCHEMA \"My S\" TO \"u 1\"",
						"GRANT USAGE ON RESOURCE POOL \"rp 1\" TO \"u 1\"",
						"GRANT SELECT, INSERT ON \"My S\".\"t 1\" TO \"u 1\" WITH GRANT OPTION",
						"GRANT ALL ON \"My S\".\"t 1\" TO r1", "GRANT SELECT ON \"My S\".v TO PUBLIC",
						"GRANT SELECT ON SEQUENCE \"My S\".sq TO r1",
						"GRANT EXECUTE ON FUNCTION \"My S\".f(INT) TO \"u 1\" WITH GRANT OPTION",
						"GRANT EXECUTE ON FUNCTION \"My S\".f(VARCHAR, NUMERIC) TO PUBLIC",
						"GRANT EXECUTE ON PROCEDURE \"My S\".p(INT, VARCHAR) TO r1",
						"GRANT EXECUTE ON AGGREGATE FUNCTION public.APPROXIMATE_MEDIAN(FLOAT) TO u2",
						"GRANT EXECUTE ON ANALYTIC FUNCTION v_func.argmax() TO u2",
						"GRANT EXECUTE ON TRANSFORM FUNCTION v_txtindex.AdvancedLogTokenizer() TO u2",
						"GRANT EXECUTE ON PARSER public.FAvroParser() TO u2",
						"GRANT EXECUTE ON SOURCE public.KafkaSource() TO u2",
						"GRANT EXECUTE ON FILTER public.KafkaInsertDelimiters() TO u2" }) {
					execute(connection, sql);
				}
				replay(connection, DialectResolver.getInstance().getDialect(connection));
			}
		}
	}

	private static void replay(Connection connection, Dialect dialect) throws SQLException {
		List<String> expected = rows(connection);
		var objects = dialect.getCatalogReader().getObjectPrivilegeReader();
		objects.setSchemaName("My S");
		objects.setObjectName("v");
		assertTrue(objects.getAll(connection).stream().anyMatch(p -> "public".equals(p.getGranteeName())));
		objects.setSchemaName(null);
		objects.setObjectName(null);
		assertTrue(objects.getAll(connection).stream().noneMatch(p -> "v_catalog".equals(p.getSchemaName())
				|| "v_catalog".equals(p.getObjectName())));
		List<DbObject<?>> privileges = new ArrayList<>();
		for (var privilege : objects.getAll(connection)) {
			if (GRANTEES.contains(privilege.getGranteeName()) && !"general".equals(privilege.getObjectName())
					&& !"CLIENTAUTHENTICATION".equals(privilege.getSpecifics().get("object_type"))
					&& !"public".equals(privilege.getObjectName())) {
				privileges.add(privilege);
			}
		}
		var routines = dialect.getCatalogReader().getRoutinePrivilegeReader();
		routines.setObjectName("f");
		assertEquals(List.of("f(\"x 1\" Varchar, y Numeric)", "f(x Integer)"),
				routines.getAll(connection).stream().map(p -> p.getSpecificName()).distinct().sorted().toList());
		routines.setObjectName(null);
		for (var privilege : routines.getAll(connection)) {
			if (GRANTEES.contains(privilege.getGranteeName())
					&& ("My S".equals(privilege.getSchemaName()) || "u2".equals(privilege.getGranteeName()))) {
				privileges.add(privilege);
			}
		}
		var registry = dialect.createSqlFactoryRegistry();
		for (var privilege : privileges) {
			execute(connection, registry.createSqlRequired(privilege, SqlType.REVOKE).getFirst().getSqlText());
		}
		assertTrue(rows(connection).stream().allMatch(row -> row.contains("|RESOURCEPOOL|")),
				() -> "only the general pool is left");
		for (var privilege : privileges) {
			execute(connection, registry.createSqlRequired(privilege, SqlType.GRANT).getFirst().getSqlText());
		}
		assertEquals(expected, rows(connection));
	}

	private static void execute(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		} catch (SQLException e) {
			throw new SQLException(sql + ": " + e.getMessage(), e);
		}
	}

	private static List<String> rows(Connection connection) throws SQLException {
		List<String> result = new ArrayList<>();
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(GRANTS)) {
			while (rows.next()) {
				result.add(rows.getString(1));
			}
		}
		return result;
	}
}
