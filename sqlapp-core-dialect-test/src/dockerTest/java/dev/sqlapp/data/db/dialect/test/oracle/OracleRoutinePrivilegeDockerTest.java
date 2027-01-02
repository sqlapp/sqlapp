/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oracle;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.RoutinePrivilege;
import dev.sqlapp.data.schemas.SchemaUtils;

/** Disposable containers only; no configured external database. */
class OracleRoutinePrivilegeDockerTest {
	private static final String ROUTINE = "fn'.名";

	@ParameterizedTest
	@ValueSource(strings = { "gvenzl/oracle-xe:18-slim-faststart", "gvenzl/oracle-free:23-slim-faststart" })
	void readsRevokesAndRecreatesRoutineGrants(String image) throws Exception {
		try (var container = new GenericContainer<>(image).withExposedPorts(1521)
				.withEnv("ORACLE_PASSWORD", "testpass").withEnv("APP_USER", "test")
				.withEnv("APP_USER_PASSWORD", "test")
				.waitingFor(Wait.forLogMessage(".*DATABASE IS READY TO USE!.*", 1)
						.withStartupTimeout(Duration.ofMinutes(5)))) {
			container.start();
			String url = "jdbc:oracle:thin:@//" + container.getHost() + ":" + container.getMappedPort(1521) + "/"
					+ (image.contains("oracle-xe") ? "XEPDB1" : "FREEPDB1");
			try (var system = DriverManager.getConnection(url, "system", "testpass");
					var admin = system.createStatement()) {
				System.out.println("Oracle routine privilege verification: "
						+ system.getMetaData().getDatabaseProductVersion());
				admin.execute("CREATE USER \"reader name\" IDENTIFIED BY test");
				admin.execute("CREATE USER unrelated IDENTIFIED BY test");
				admin.execute("GRANT CREATE SESSION TO unrelated");
				admin.execute("CREATE ROLE routine_role");
				try (var owner = DriverManager.getConnection(url, "test", "test");
						var unrelated = DriverManager.getConnection(url, "unrelated", "test");
						var sql = owner.createStatement()) {
					sql.execute("CREATE FUNCTION \"" + ROUTINE + "\" RETURN NUMBER IS BEGIN RETURN 1; END;");
					sql.execute("CREATE PROCEDURE proc IS BEGIN NULL; END;");
					sql.execute("CREATE PACKAGE pkg IS PROCEDURE p; END;");
					sql.execute("CREATE PACKAGE BODY pkg IS PROCEDURE p IS BEGIN NULL; END; END;");
					sql.execute("CREATE TYPE not_a_routine AS OBJECT (id NUMBER)");
					sql.execute("GRANT EXECUTE ON \"" + ROUTINE + "\" TO \"reader name\" WITH GRANT OPTION");
					sql.execute("GRANT DEBUG ON proc TO routine_role");
					sql.execute("GRANT EXECUTE ON pkg TO PUBLIC");
					sql.execute("GRANT EXECUTE ON not_a_routine TO routine_role");

					List<String> expected = List.of("PKG/EXECUTE/PUBLIC/false", "PROC/DEBUG/ROUTINE_ROLE/false",
							ROUTINE + "/EXECUTE/reader name/true");
					List<RoutinePrivilege> before = read(owner, null);
					assertEquals(expected, snapshot(before));
					// A DBA sees grants between other users; an unrelated user only the PUBLIC one.
					assertEquals(expected, snapshot(read(system, null)));
					assertEquals(List.of("PKG/EXECUTE/PUBLIC/false"), snapshot(read(unrelated, null)));
					assertEquals(List.of("PROC/DEBUG/ROUTINE_ROLE/false"), snapshot(read(owner, "PROC")));
					assertEquals(List.of("PROC/DEBUG/ROUTINE_ROLE/false"), snapshot(read(system, "PROC")));

					var catalog = new Catalog();
					before.forEach(p -> catalog.getRoutinePrivileges().add(p));
					Catalog restored = SchemaUtils.readXml(new StringReader(catalog.asXml()));
					var registry = DialectResolver.getInstance().getDialect(owner).createSqlFactoryRegistry();
					registry.getOptions().setDecorateSchemaName(true);
					for (var p : restored.getRoutinePrivileges())
						sql.execute(registry.createSqlRequired(p, SqlType.REVOKE).getFirst().getSqlText());
					assertTrue(read(owner, null).isEmpty());
					for (var p : restored.getRoutinePrivileges())
						sql.execute(registry.createSqlRequired(p, SqlType.GRANT).getFirst().getSqlText());
					assertEquals(expected, snapshot(read(owner, null)));
					try (var statement = unrelated.createStatement()) {
						var denied = registry.createSqlRequired(restored.getRoutinePrivileges().stream()
								.filter(p -> "PROC".equals(p.getObjectName())).findFirst().orElseThrow(), SqlType.GRANT);
						assertThrows(SQLException.class, () -> statement.execute(denied.getFirst().getSqlText()));
					}
				}
			}
		}
	}

	private static List<RoutinePrivilege> read(Connection connection, String objectName) {
		var reader = DialectResolver.getInstance().getDialect(connection).getCatalogReader().getRoutinePrivilegeReader();
		reader.setObjectName(objectName);
		return reader.getAll(connection).stream().filter(p -> "TEST".equals(p.getSchemaName())).toList();
	}

	private static List<String> snapshot(List<RoutinePrivilege> privileges) {
		return privileges.stream().peek(p -> {
			assertEquals("TEST", p.getGrantorName());
		}).map(p -> p.getObjectName() + "/" + p.getPrivilege() + "/" + p.getGranteeName() + "/" + p.isGrantable())
				.sorted().toList();
	}
}
