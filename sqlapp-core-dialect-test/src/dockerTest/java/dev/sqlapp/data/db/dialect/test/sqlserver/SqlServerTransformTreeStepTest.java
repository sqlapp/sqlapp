/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sqlserver;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.mssqlserver.MSSQLServerContainer;

import dev.sqlapp.data.db.command.migration.model.MigrationModelRunner;
import dev.sqlapp.data.db.dialect.sqlserver.model.SqlServerMigrationModelExecutor;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelPlan;
import dev.sqlapp.data.schemas.migration.MigrationModelSource;
import dev.sqlapp.data.schemas.migration.MigrationTransformPlan;
import dev.sqlapp.data.schemas.migration.MigrationTreeStep;
import dev.sqlapp.data.schemas.migration.MigrationTreeStep.Replacement;
import dev.sqlapp.data.schemas.migration.MigrationTreeStep.TableName;
import dev.sqlapp.jdbc.sql.JdbcTreeDataExecutionResult.TransactionOutcome;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;

/**
 * Tree steps (Transform delivery 2) on SQL Server 2022 through the Runner. Each
 * test works in its own schema of the database {@code sqlapp_tree}, which it
 * empties and drops afterwards.
 */
class SqlServerTransformTreeStepTest {
	private static final String IMAGE = "mcr.microsoft.com/mssql/server:2022-CU20-ubuntu-22.04";
	private static final String DATABASE = "sqlapp_tree";

	private static final MSSQLServerContainer SQL_SERVER = ReusableTestcontainers
			.configure(new MSSQLServerContainer(IMAGE).acceptLicense());

	private String schema;

	@BeforeAll
	static void startContainer() throws SQLException {
		ReusableTestcontainers.start(SQL_SERVER);
		try (Connection connection = SQL_SERVER.createConnection(""); var statement = connection.createStatement()) {
			statement.execute("IF DB_ID(N'" + DATABASE + "') IS NULL CREATE DATABASE " + DATABASE);
		}
	}

	@AfterAll
	static void stopContainer() {
		ReusableTestcontainers.stop(SQL_SERVER);
	}

	private static Connection connect() throws SQLException {
		return DriverManager.getConnection(SQL_SERVER.getJdbcUrl() + ";databaseName=" + DATABASE,
				SQL_SERVER.getUsername(), SQL_SERVER.getPassword());
	}

	@BeforeEach
	void createTables() throws Exception {
		schema = "tree_" + UUID.randomUUID().toString().replace("-", "");
		sql("CREATE SCHEMA " + schema);
		sql("CREATE TABLE " + schema + ".raw(id int PRIMARY KEY, value int)");
		sql("INSERT INTO " + schema + ".raw VALUES (1,10),(2,20)");
		sql("CREATE TABLE " + schema + ".orders(id int PRIMARY KEY, total int)");
		sql("CREATE TABLE " + schema + ".order_lines(order_id int REFERENCES " + schema
				+ ".orders(id), line int, amount int, PRIMARY KEY(order_id, line))");
	}

	@AfterEach
	void dropSchema() throws Exception {
		sql("DECLARE @sql nvarchar(max)=N'';"
				+ " SELECT @sql+=N'DROP SECURITY POLICY '+QUOTENAME(SCHEMA_NAME(schema_id))+N'.'+QUOTENAME(name)+N';'"
				+ " FROM sys.security_policies WHERE SCHEMA_NAME(schema_id)=N'" + schema + "';"
				+ " SELECT @sql+=N'ALTER TABLE '+QUOTENAME(SCHEMA_NAME(t.schema_id))+N'.'+QUOTENAME(t.name)"
				+ "+N' DROP CONSTRAINT '+QUOTENAME(k.name)+N';' FROM sys.foreign_keys k"
				+ " JOIN sys.tables t ON t.object_id=k.parent_object_id WHERE SCHEMA_NAME(t.schema_id)=N'" + schema
				+ "';"
				+ " SELECT @sql+=N'DROP '+CASE o.type WHEN 'V' THEN N'VIEW ' WHEN 'U' THEN N'TABLE ' ELSE N'FUNCTION ' END"
				+ "+QUOTENAME(SCHEMA_NAME(o.schema_id))+N'.'+QUOTENAME(o.name)+N';' FROM sys.objects o"
				+ " WHERE SCHEMA_NAME(o.schema_id)=N'" + schema + "' AND o.type IN ('V','U','IF','FN','TF')"
				+ " ORDER BY CASE o.type WHEN 'V' THEN 0 WHEN 'U' THEN 1 ELSE 2 END;" + " EXEC(@sql); DROP SCHEMA "
				+ schema);
	}

	private void sql(String sql) throws Exception {
		try (var connection = connect(); var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	private Object scalar(String sql) throws Exception {
		try (var connection = connect();
				var statement = connection.createStatement();
				var rows = statement.executeQuery(sql)) {
			rows.next();
			return rows.getObject(1);
		}
	}

	private List<Table> tables() throws Exception {
		try (var connection = connect()) {
			var read = SchemaUtils.getSchema(connection, schema, "orders", "order_lines").orElseThrow();
			return List.of(read.getTables().get("orders"), read.getTables().get("order_lines"));
		}
	}

	/** Explodes every source row into one order with two lines. */
	private MigrationTreeStep step(Replacement replacement, int failAt) throws Exception {
		var tables = tables();
		Table orders = tables.get(0), lines = tables.get(1);
		return new MigrationTreeStep("explode", "1", List.of("input"),
				List.of(TableName.of(schema, "orders"), TableName.of(schema, "order_lines")), replacement, tables,
				(session, context) -> {
					try (var statement = context.connection().createStatement();
							var rows = statement.executeQuery(
									"SELECT id, value FROM " + context.relation("input") + " ORDER BY id")) {
						while (rows.next()) {
							int id = rows.getInt(1), value = rows.getInt(2);
							if (id == failAt)
								throw new IllegalStateException("business failure at " + id);
							var order = session.newRow(orders);
							order.put("id", id);
							order.put("total", value * 2);
							order.insert();
							for (int line = 1; line <= 2; line++) {
								var child = session.newRow(lines);
								child.put("order_id", id);
								child.put("line", line);
								child.put("amount", value);
								child.insert();
							}
						}
					}
				});
	}

	private MigrationTransformPlan plan(MigrationTreeStep step, String summary) {
		var models = MigrationModelPlan.of(
				List.of(new MigrationModel("input", schema, "SELECT id, value FROM " + schema + ".raw",
						MigrationModel.Materialization.VIEW, Map.of()),
						new MigrationModel("summary", schema, summary, MigrationModel.Materialization.TABLE, Map.of())),
				List.of(MigrationModelSource.table("lines", schema, "order_lines")));
		return MigrationTransformPlan.of(models, List.of(step));
	}

	private MigrationTransformPlan plan(MigrationTreeStep step) {
		return plan(step, "SELECT SUM(amount) AS amount FROM /*$source('lines')*/x");
	}

	private MigrationModelRunner.Result run(MigrationTransformPlan plan) throws Exception {
		try (var connection = connect()) {
			return MigrationModelRunner.run(connection, plan, MigrationModelRunner.Options.DEFAULT);
		}
	}

	@Test
	void resolvesTheSqlServerExecutorWithTreeSteps() throws Exception {
		try (var connection = connect()) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			assertInstanceOf(SqlServerMigrationModelExecutor.class, executor);
			assertTrue(executor.supportsTreeSteps());
		}
	}

	@Test
	void stepRunsBetweenModelsInOneTransactionAndReplacesItsTables() throws Exception {
		var plan = plan(step(Replacement.REPLACE, -1));
		assertEquals(List.of("input", "explode", "summary"),
				plan.nodes().stream().map(MigrationTransformPlan.Node::name).toList());
		for (int run = 0; run < 2; run++) {
			var result = run(plan);
			assertTrue(result.isSuccess(), result.failures().toString());
			var step = result.models().get(1);
			assertTrue(step.isTreeStep());
			assertNotNull(step.tree());
			// Rows do not accumulate across runs; children are deleted first.
			assertEquals(2, scalar("SELECT COUNT(*) FROM " + schema + ".orders"));
			assertEquals(4, scalar("SELECT COUNT(*) FROM " + schema + ".order_lines"));
			assertEquals(60, scalar("SELECT amount FROM " + schema + ".summary"));
		}
		// A later failure rolls back the step's rows and the models together.
		sql("UPDATE " + schema + ".raw SET value = value + 1");
		var result = run(plan(step(Replacement.REPLACE, 2)));
		assertFalse(result.isSuccess());
		assertEquals(MigrationModelRunner.Status.FAILED, result.models().get(1).status());
		assertEquals(MigrationModelRunner.Status.SKIPPED, result.models().get(2).status());
		assertEquals(20, scalar("SELECT total FROM " + schema + ".orders WHERE id = 1"));
		assertEquals(60, scalar("SELECT amount FROM " + schema + ".summary"));
		assertEquals(0, scalar("SELECT @@TRANCOUNT"));
	}

	@Test
	void rolledBackStepKeepsItsTreeEvidence() throws Exception {
		var result = run(plan(step(Replacement.REPLACE, -1), "SELECT missing_column FROM /*$source('lines')*/x"));
		assertFalse(result.isSuccess());
		var step = result.models().get(1);
		assertEquals("explode", step.name());
		assertEquals(MigrationModelRunner.Status.ROLLED_BACK, step.status());
		assertNotNull(step.tree(), "the step's evidence must survive the rollback");
		assertTrue(step.tree().successful());
		assertEquals(TransactionOutcome.PENDING, step.tree().remainingTransaction());
		assertFalse(step.tree().operations().isEmpty());
		assertEquals(MigrationModelRunner.Status.FAILED, result.models().get(2).status());
		assertEquals(0, scalar("SELECT COUNT(*) FROM " + schema + ".orders"));
		assertNull(scalar("SELECT OBJECT_ID(N'" + schema + ".input')"));
	}

	@Test
	void appendKeepsRowsAndReplaceRefusesDeletesThatReachOtherTables() throws Exception {
		sql("INSERT INTO " + schema + ".orders VALUES (9, 0)");
		assertTrue(run(plan(step(Replacement.APPEND, -1))).isSuccess());
		assertEquals(3, scalar("SELECT COUNT(*) FROM " + schema + ".orders"));
		sql("DELETE FROM " + schema + ".order_lines");
		sql("DELETE FROM " + schema + ".orders WHERE id <> 9");

		record Case(String reason, List<String> setup, List<String> undo) {
		}
		for (var change : List.of(
				new Case("foreign key",
						List.of("CREATE TABLE %1$s.audit(order_id int REFERENCES %1$s.orders(id) ON DELETE CASCADE)"),
						List.of("DROP TABLE %1$s.audit")),
				new Case("trigger t on", List.of("CREATE TRIGGER %1$s.t ON %1$s.orders AFTER DELETE AS SET NOCOUNT ON"),
						List.of("DROP TRIGGER %1$s.t")),
				new Case("security policy", List.of(
						"CREATE FUNCTION %1$s.visible(@id int) RETURNS TABLE WITH SCHEMABINDING AS RETURN SELECT 1 AS ok WHERE @id > 0",
						"CREATE SECURITY POLICY %1$s.policy ADD FILTER PREDICATE %1$s.visible(order_id) ON %1$s.order_lines"),
						List.of("DROP SECURITY POLICY %1$s.policy", "DROP FUNCTION %1$s.visible")),
				new Case("form a cycle", List.of("ALTER TABLE %1$s.orders ADD line_ref int",
						"ALTER TABLE %1$s.orders ADD CONSTRAINT back FOREIGN KEY (id, line_ref) REFERENCES %1$s.order_lines(order_id, line)"),
						List.of("ALTER TABLE %1$s.orders DROP CONSTRAINT back",
								"ALTER TABLE %1$s.orders DROP COLUMN line_ref")))) {
			for (String setup : change.setup())
				sql(setup.formatted(schema));
			var failure = assertThrows(IllegalArgumentException.class, () -> run(plan(step(Replacement.REPLACE, -1))));
			assertTrue(failure.getMessage().contains("nothing was changed")
					&& failure.getMessage().contains(change.reason()), failure.getMessage());
			assertEquals(1, scalar("SELECT COUNT(*) FROM " + schema + ".orders"));
			for (String undo : change.undo())
				sql(undo.formatted(schema));
		}
		assertTrue(run(plan(step(Replacement.REPLACE, -1))).isSuccess());
		assertEquals(2, scalar("SELECT COUNT(*) FROM " + schema + ".orders"));
	}

	@Test
	void stepTablesAreLockedWithTheModelOutputsBeforeAnyChange() throws Exception {
		var plan = plan(step(Replacement.REPLACE, -1));
		try (Connection holder = connect()) {
			holder.setAutoCommit(false);
			try (var statement = holder.createStatement()) {
				statement.execute("SELECT TOP(1) 1 FROM " + schema + ".order_lines WITH(TABLOCKX,HOLDLOCK)");
			}
			var quick = new MigrationModelExecutionSettings(MigrationModelExecutionSettings.Replacement.AUTO,
					Duration.ofMillis(200));
			try (var connection = connect()) {
				assertThrows(SQLException.class, () -> MigrationModelRunner.run(connection, plan,
						new MigrationModelRunner.Options(false, List.of(), quick, null)));
			}
			holder.rollback();
		}
		assertNull(scalar("SELECT OBJECT_ID(N'" + schema + ".summary')"));
		assertNull(scalar("SELECT OBJECT_ID(N'" + schema + ".input')"));
		assertEquals(0, scalar("SELECT COUNT(*) FROM " + schema + ".orders"));
	}

	@Test
	void refusesMissingTablesAndModelOutputsBeforeAnyChange() throws Exception {
		var tables = tables();
		var missing = new MigrationTreeStep("missing", "1", List.of(), List.of(TableName.of(schema, "absent")),
				Replacement.APPEND, tables, (s, c) -> {
				});
		var failure = assertThrows(IllegalArgumentException.class, () -> {
			try (var connection = connect()) {
				connection.setAutoCommit(false);
				try {
					var executor = MigrationModelExecutorResolver.resolve(connection);
					executor.beginRun(connection, List.of(), List.of(missing), MigrationModelExecutionSettings.DEFAULT);
				} finally {
					connection.rollback();
				}
			}
		});
		assertTrue(failure.getMessage().contains("does not exist"), failure.getMessage());
		// A step that writes the output of a model of the same run, in another case.
		var model = new MigrationModel("made", schema, "SELECT 1 AS id, 2 AS total",
				MigrationModel.Materialization.TABLE, Map.of());
		assertTrue(run(MigrationTransformPlan.of(MigrationModelPlan.of(List.of(model), List.of()), List.of()))
				.isSuccess());
		var writer = new MigrationTreeStep("writer", "1", List.of(), List.of(TableName.of(schema, "MADE")),
				Replacement.APPEND, tables, (s, c) -> {
				});
		var twice = assertThrows(IllegalArgumentException.class, () -> {
			try (var connection = connect()) {
				connection.setAutoCommit(false);
				try {
					var executor = MigrationModelExecutorResolver.resolve(connection);
					executor.beginRun(connection, List.of(model), List.of(writer),
							MigrationModelExecutionSettings.DEFAULT);
				} finally {
					connection.rollback();
				}
			}
		});
		assertTrue(twice.getMessage().contains("one writer"), twice.getMessage());
	}
}
