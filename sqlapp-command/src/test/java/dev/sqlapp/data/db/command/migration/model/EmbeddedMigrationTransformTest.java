/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.migration.model;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModel.Materialization;
import dev.sqlapp.data.schemas.migration.MigrationModelColumn;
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
 * Structural rebuilds and tree steps through the Runner on the embedded engines,
 * in private temporary database files.
 */
class EmbeddedMigrationTransformTest {
	enum Engine {
		SQLITE("jdbc:sqlite:"), DUCKDB("jdbc:duckdb:");

		final String prefix;

		Engine(String prefix) {
			this.prefix = prefix;
		}
	}

	private static final MigrationModelExecutionSettings REBUILD = new MigrationModelExecutionSettings(
			MigrationModelExecutionSettings.Replacement.AUTO, null, true);

	@TempDir
	Path directory;

	private String url(Engine engine) {
		return engine.prefix + directory.resolve("work.db");
	}

	private Connection open(Engine engine) throws Exception {
		return DriverManager.getConnection(url(engine));
	}

	private static void sql(Connection connection, String... texts) throws Exception {
		try (var statement = connection.createStatement()) {
			for (String text : texts)
				statement.execute(text);
		}
	}

	private static List<String> rows(Connection connection, String sql) throws Exception {
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
			var result = new ArrayList<String>();
			while (rows.next()) {
				var row = new ArrayList<String>();
				for (int i = 1; i <= rows.getMetaData().getColumnCount(); i++)
					row.add(rows.getString(i));
				result.add(String.join("|", row));
			}
			return result;
		}
	}

	private static MigrationModelRunner.Options options(MigrationModelExecutionSettings settings, boolean refresh) {
		return new MigrationModelRunner.Options(refresh, List.of(), settings, null);
	}

	private static MigrationModelRunner.Result run(Connection connection, MigrationModelExecutionSettings settings,
			MigrationModel... models) throws Exception {
		return run(connection, MigrationModelPlan.of(List.of(models), List.of()), options(settings, false));
	}

	private static MigrationModelRunner.Result run(Connection connection, MigrationModelPlan plan,
			MigrationModelRunner.Options options) throws Exception {
		return MigrationModelRunner.run(connection, plan, plan.models(), options);
	}

	private static MigrationModel fact(String sql, DataType amount) {
		return new MigrationModel("fact", null, sql, Materialization.TABLE, Map.of(),
				List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
						new MigrationModelColumn("amount", amount,
								amount == DataType.VARCHAR ? 9L : null, null, false)),
				List.of("id"));
	}

	private static MigrationModel view(String name, String sql) {
		return new MigrationModel(name, sql, Materialization.VIEW);
	}

	// Structural rebuild

	@ParameterizedTest
	@EnumSource
	void rebuildsATableViewTableChainAndReportsLosses(Engine engine) throws Exception {
		var summary = view("summary", "SELECT sum(amount) AS total FROM /*$ref*/fact");
		var last = new MigrationModel("last", "SELECT total + 1 AS total FROM /*$ref*/summary", Materialization.TABLE);
		try (var c = open(engine)) {
			assertTrue(run(c, MigrationModelExecutionSettings.DEFAULT,
					fact("SELECT 1 AS id, 10 AS amount", DataType.INT), summary, last).isSuccess());
			sql(c, "CREATE INDEX fact_amount ON fact(amount)");
			var changed = MigrationModelPlan.of(
					List.of(fact("SELECT 1 AS id, 'x' AS amount", DataType.VARCHAR),
							view("summary", "SELECT count(amount) AS total FROM /*$ref*/fact"), last), List.of());
			var review = MigrationModelRunner.review(c, changed.models(), REBUILD);
			assertEquals(1, review.size(), review.toString());
			assertTrue(review.getFirst().contains("summary") && review.getFirst().contains("index fact_amount"),
					review.toString());
			assertEquals(List.of("11"), rows(c, "SELECT total FROM last"), "a review changes nothing");
			var result = run(c, changed, options(REBUILD, false));
			assertTrue(result.isSuccess(), result.failures().toString());
			String note = result.models().getFirst().message();
			assertTrue(note.startsWith("rebuilt ") && note.contains("index fact_amount"), note);
			// On DuckDB the undeclared table follows the type of count().
			String lastNote = result.models().get(2).message();
			assertTrue(engine == Engine.DUCKDB ? lastNote.startsWith("rebuilt ") : lastNote == null, lastNote);
			assertEquals(List.of("1|x"), rows(c, "SELECT id, amount FROM fact"));
			assertEquals(List.of("2"), rows(c, "SELECT total FROM last"));
			// Nothing is left to rebuild.
			assertEquals(List.of(), MigrationModelRunner.review(c, changed.models(), REBUILD));
			var again = run(c, changed, options(REBUILD, false));
			assertTrue(again.isSuccess());
			assertNull(again.models().getFirst().message());
		}
	}

	@ParameterizedTest
	@EnumSource
	void rebuildsChangedKindsBothWays(Engine engine) throws Exception {
		try (var c = open(engine)) {
			var table = new MigrationModel("item", "SELECT 1 AS id", Materialization.TABLE);
			assertTrue(run(c, REBUILD, view("item", "SELECT 1 AS id")).isSuccess());
			for (var model : List.of(table, view("item", "SELECT 2 AS id"), table)) {
				var result = run(c, REBUILD, model);
				assertTrue(result.isSuccess(), result.failures().toString());
				assertTrue(result.models().getFirst().message().contains("kind changed"));
			}
			assertEquals(List.of("1"), rows(c, "SELECT id FROM item"));
		}
	}

	@ParameterizedTest
	@EnumSource
	void aRebuildPassesUnselectedViewsThatStillWork(Engine engine) throws Exception {
		try (var c = open(engine)) {
			assertTrue(run(c, REBUILD, fact("SELECT 1 AS id, 10 AS amount", DataType.INT)).isSuccess());
			// "same" only has a column of that name; "near" and "far" keep working.
			sql(c, "CREATE VIEW same AS SELECT 1 AS fact", "CREATE VIEW near AS SELECT * FROM \"fact\"",
					"CREATE VIEW far AS SELECT amount FROM near", "CREATE TEMP VIEW mine AS SELECT id FROM fact");
			var changed = fact("SELECT 1 AS id, 'x' AS amount", DataType.VARCHAR);
			var review = MigrationModelRunner.review(c, List.of(changed), REBUILD).getFirst();
			assertTrue(review.contains(engine == Engine.SQLITE ? "fails if it breaks [view" : "may affect [view")
					&& review.contains("near") && review.contains("far") && review.contains("mine"), review);
			var result = run(c, REBUILD, changed);
			assertTrue(result.isSuccess(), result.failures().toString());
			assertEquals(engine == Engine.DUCKDB,
					result.models().getFirst().message().contains("may affect [view"));
			assertEquals(List.of("1"), rows(c, "SELECT * FROM same"));
			if (engine == Engine.SQLITE)
				assertEquals(List.of("x"), rows(c, "SELECT amount FROM far"));
		}
	}

	@Test
	void sqliteRollsBackARebuildThatBreaksAnUnselectedView() throws Exception {
		try (var c = open(Engine.SQLITE)) {
			var one = new MigrationModel("plain", "SELECT 1 AS id", Materialization.TABLE);
			var two = new MigrationModel("plain", "SELECT 2 AS other", Materialization.TABLE);
			assertTrue(run(c, REBUILD, one).isSuccess());
			sql(c, "CREATE VIEW reader AS SELECT id FROM plain", "CREATE VIEW broken AS SELECT gone FROM plain");
			var failed = run(c, REBUILD, two);
			assertFalse(failed.isSuccess());
			String message = failed.failures().toString();
			assertTrue(message.contains("reader") && !message.contains("broken"), message);
			assertEquals(List.of("1"), rows(c, "SELECT id FROM reader"));
			sql(c, "DROP VIEW reader");
			// A view that did not work before does not stop the rebuild.
			assertTrue(run(c, REBUILD, two).isSuccess());
		}
	}

	@Test
	void sqliteChecksViewsAfterEveryModelIsBuilt() throws Exception {
		try (var c = open(Engine.SQLITE)) {
			var middle = view("middle", "SELECT id AS n FROM /*$ref*/plain");
			assertTrue(run(c, REBUILD, new MigrationModel("plain", "SELECT 1 AS id", Materialization.TABLE), middle)
					.isSuccess());
			sql(c, "CREATE VIEW outside AS SELECT n FROM middle");
			// "outside" is unreadable until "middle" follows the renamed column.
			var result = run(c, REBUILD, new MigrationModel("plain", "SELECT 2 AS other", Materialization.TABLE),
					view("middle", "SELECT other AS n FROM /*$ref*/plain"));
			assertTrue(result.isSuccess(), result.failures().toString());
			assertEquals(List.of("2"), rows(c, "SELECT n FROM outside"));
		}
	}

	@ParameterizedTest
	@EnumSource
	void aLaterFailureRestoresTheRebuiltOutput(Engine engine) throws Exception {
		try (var c = open(engine)) {
			assertTrue(run(c, REBUILD, fact("SELECT 1 AS id, 10 AS amount", DataType.INT)).isSuccess());
			sql(c, "CREATE INDEX fact_amount ON fact(amount)");
			var result = run(c, REBUILD, fact("SELECT 1 AS id, 'x' AS amount", DataType.VARCHAR),
					view("broken", "SELECT missing FROM /*$ref*/fact"));
			assertFalse(result.isSuccess());
			assertEquals(MigrationModelRunner.Status.ROLLED_BACK, result.models().getFirst().status());
			assertEquals(List.of("10"), rows(c, "SELECT amount FROM fact"));
			sql(c, "DROP INDEX fact_amount");
			assertTrue(run(c, REBUILD, fact("SELECT 1 AS id, 11 AS amount", DataType.INT)).isSuccess());
		}
	}

	@ParameterizedTest
	@EnumSource
	void anIncrementalModelNeedsFullRefreshForARebuild(Engine engine) throws Exception {
		try (var c = open(engine)) {
			var before = new MigrationModel("fact", null, "SELECT 1 AS id", Materialization.INCREMENTAL, Map.of(),
					List.of(new MigrationModelColumn("id", DataType.INT, null, null, true)), List.of("id"));
			var after = new MigrationModel("fact", null, "SELECT 1 AS id", Materialization.INCREMENTAL, Map.of(),
					List.of(new MigrationModelColumn("id", DataType.BIGINT, null, null, true)), List.of("id"));
			assertTrue(run(c, REBUILD, before).isSuccess());
			assertFalse(run(c, REBUILD, after).isSuccess());
			var plan = MigrationModelPlan.of(List.of(after), List.of());
			var result = run(c, plan, options(REBUILD, true));
			assertTrue(result.isSuccess(), result.failures().toString());
			assertTrue(result.models().getFirst().message().contains("; rebuilt "),
					result.models().getFirst().message());
			var merged = run(c, REBUILD, after);
			assertEquals("merged new rows", merged.models().getFirst().message());
		}
	}

	@Test
	void sqliteRejectsAStructuralChangeWithoutTheOption() throws Exception {
		try (var c = open(Engine.SQLITE)) {
			assertTrue(run(c, MigrationModelExecutionSettings.DEFAULT,
					fact("SELECT 1 AS id, 10 AS amount", DataType.INT)).isSuccess());
			for (var model : List.of(fact("SELECT 1 AS id, 'x' AS amount", DataType.VARCHAR),
					view("fact", "SELECT 1 AS id"))) {
				var failure = assertThrows(IllegalArgumentException.class,
						() -> run(c, MigrationModelExecutionSettings.DEFAULT, model));
				assertTrue(failure.getMessage().contains("rebuildStructure"), failure.getMessage());
			}
			assertEquals(List.of("1|10"), rows(c, "SELECT id, amount FROM fact"));
			// A trigger elsewhere that still works after the rebuild does not stop it.
			sql(c, "CREATE TABLE log(id INTEGER)",
					"CREATE TRIGGER copy AFTER INSERT ON log BEGIN DELETE FROM fact WHERE id = new.id; END");
			var changed = fact("SELECT 1 AS id, 'x' AS amount", DataType.VARCHAR);
			var review = MigrationModelRunner.review(c, List.of(changed), REBUILD).getFirst();
			assertTrue(review.contains("fails if it breaks [trigger copy on log]"), review);
			assertTrue(run(c, REBUILD, changed).isSuccess());
			assertEquals(List.of("0"), rows(c, "SELECT COUNT(*) FROM log"));
			sql(c, "INSERT INTO log VALUES (1)");
			assertEquals(List.of("0"), rows(c, "SELECT COUNT(*) FROM fact"));
		}
	}

	@Test
	void sqliteRollsBackARebuildThatBreaksATrigger() throws Exception {
		for (String event : List.of("INSERT ON main.log", "UPDATE OF b ON main.log", "DELETE ON main.log",
				"INSERT ON temp.memo"))
			try (var c = DriverManager.getConnection("jdbc:sqlite::memory:")) {
				var one = new MigrationModel("plain", "SELECT 1 AS id", Materialization.TABLE);
				var two = new MigrationModel("plain", "SELECT 2 AS other", Materialization.TABLE);
				assertTrue(run(c, REBUILD, one).isSuccess());
				sql(c, "CREATE TABLE log(a INTEGER, b INTEGER, c INTEGER GENERATED ALWAYS AS (a))",
						"CREATE TEMP TABLE memo(a INTEGER)", "INSERT INTO log(a, b) VALUES (1, 1)",
						"CREATE TEMP TRIGGER watch AFTER " + event + " BEGIN DELETE FROM plain WHERE id = 0; END");
				var failed = run(c, REBUILD, two);
				assertFalse(failed.isSuccess(), event);
				String message = failed.failures().toString();
				assertTrue(message.contains("trigger watch"), message);
				assertEquals(List.of("1"), rows(c, "SELECT id FROM plain"));
				assertEquals(List.of("1|1"), rows(c, "SELECT a, b FROM log"));
				sql(c, "DROP TRIGGER watch");
				assertTrue(run(c, REBUILD, two).isSuccess(), event);
			}
	}

	@Test
	void duckDbItselfDecidesWhetherATriggerStopsARebuild() throws Exception {
		try (var c = open(Engine.DUCKDB)) {
			assertTrue(run(c, REBUILD, fact("SELECT 1 AS id, 10 AS amount", DataType.INT)).isSuccess());
			sql(c, "CREATE TABLE log(id INTEGER)", "CREATE TABLE copies(id INTEGER)",
					"CREATE TRIGGER same AFTER INSERT ON log FOR EACH STATEMENT INSERT INTO copies SELECT 1 AS fact");
			var changed = fact("SELECT 1 AS id, 'x' AS amount", DataType.VARCHAR);
			var result = run(c, REBUILD, changed);
			assertTrue(result.isSuccess(), result.failures().toString());
			assertTrue(result.models().getFirst().message().contains("may affect [trigger same on main.log]"),
					result.models().getFirst().message());
			sql(c, "CREATE TRIGGER real AFTER DELETE ON log FOR EACH STATEMENT INSERT INTO copies SELECT id FROM fact");
			var failed = run(c, REBUILD, fact("SELECT 1 AS id, 10 AS amount", DataType.INT));
			assertFalse(failed.isSuccess());
			assertTrue(failed.failures().toString().contains("trigger \"real\""), failed.failures().toString());
			assertEquals(List.of("1|x"), rows(c, "SELECT id, amount FROM fact"));
		}
	}

	@Test
	void duckDbKeepsRecreatingWithoutTheOption() throws Exception {
		try (var c = open(Engine.DUCKDB)) {
			assertTrue(run(c, MigrationModelExecutionSettings.DEFAULT, view("fact", "SELECT 1 AS id")).isSuccess());
			var result = run(c, MigrationModelExecutionSettings.DEFAULT,
					fact("SELECT 1 AS id, 'x' AS amount", DataType.VARCHAR));
			assertTrue(result.isSuccess());
			assertNull(result.models().getFirst().message());
			sql(c, "CREATE TABLE child(id INTEGER REFERENCES fact(id))");
			var failure = assertThrows(IllegalArgumentException.class,
					() -> run(c, REBUILD, fact("SELECT 1 AS id, 1 AS amount", DataType.INT)));
			assertTrue(failure.getMessage().contains("foreign key"), failure.getMessage());
		}
	}

	// Tree steps

	private void createTables(Connection c, boolean foreignKey) throws Exception {
		sql(c, "CREATE TABLE raw(id INTEGER PRIMARY KEY, value INTEGER)", "INSERT INTO raw VALUES (1,10),(2,20)",
				"CREATE TABLE orders(id INTEGER PRIMARY KEY, total INTEGER)",
				"CREATE TABLE order_lines(order_id INTEGER" + (foreignKey ? " REFERENCES orders(id)" : "")
						+ ", line INTEGER, amount INTEGER, PRIMARY KEY(order_id, line))");
	}

	private static MigrationTreeStep step(Replacement replacement, int failAt) {
		return new MigrationTreeStep("explode", "1", List.of("input"),
				List.of(TableName.of(null, "orders"), TableName.of(null, "order_lines")), replacement, List.of(),
				(session, context) -> {
					try (var statement = context.connection().createStatement();
							var rows = statement.executeQuery(
									"SELECT id, value FROM " + context.relation("input") + " ORDER BY id")) {
						while (rows.next()) {
							int id = rows.getInt(1), value = rows.getInt(2);
							if (id == failAt)
								throw new IllegalStateException("business failure at " + id);
							var order = session.newRow(context.table("orders"));
							order.put("id", id);
							order.put("total", value * 2);
							order.insert();
							for (int line = 1; line <= 2; line++) {
								var child = session.newRow(context.table("order_lines"));
								child.put("order_id", id);
								child.put("line", line);
								child.put("amount", value);
								child.insert();
							}
						}
					}
				});
	}

	private static MigrationModelRunner.Result run(Connection c, MigrationTreeStep step, String summary)
			throws Exception {
		var models = MigrationModelPlan.of(
				List.of(view("input", "SELECT id, value FROM raw"),
						new MigrationModel("summary", summary, Materialization.TABLE)),
				List.of(MigrationModelSource.table("lines", null, "order_lines")));
		return MigrationModelRunner.run(c, MigrationTransformPlan.of(models, List.of(step)),
				MigrationModelRunner.Options.DEFAULT);
	}

	private static final String SUMMARY = "SELECT SUM(amount) AS amount FROM /*$source('lines')*/x";

	@ParameterizedTest
	@EnumSource
	void stepRunsBetweenModelsAndRollsBackWithThem(Engine engine) throws Exception {
		try (var c = open(engine)) {
			createTables(c, true);
			if (engine == Engine.SQLITE)
				sql(c, "PRAGMA foreign_keys=ON");
			for (int i = 0; i < 2; i++) {
				var result = run(c, step(Replacement.REPLACE, -1), SUMMARY);
				assertTrue(result.isSuccess(), result.failures().toString());
				assertTrue(result.models().get(1).isTreeStep());
				assertEquals(List.of("1|20", "2|40"), rows(c, "SELECT id, total FROM orders ORDER BY id"));
				assertEquals(List.of("4"), rows(c, "SELECT COUNT(*) FROM order_lines"));
				assertEquals(List.of("60"), rows(c, "SELECT amount FROM summary"));
			}
			sql(c, "UPDATE raw SET value = value + 1");
			var failed = run(c, step(Replacement.REPLACE, 2), SUMMARY);
			assertFalse(failed.isSuccess());
			assertEquals(MigrationModelRunner.Status.FAILED, failed.models().get(1).status());
			var later = run(c, step(Replacement.REPLACE, -1), "SELECT missing FROM /*$source('lines')*/x");
			assertEquals(MigrationModelRunner.Status.ROLLED_BACK, later.models().get(1).status());
			assertEquals(TransactionOutcome.PENDING, later.models().get(1).tree().remainingTransaction());
			assertTrue(c.getAutoCommit());
			assertEquals(List.of("1|20", "2|40"), rows(c, "SELECT id, total FROM orders ORDER BY id"));
			assertEquals(List.of("60"), rows(c, "SELECT amount FROM summary"));
		}
	}

	@ParameterizedTest
	@EnumSource
	void appendKeepsRowsWithForeignKeys(Engine engine) throws Exception {
		try (var c = open(engine)) {
			createTables(c, true);
			sql(c, "INSERT INTO orders VALUES (9, 0)");
			var result = run(c, step(Replacement.APPEND, -1), SUMMARY);
			assertTrue(result.isSuccess(), result.failures().toString());
			assertEquals(List.of("3"), rows(c, "SELECT COUNT(*) FROM orders"));
		}
	}

	private static void refused(Connection c, String reason) {
		var failure = assertThrows(IllegalArgumentException.class,
				() -> run(c, step(Replacement.REPLACE, -1), SUMMARY));
		assertTrue(failure.getMessage().contains(reason), failure.getMessage());
	}

	@Test
	void sqliteRefusesDeletesThatReachOtherTables() throws Exception {
		try (var c = open(Engine.SQLITE)) {
			createTables(c, true);
			sql(c, "INSERT INTO orders VALUES (9, 0)",
					"CREATE TABLE audit(id INTEGER REFERENCES orders(id) ON DELETE CASCADE)");
			refused(c, "foreign key of audit");
			sql(c, "DROP TABLE audit", "CREATE TRIGGER t AFTER DELETE ON orders BEGIN SELECT 1; END");
			refused(c, "trigger t");
			sql(c, "DROP TRIGGER t", "ALTER TABLE orders ADD COLUMN line_ref INTEGER REFERENCES order_lines(line)");
			refused(c, "cycle");
			assertEquals(List.of("9"), rows(c, "SELECT id FROM orders"));
			assertEquals(List.of("0"), rows(c, "SELECT COUNT(*) FROM sqlite_schema WHERE name = 'input'"));
		}
	}

	@Test
	void duckDbRefusesDeletesThatReachOtherTables() throws Exception {
		try (var c = open(Engine.DUCKDB)) {
			createTables(c, true);
			sql(c, "INSERT INTO orders VALUES (9, 0)", "CREATE TABLE audit(id INTEGER REFERENCES orders(id))");
			refused(c, "foreign key of main.audit");
			assertEquals(List.of("0"), rows(c, "SELECT COUNT(*) FROM duckdb_views() WHERE view_name = 'input'"));
			sql(c, "DROP TABLE audit", "CREATE TABLE log(id INTEGER)",
					"CREATE TRIGGER t AFTER DELETE ON orders FOR EACH STATEMENT INSERT INTO log VALUES (1)");
			refused(c, "trigger t");
			assertEquals(List.of("9"), rows(c, "SELECT id FROM orders"));
		}
	}

	@ParameterizedTest
	@EnumSource
	void refusesMissingTablesViewsAndModelOutputs(Engine engine) throws Exception {
		try (var c = open(engine)) {
			sql(c, "CREATE VIEW seen AS SELECT 1 AS id");
			c.setAutoCommit(false);
			var made = new MigrationModel("made", "SELECT 1 AS id", Materialization.TABLE);
			for (var refusal : Map.of("absent", "does not exist", "seen", "table", "MADE", "one writer").entrySet()) {
				var executor = MigrationModelExecutorResolver.resolve(c);
				assertTrue(executor.supportsTreeSteps());
				var step = new MigrationTreeStep("writer", "1", List.of(),
						List.of(TableName.of(null, refusal.getKey())), Replacement.APPEND, List.of(), (s, x) -> {
						});
				var failure = assertThrows(IllegalArgumentException.class, () -> executor.beginRun(c, List.of(made),
						List.of(step), MigrationModelExecutionSettings.DEFAULT));
				assertTrue(failure.getMessage().contains(refusal.getValue()), failure.getMessage());
				c.rollback();
			}
		}
	}

	@Test
	void aStepWithoutModelsTakesTheSqliteWriterLockAndCreatesNoState() throws Exception {
		try (var c = open(Engine.SQLITE); var other = open(Engine.SQLITE)) {
			createTables(c, true);
			sql(other, "PRAGMA busy_timeout=10");
			c.setAutoCommit(false);
			var executor = MigrationModelExecutorResolver.resolve(c);
			executor.beginRun(c, List.of(), List.of(step(Replacement.APPEND, -1)),
					MigrationModelExecutionSettings.DEFAULT);
			assertThrows(java.sql.SQLException.class, () -> sql(other, "INSERT INTO orders VALUES (5, 5)"));
			c.commit();
			c.setAutoCommit(true);
			assertEquals(List.of("0"), rows(c, "SELECT COUNT(*) FROM sqlite_schema WHERE name LIKE '%transform%'"));
		}
	}

	@ParameterizedTest
	@EnumSource
	void yamlCommandBuildsStepsWithDataTests(Engine engine) throws Exception {
		try (var c = open(engine)) {
			createTables(c, true);
		}
		var classes = StepClassCompiler.compile(directory.resolve("work"), "example", "Explode",
				StepClassCompiler.explode("example", "Explode", "sqlapp.test.embedded.yaml"));
		var file = directory.resolve("models.yaml");
		Files.writeString(file, """
				sources:
				  - name: raw
				    table: raw
				  - name: lines
				    table: order_lines
				steps:
				  - name: explode
				    class: example.Explode
				    version: "1"
				    reads: [input]
				    writes: [main.orders, main.order_lines]
				    replacement: replace
				    parameters: {factor: 2}
				    dataTests:
				      - table: main.order_lines
				        relationships: {column: order_id, to: main.orders, field: id}
				models:
				  - name: input
				    query: SELECT id, value FROM /*$source('raw')*/x
				  - name: summary
				    materialized: table
				    query: SELECT sum(amount) AS amount FROM /*$source('lines')*/x
				""");
		try (var dataSource = new com.zaxxer.hikari.HikariDataSource()) {
			dataSource.setJdbcUrl(url(engine));
			dataSource.setMaximumPoolSize(2);
			for (int i = 0; i < 2; i++) {
				var command = new ExecuteMigrationModelsCommand();
				command.setConfigurationFile(file.toFile());
				command.setDataSource(dataSource);
				command.setCloseDataSource(false);
				command.setStepClasspath(StepClassCompiler.classpath(classes));
				command.setRebuildStructure(true);
				command.run();
				assertTrue(command.getResult().isSuccess());
				assertEquals(1, command.getDataTestResults().tests().size());
			}
			try (var c = dataSource.getConnection()) {
				assertEquals(List.of("120"), rows(c, "SELECT amount FROM summary"));
			}
		}
	}
}
