/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.alloydb;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import dev.sqlapp.data.db.command.migration.model.MigrationModelRunner;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.alloydb.model.AlloyDBMigrationModelExecutor;
import dev.sqlapp.data.db.dialect.postgres.model.PostgresMigrationModelExecutor;
import dev.sqlapp.data.db.dialect.test.postgres.PostgresTransformIntegrationSupport;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelColumn;
import dev.sqlapp.data.schemas.migration.MigrationModelPlan;
import dev.sqlapp.data.schemas.migration.MigrationModelSource;
import dev.sqlapp.data.schemas.migration.MigrationTransformPlan;
import dev.sqlapp.data.schemas.migration.MigrationTreeStep;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;

/**
 * Official Omni engines with real automatic identification; no product-name
 * wrapper.
 */
abstract class AlloyDBTransformIntegrationSupport extends PostgresTransformIntegrationSupport {
	@Override
	protected String productName() {
		return "AlloyDB";
	}

	@Override
	protected String markerPrefix() {
		return "sqlapp-alloydb-transform:1";
	}

	@Override
	protected PostgreSQLContainer newContainer() {
		return new PostgreSQLContainer(DockerImageName.parse(image()).asCompatibleSubstituteFor("postgres"))
				.withSharedMemorySize(256L * 1024 * 1024).withStartupTimeout(Duration.ofMinutes(3));
	}

	private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
		try {
			return method.invoke(target, args);
		} catch (java.lang.reflect.InvocationTargetException failure) {
			throw failure.getCause();
		}
	}

	@Test
	protected void identifiesRealOmniAndDoesNotChangeColumnarConfiguration() throws Exception {
		assertEquals("AlloyDB", DialectResolver.getInstance().getDialect(connection).getProductName());
		assertInstanceOf(AlloyDBMigrationModelExecutor.class, MigrationModelExecutorResolver.resolve(connection));
		Object setting = scalar("SELECT current_setting('google_columnar_engine.enabled')");
		var model = declared();
		begin(model).materialize(connection, model, "SELECT 1 AS id, 'kept'::text AS value");
		assertEquals(setting, scalar("SELECT current_setting('google_columnar_engine.enabled')"));
		assertEquals("AlloyDB", begin(model).transactionEvidence(connection).product());
	}

	@Test
	protected void ownershipCannotCrossPostgresAuroraAndAlloyDBProviders() throws Exception {
		int major = connection.getMetaData().getDatabaseMajorVersion();
		var postgres = new PostgresMigrationModelExecutor(
				DialectResolver.getInstance().getDialect("PostgreSQL", major, 0, null));
		var aurora = MigrationModelExecutorResolver
				.resolve(DialectResolver.getInstance().getDialect("aurora-postgresql", major, 0, null));
		var model = declared();
		begin(model).materialize(connection, model, "SELECT 1 AS id, 'omni'::text AS value");
		assertThrows(IllegalArgumentException.class, () -> postgres.validateModels(connection, List.of(model)));
		assertThrows(IllegalArgumentException.class, () -> aurora.validateModels(connection, List.of(model)));
		assertEquals("omni", scalar("SELECT value FROM " + relation()));
		for (var foreign : List.of(postgres, aurora)) {
			sql("DROP TABLE " + relation());
			foreign.beginRun(connection, List.of(model), MigrationModelExecutionSettings.DEFAULT);
			foreign.materialize(connection, model, "SELECT 2 AS id, 'foreign'::text AS value");
			assertThrows(IllegalArgumentException.class, () -> begin(model));
			assertEquals("foreign", scalar("SELECT value FROM " + relation()));
		}
	}

	@Test
	protected void rejectsReadOnlyTransactionsBeforeLocksAndOutputCreation() throws Exception {
		connection.rollback();
		sql("SET TRANSACTION READ ONLY");
		var executor = MigrationModelExecutorResolver.resolve(connection);
		assertThrows(IllegalArgumentException.class,
				() -> executor.beginRun(connection, List.of(declared()), MigrationModelExecutionSettings.DEFAULT));
		assertEquals("on", scalar("SHOW transaction_read_only"));
		assertNull(scalar("SELECT to_regnamespace('" + schema + "')"));
	}

	@Test
	protected void rechecksReaderStatusAfterBeginRunWithoutCreatingStages() throws Exception {
		var reader = new AtomicBoolean();
		Connection switched = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { Connection.class }, (p, m, a) -> {
					if (m.getName().equals("createStatement")) {
						var statement = connection.createStatement();
						return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Statement.class },
								(sp, sm, sa) -> {
									if (sm.getName().equals("executeQuery")
											&& sa[0].toString().startsWith("SELECT pg_catalog.pg_is_in_recovery()")
											&& reader.get())
										return statement.executeQuery("SELECT true, 'off'");
									return invoke(statement, sm, sa);
								});
					}
					return invoke(connection, m, a);
				});
		var model = declared();
		var executor = MigrationModelExecutorResolver.resolve(switched);
		executor.beginRun(switched, List.of(model), MigrationModelExecutionSettings.DEFAULT);
		reader.set(true);
		assertThrows(IllegalArgumentException.class,
				() -> executor.materialize(switched, model, "SELECT 1 AS id, 'x' AS value"));
		assertNull(scalar("SELECT to_regnamespace('" + schema + "')"));
		noStage();
	}

	// ------------------------------------------------- structural rebuild

	private static final MigrationModelExecutionSettings REBUILD = new MigrationModelExecutionSettings(
			MigrationModelExecutionSettings.Replacement.AUTO, null, true);

	private MigrationModel named(String name, MigrationModel.Materialization kind, String... columns) {
		var declared = java.util.Arrays.stream(columns)
				.map(c -> new MigrationModelColumn(c, DataType.INT, null, null, true)).toList();
		return new MigrationModel(name, schema, "SELECT 1", kind, Map.of(), declared,
				columns.length == 0 ? List.of() : List.of(columns[0]));
	}

	/** Reviews and begins a run with structural rebuilds, as the Runner does. */
	private PostgresMigrationModelExecutor rebuild(List<String> review, MigrationModel... models) throws SQLException {
		var executor = (PostgresMigrationModelExecutor) MigrationModelExecutorResolver.resolve(connection);
		review.addAll(executor.reviewModels(connection, List.of(models), REBUILD));
		executor.beginRun(connection, List.of(models), REBUILD);
		return executor;
	}

	@Test
	protected void rebuildsChangedTablesAndKindsAndRollsTheDropsBackWithTheRun() throws Exception {
		var a = named("a", MigrationModel.Materialization.TABLE, "id");
		var v = named("v", MigrationModel.Materialization.VIEW);
		var executor = begin(a, v);
		executor.materialize(connection, a, "SELECT 1 AS id");
		executor.materialize(connection, v, "SELECT * FROM " + schema + ".a");
		sql("CREATE INDEX a_extra ON " + schema + ".a (id)");
		commit();

		// Without the option the changed declaration is refused before any change.
		var a2 = named("a", MigrationModel.Materialization.TABLE, "id", "extra");
		var refused = assertThrows(IllegalArgumentException.class, () -> begin(a2, v));
		assertTrue(refused.getMessage().contains("rebuildStructure"), refused.getMessage());
		connection.rollback();

		// A later failure rolls the DROP and CREATE back with the run.
		List<String> review = new ArrayList<>();
		var failing = rebuild(review, a2, v);
		assertEquals(1, review.size(), review.toString());
		assertTrue(review.get(0).contains("a_extra"), review.get(0));
		failing.materialize(connection, a2, "SELECT 2 AS id, 3 AS extra");
		assertNull(scalar("SELECT to_regclass('" + schema + ".v')"));
		assertThrows(SQLException.class,
				() -> failing.materialize(connection, v, "SELECT missing FROM " + schema + ".a"));
		connection.rollback();
		assertEquals(1, scalar("SELECT id FROM " + schema + ".v"));
		assertEquals(1L,
				scalar("SELECT count(*) FROM pg_indexes WHERE schemaname='" + schema + "' AND indexname='a_extra'"));

		executor = rebuild(new ArrayList<>(), a2, v);
		executor.materialize(connection, a2, "SELECT 2 AS id, 3 AS extra");
		assertTrue(executor.buildNote(a2).startsWith("rebuilt "), executor.buildNote(a2));
		executor.materialize(connection, v, "SELECT * FROM " + schema + ".a");
		commit();
		assertEquals(3, scalar("SELECT extra FROM " + schema + ".v"));
		assertTrue(((String) scalar("SELECT obj_description('" + schema + ".a'::regclass, 'pg_class')"))
				.startsWith(markerPrefix()));

		// VIEW v becomes a TABLE.
		var table = named("v", MigrationModel.Materialization.TABLE);
		executor = rebuild(new ArrayList<>(), a2, table);
		executor.materialize(connection, a2, "SELECT 2 AS id, 3 AS extra");
		executor.materialize(connection, table, "SELECT id FROM " + schema + ".a");
		commit();
		assertEquals("r", scalar("SELECT relkind::text FROM pg_class WHERE oid='" + schema + ".v'::regclass"));
		assertEquals(2, scalar("SELECT id FROM " + schema + ".v"));
		noStage();
	}

	// ------------------------------------------------------- tree steps

	@Test
	protected void treeStepRunsBetweenModelsInTheRunnerTransaction() throws Exception {
		sql("CREATE SCHEMA " + schema);
		sql("CREATE TABLE " + schema + ".raw(id integer primary key, value integer)");
		sql("INSERT INTO " + schema + ".raw VALUES (1,10),(2,20)");
		sql("CREATE TABLE " + schema + ".orders(id integer primary key, total integer)");
		commit();
		Table orders = SchemaUtils.getSchema(connection, schema, "orders").orElseThrow().getTables().get("orders");
		connection.rollback();
		IntFunction<MigrationTransformPlan> plan = failAt -> {
			var step = new MigrationTreeStep("double", "1", List.of("input"),
					List.of(MigrationTreeStep.TableName.of(schema, "orders")), MigrationTreeStep.Replacement.REPLACE,
					List.of(orders), (session, context) -> {
						try (var statement = context.connection().createStatement();
								var rows = statement.executeQuery(
										"SELECT id, value FROM " + context.relation("input") + " ORDER BY id")) {
							while (rows.next()) {
								if (rows.getInt(1) == failAt)
									throw new IllegalStateException("business failure at " + failAt);
								var order = session.newRow(orders);
								order.put("id", rows.getInt(1));
								order.put("total", rows.getInt(2) * 2);
								order.insert();
							}
						}
					});
			var models = MigrationModelPlan.of(List.of(
					new MigrationModel("input", schema, "SELECT id, value FROM " + schema + ".raw",
							MigrationModel.Materialization.VIEW, Map.of()),
					new MigrationModel("summary", schema, "SELECT sum(total) AS total FROM /*$source('orders')*/x",
							MigrationModel.Materialization.TABLE, Map.of())),
					List.of(MigrationModelSource.table("orders", schema, "orders")));
			return MigrationTransformPlan.of(models, List.of(step));
		};
		for (int run = 0; run < 2; run++) {
			try (var target = dataSource().getConnection()) {
				var result = MigrationModelRunner.run(target, plan.apply(-1), MigrationModelRunner.Options.DEFAULT);
				assertTrue(result.isSuccess(), result.failures().toString());
				assertTrue(result.models().get(1).isTreeStep());
			}
			// REPLACE: rows do not accumulate across runs.
			assertEquals(2L, scalar("SELECT count(*) FROM " + schema + ".orders"));
			assertEquals("60", scalar("SELECT total FROM " + schema + ".summary").toString());
			// Release the read locks before the next run replaces the rows.
			connection.rollback();
		}
		// A failing step rolls back its rows and the models with the run.
		sql("UPDATE " + schema + ".raw SET value = value + 1");
		commit();
		try (var target = dataSource().getConnection()) {
			var result = MigrationModelRunner.run(target, plan.apply(2), MigrationModelRunner.Options.DEFAULT);
			assertFalse(result.isSuccess());
			assertEquals(MigrationModelRunner.Status.FAILED, result.models().get(1).status());
			assertEquals(MigrationModelRunner.Status.SKIPPED, result.models().get(2).status());
		}
		assertEquals(20, scalar("SELECT total FROM " + schema + ".orders WHERE id = 1"));
		assertEquals("60", scalar("SELECT total FROM " + schema + ".summary").toString());
	}
}
