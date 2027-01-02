/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.firebird;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.firebirdsql.ds.FBSimpleDataSource;
import org.firebirdsql.jdbc.FirebirdPreparedStatement;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import dev.sqlapp.data.db.command.maintenance.ApplyMaintenanceCommand;
import dev.sqlapp.data.db.command.maintenance.PlanMaintenanceCommand;
import dev.sqlapp.data.db.maintenance.MaintenanceOperation;
import dev.sqlapp.data.db.maintenance.index.IndexItemResult;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem.Action;
import dev.sqlapp.data.db.maintenance.index.IndexPolicyResult;

/** Index maintenance through the commands. Disposable containers only. */
class FirebirdIndexMaintenanceDockerTest {
	@TempDir
	Path directory;

	@ParameterizedTest
	@ValueSource(strings = { "v4.0", "v5.0" })
	@Timeout(value = 5, unit = TimeUnit.MINUTES, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
	void maintainsIndexes(String tag) throws Exception {
		try (var container = new GenericContainer<>("jacobalberty/firebird:" + tag).withEnv("ISC_PASSWORD", "masterkey")
				.withEnv("FIREBIRD_DATABASE", "test.fdb").withExposedPorts(3050).waitingFor(Wait.forListeningPort())) {
			container.start();
			DataSource admin = source(container, "SYSDBA", "masterkey");
			try (var connection = admin.getConnection()) {
				create(connection, tag);
				Path policy = Files.writeString(directory.resolve("maintenance.yaml"),
						"indexes:\n  - id: all\n    minPageCount: 20\n    rebuild: {online: PREFERRED}\n");
				Path plain = Files.writeString(directory.resolve("plain.yaml"),
						"indexes:\n  - id: plain\n    minPageCount: 20\n    rebuild: {online: PREFERRED}\n    tables: [T]\n");
				File plan = directory.resolve("plan.json").toFile();

				// 1. Plan, also for names that gstat cannot select; no unique index and none of a foreign key
				IndexPolicyResult planned = plan(admin, policy, plan);
				assertEquals(IndexPolicyResult.Status.CHANGES, planned.status(), planned.toString());
				for (String index : List.of("T_D", "T_EXPR", "索 引")) {
					assertEquals(Action.REBUILD, item(planned, index).action(), item(planned, index).toString());
					assertFalse(item(planned, index).online());
				}
				for (String index : List.of("PK_T", "FK_C", "T_U")) {
					assertEquals(Action.EXCLUDED, item(planned, index).action(), item(planned, index).toString());
				}
				assertEquals(Action.NONE, item(planned, "FULL_ID").action(), item(planned, "FULL_ID").toString());
				assertTrue(item(planned, "T_OFF").measurement().disabled());
				assertEquals("T.T_D#1", item(planned, "T_D").measurement().key());
				assertEquals(item(planned, "T_D").measurement().pageCount(),
						item(plan(admin, plain, directory.resolve("t.json").toFile()), "T_D").measurement().pageCount());
				assertFalse(Files.readString(plan.toPath()).contains("\".T\""));

				// 2. A writer stops the rebuild after the lock timeout, a reader does not
				try (var writer = admin.getConnection(); var reader = admin.getConnection()) {
					reader.setAutoCommit(false);
					try (var st = reader.createStatement(); var rs = st.executeQuery("SELECT id FROM t WHERE id > 5")) {
						rs.next();
						writer.setAutoCommit(false);
						execute(writer, "INSERT INTO t VALUES (90000001, 'x', 1)");
						ApplyMaintenanceCommand waiting = apply(admin, plain, null);
						waiting.setLockTimeout(java.time.Duration.ofSeconds(2));
						assertThrows(RuntimeException.class, waiting::run);
						assertTrue(waiting.getIndexResult().results().toString().contains("lock time-out"),
								waiting.getIndexResult().results().toString());
						writer.rollback();
						assertThrows(SQLException.class, () -> execute(writer, "INSERT INTO t VALUES (16, 'x', 1)"));
						execute(writer, "INSERT INTO \"C 表\" VALUES (1, 32)");
						assertThrows(SQLException.class, () -> execute(writer, "DELETE FROM t WHERE id = 32"));
						writer.rollback();
						// a failed ALTER INDEX would leave the index unused
						try (var fresh = admin.getConnection();
								var query = fresh.prepareStatement("SELECT id FROM t WHERE n < 5 ORDER BY n DESC")) {
							assertTrue(query.unwrap(FirebirdPreparedStatement.class).getExecutionPlan().contains("T_D"));
						}
						ApplyMaintenanceCommand retry = apply(admin, plain, null);
						retry.run();
						assertEquals(List.of("ALTER INDEX \"T_D\" ACTIVE", "ALTER INDEX \"T_EXPR\" ACTIVE"),
								executed(retry));
					}
					reader.rollback();
				}

				// 3. The reviewed plan rebuilds the rest, and nothing is left to do
				ApplyMaintenanceCommand apply = apply(admin, policy, null);
				apply.run();
				assertTrue(executed(apply).contains("ALTER INDEX \"索 引\" ACTIVE"), executed(apply).toString());
				IndexPolicyResult again = plan(admin, policy, plan);
				assertEquals(IndexPolicyResult.Status.NO_CHANGE, again.status(), again.items().toString());
				assertTrue(item(again, "T_D").measurement().measured());
				assertTrue(item(again, "T_D").measurement().pageCount() * 3 < item(planned, "T_D").measurement()
						.pageCount());
				assertTrue(item(again, "T_OFF").measurement().disabled());
				assertThrows(SQLException.class, () -> execute(connection, "INSERT INTO t VALUES (16, 'x', 1)"));
				assertThrows(SQLException.class, () -> execute(connection, "INSERT INTO \"C 表\" VALUES (1, 3)"));

				// 4. A rebuild regardless of the numbers, with an approved plan
				Path forced = Files.writeString(directory.resolve("forced.yaml"),
						"indexes:\n  - id: all\n    tables: [T]\n    strategy: REBUILD\n    rebuild: {online: PREFERRED}\n");
				plan(admin, forced, plan);
				ApplyMaintenanceCommand rebuild = apply(admin, forced, plan);
				rebuild.run();
				assertTrue(executed(rebuild).contains("ALTER INDEX \"T_EXPR\" ACTIVE"), executed(rebuild).toString());

				// 5. Privileges
				execute(connection, "CREATE USER limited PASSWORD 'limited'");
				DataSource limited = source(container, "LIMITED", "limited");
				PlanMaintenanceCommand denied = new PlanMaintenanceCommand();
				denied.setDataSource(limited);
				denied.setPolicyFile(policy.toFile());
				denied.setOutputFile(directory.resolve("denied.json").toFile());
				String message;
				try {
					denied.run();
					message = denied.getIndexResults().toString();
				} catch (RuntimeException e) {
					message = e + " " + denied.getIndexResults();
				}
				assertTrue(message.contains("USE_GSTAT_UTILITY"), message);
				execute(connection,
						"CREATE ROLE stat_role SET SYSTEM PRIVILEGES TO USE_GSTAT_UTILITY, IGNORE_DB_TRIGGERS");
				execute(connection, "GRANT DEFAULT stat_role TO USER limited");
				plan(limited, policy, plan);
				ApplyMaintenanceCommand unprivileged = apply(limited, forced, null);
				assertThrows(RuntimeException.class, unprivileged::run);
				assertTrue(unprivileged.getIndexResult().results().toString().contains("no permission for ALTER"),
						unprivileged.getIndexResult().results().toString());
			}
		}
	}

	private static void create(Connection connection, String tag) throws SQLException {
		for (String sql : new String[] {
				"CREATE TABLE t (id INT NOT NULL CONSTRAINT pk_t PRIMARY KEY USING DESCENDING INDEX pk_t, v VARCHAR(40), n INT)",
				"CREATE DESCENDING INDEX t_d ON t (n)", "CREATE DESCENDING INDEX t_expr ON t COMPUTED BY (UPPER(v))",
				"CREATE UNIQUE DESCENDING INDEX t_u ON t (n, id)", "CREATE INDEX t_off ON t (v, n)", "ALTER INDEX t_off INACTIVE",
				"CREATE TABLE \"C 表\" (id INT NOT NULL, tid INT CONSTRAINT fk_c REFERENCES t (id) USING DESCENDING INDEX fk_c)",
				"CREATE DESCENDING INDEX \"索 引\" ON \"C 表\" (id)", "CREATE TABLE full_t (id INT NOT NULL)",
				"CREATE INDEX full_id ON full_t (id)",
				"EXECUTE BLOCK AS DECLARE i INT = 0; BEGIN WHILE (i < 200000) DO BEGIN "
						+ "INSERT INTO t VALUES (:i, 'value' || :i, :i); INSERT INTO \"C 表\" VALUES (:i, :i); "
						+ "INSERT INTO full_t VALUES (:i); i = i + 1; END END",
				"DELETE FROM \"C 表\" WHERE MOD(id, 16) <> 0", "DELETE FROM t WHERE MOD(id, 16) <> 0",
				// removes the deleted rows; that merges the pages of ascending indexes, but not of descending ones
				"SELECT COUNT(*) FROM t", "SELECT COUNT(*) FROM \"C 表\"" }) {
			execute(connection, sql);
		}
	}

	private static List<String> executed(ApplyMaintenanceCommand command) {
		return command.getIndexResult().results().stream().map(IndexItemResult::executedSql).filter(Objects::nonNull)
				.toList();
	}

	private static IndexPolicyResult plan(DataSource source, Path policy, File output) {
		PlanMaintenanceCommand command = new PlanMaintenanceCommand();
		command.setDataSource(source);
		command.setPolicyFile(policy.toFile());
		command.setOutputFile(output);
		command.run();
		return command.getIndexResults().getFirst();
	}

	private ApplyMaintenanceCommand apply(DataSource source, Path policy, File plan) {
		ApplyMaintenanceCommand command = new ApplyMaintenanceCommand();
		command.setDataSource(source);
		command.setPolicyFile(policy.toFile());
		command.setApprovedPlanFile(plan);
		command.setAllowedOperations(Set.of(MaintenanceOperation.INDEX_REBUILD_OFFLINE));
		command.setRunDirectory(directory.resolve("runs").toFile());
		return command;
	}

	private static IndexPlanItem item(IndexPolicyResult result, String index) {
		return result.items().stream().filter(i -> index.equals(i.measurement().indexName())).findFirst()
				.orElseThrow(() -> new AssertionError(index + ": " + result.items()));
	}

	private static DataSource source(GenericContainer<?> container, String user, String password) {
		var source = new FBSimpleDataSource();
		source.setDatabaseName("//" + container.getHost() + ":" + container.getMappedPort(3050)
				+ "//firebird/data/test.fdb");
		source.setEncoding("UTF8");
		source.setUser(user);
		source.setPassword(password);
		return source;
	}

	private static void execute(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			if (statement.execute(sql)) {
				try (var rows = statement.getResultSet()) {
					rows.next();
				}
			}
		}
	}
}
