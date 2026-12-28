/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.edb.oracle;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.edb.oracle.model.EdbOracleMigrationModelExecutor;
import dev.sqlapp.data.db.dialect.postgres.model.PostgresMigrationModelExecutor;
import dev.sqlapp.data.db.dialect.test.postgres.PostgresTransformIntegrationSupport;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;

/**
 * Upstream PostgreSQL with an explicit test-only EPAS JDBC identity. It checks
 * the shared transaction path and the separate ownership; it does not emulate
 * EPAS or its Oracle compatibility settings, which need a real EPAS server.
 */
class EdbOracleTransformIntegrationTest extends PostgresTransformIntegrationSupport {
	private static Object invoke(Object target, Method method, Object[] arguments) throws Throwable {
		try {
			return method.invoke(target, arguments);
		} catch (java.lang.reflect.InvocationTargetException failure) {
			throw failure.getCause();
		}
	}

	@Override
	protected String image() {
		return System.getProperty("sqlapp.test.edb.postgresImage", "postgres:17.9");
	}

	@Override
	protected String productName() {
		return "EDB Postgres Advanced Server";
	}

	@Override
	protected String markerPrefix() {
		return "sqlapp-edb-oracle-transform:1";
	}

	@Override
	protected Connection adaptConnection(Connection nativeConnection) {
		return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Connection.class },
				(proxy, method, args) -> {
					if (method.getName().equals("getMetaData")) {
						var metadata = nativeConnection.getMetaData();
						return Proxy.newProxyInstance(getClass().getClassLoader(),
								new Class<?>[] { DatabaseMetaData.class }, (p, m, a) -> switch (m.getName()) {
								case "getDatabaseProductName" -> productName();
								case "getConnection" -> proxy;
								default -> invoke(metadata, m, a);
								});
					}
					return invoke(nativeConnection, method, args);
				});
	}

	@Override
	protected javax.sql.DataSource dataSource() throws SQLException {
		var source = super.dataSource();
		return (javax.sql.DataSource) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { javax.sql.DataSource.class }, (p, m, a) -> {
					var result = invoke(source, m, a);
					return m.getName().equals("getConnection") ? adaptConnection((Connection) result) : result;
				});
	}

	@Test
	protected void providerAndOwnershipStayDistinctFromOrdinaryPostgres() throws Exception {
		var nativeConnection = connection.unwrap(org.postgresql.jdbc.PgConnection.class);
		assertInstanceOf(EdbOracleMigrationModelExecutor.class, MigrationModelExecutorResolver.resolve(connection));
		var postgres = MigrationModelExecutorResolver.resolve(nativeConnection);
		assertInstanceOf(PostgresMigrationModelExecutor.class, postgres);
		assertFalse(postgres instanceof EdbOracleMigrationModelExecutor);
		var model = declared();
		begin(model).materialize(connection, model, "SELECT 1 AS id, 'kept'::text AS value");
		assertThrows(IllegalArgumentException.class, () -> postgres.validateModels(nativeConnection, List.of(model)));
		assertEquals("kept", scalar("SELECT value FROM " + relation()));
		sql("DROP TABLE " + relation());
		postgres.beginRun(nativeConnection, List.of(model), MigrationModelExecutionSettings.DEFAULT);
		postgres.materialize(nativeConnection, model, "SELECT 2 AS id, 'native'::text AS value");
		assertThrows(IllegalArgumentException.class, () -> begin(model));
		assertEquals("native", scalar("SELECT value FROM " + relation()));
	}
}
