/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oceanbase;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.oceanbase.mysql.model.OceanBaseMySqlMigrationModelExecutor;
import dev.sqlapp.data.db.dialect.test.MySqlFamilyTransformIntegrationSupport;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModel.Materialization;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;

/**
 * MySQL-family Transform scenarios on the shared disposable OceanBase CE
 * observer, in a database owned by this class.
 */
class OceanBaseMySqlTransformIntegrationTest extends MySqlFamilyTransformIntegrationSupport {
	/**
	 * The tenant default omits NO_ZERO_DATE and the other modes Transform requires.
	 */
	private static final String SESSION = "connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true"
			+ "&useServerPrepStmts=true&sessionVariables="
			+ URLEncoder.encode(
					"sql_mode='STRICT_TRANS_TABLES,NO_ZERO_DATE,NO_ZERO_IN_DATE,ERROR_FOR_DIVISION_BY_ZERO,NO_ENGINE_SUBSTITUTION'",
					StandardCharsets.UTF_8);

	/** The database owned by this class. */
	protected String database;

	@BeforeAll
	void start() throws SQLException {
		database = OceanBaseTestServer.createDatabase("sqlapp_obt_");
	}

	@AfterAll
	void stop() throws SQLException {
		OceanBaseTestServer.dropDatabase(database);
	}

	/**
	 * OceanBase 4.2 has no MySQL-compatible temporary tables and no Transform
	 * provider.
	 */
	@BeforeEach
	void requireRelease43() throws SQLException {
		Assumptions.assumeTrue(OceanBaseTestServer.release43(), "Transform needs OceanBase 4.3 or later");
	}

	@Override
	protected int lowerCaseTableNames() {
		return 1;
	}

	@Override
	protected Connection connection() throws SQLException {
		return OceanBaseTestServer.connect(database, SESSION);
	}

	@Override
	protected javax.sql.DataSource dataSource() throws SQLException {
		var source = new com.mysql.cj.jdbc.MysqlDataSource();
		source.setUrl(OceanBaseTestServer.url(database, SESSION));
		source.setUser(OceanBaseTestServer.USER);
		source.setPassword("");
		return source;
	}

	@Test
	void resolvesTheOceanBaseExecutorAndRefusesTheTenantDefaultSqlMode() throws Exception {
		try (var connection = connection()) {
			assertInstanceOf(OceanBaseMySqlMigrationModelExecutor.class,
					MigrationModelExecutorResolver.resolve(connection));
		}
		try (var connection = OceanBaseTestServer.connect(database,
				"connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true")) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var model = model("default_mode_output", Materialization.TABLE);
			assertThrows(IllegalArgumentException.class, () -> executor.validateModels(connection, List.of(model)));
		}
	}

	/**
	 * OceanBase ignores {@code ENGINE=MyISAM} with warning 1286 and keeps the table
	 * InnoDB, so only the foreign-key and query-count parts apply.
	 */
	@Override
	@Test
	protected void preflightRejectsNonInnoDbAndReferencingForeignKeysAndUsesConstantCatalogQueries() throws Exception {
		try (var connection = connection()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			var engine = model("engine_output", Materialization.TABLE);
			executor.materialize(connection, engine, engine.sql());
			sql(connection, "ALTER TABLE engine_output ENGINE=MyISAM");
			assertEquals(1, integer(connection,
					"SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='engine_output' AND ENGINE='InnoDB'"));
			executor.validateModels(connection, List.of(engine));
			var parent = model("fk_output", Materialization.TABLE);
			executor.materialize(connection, parent, parent.sql());
			sql(connection, "CREATE TABLE fk_child(id INT) ENGINE=InnoDB");
			sql(connection,
					"ALTER TABLE fk_child ADD CONSTRAINT fk_transform FOREIGN KEY(id) REFERENCES fk_output(id)");
			assertThrows(IllegalArgumentException.class, () -> executor.validateModels(connection, List.of(parent)));
			var count = new java.util.concurrent.atomic.AtomicInteger();
			Connection counted = (Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { Connection.class }, (proxy, method, args) -> {
						if (method.getName().equals("prepareStatement") && args[0].toString().startsWith("SELECT")
								&& args[0].toString().contains("INFORMATION_SCHEMA."))
							count.incrementAndGet();
						try {
							return method.invoke(connection, args);
						} catch (java.lang.reflect.InvocationTargetException e) {
							throw e.getCause();
						}
					});
			var models = java.util.stream.IntStream.range(0, 8)
					.mapToObj(i -> new MigrationModel("batch_" + i, "SELECT 1 AS id", Materialization.TABLE)).toList();
			executor.validateModels(counted, models);
			for (var model : models)
				executor.materialize(counted, model, model.sql());
			assertEquals(7, count.get());
		}
	}
}
