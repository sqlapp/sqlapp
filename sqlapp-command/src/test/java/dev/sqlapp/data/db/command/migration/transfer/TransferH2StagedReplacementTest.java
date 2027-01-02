/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.migration.transfer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.command.migration.transfer.TransferStagedReplacement.State;

/** Staged replacement and incremental copy with H2 as the target. */
class TransferH2StagedReplacementTest {
	@TempDir
	Path directory;
	private JdbcDataSource from;
	private JdbcDataSource to;

	@BeforeEach
	void create() throws SQLException {
		from = database();
		to = database();
		for (DataSource database : new DataSource[] { from, to }) {
			String check = database == to ? " CHECK (TXT <> 'bad')" : "";
			execute(database, "CREATE TABLE PARENT (ID INT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, TXT VARCHAR(20))",
					"CREATE TABLE CHILD (ID INT PRIMARY KEY, PARENT_ID INT REFERENCES PARENT, TXT VARCHAR(20)" + check + ")");
		}
		execute(from, "INSERT INTO PARENT (TXT) SELECT 'p' || X FROM SYSTEM_RANGE(1, 3000)",
				"INSERT INTO CHILD SELECT ID, ID, 'c' FROM PARENT");
		execute(to, "INSERT INTO PARENT (TXT) VALUES ('old')", "INSERT INTO CHILD VALUES (9999, 1, 'old')");
	}

	@Test
	void replacesRelatedTablesAndThenCopiesNewerRows() throws Exception {
		var outcome = run("tables: [CHILD, PARENT]\ntargetPreparation: STAGED_REPLACE\n", to);
		assertEquals(State.COMMITTED, outcome.staging().state());
		assertEquals("3000/3000/0", state());
		execute(from, "INSERT INTO CHILD VALUES (9999, 1, 'new')");
		outcome = run("tables: [CHILD]\ntargetPreparation: INCREMENTAL\ncreateForeignKeys: false\n"
				+ "incremental:\n  CHILD: {cursor: ID}\n", to);
		assertEquals(State.COMMITTED, outcome.staging().state());
		assertEquals("3000/3001/0", state());
	}

	@Test
	void bringsTheOldRowsBackWhenARowIsRejected() throws Exception {
		execute(from, "UPDATE CHILD SET TXT = 'bad' WHERE ID = 3000");
		var failure = assertThrows(TransferJobExecutionService.ExecutionException.class,
				() -> run("tables: [CHILD, PARENT]\ntargetPreparation: STAGED_REPLACE\n", to));
		assertEquals(State.ROLLED_BACK, failure.outcome().staging().state());
		assertEquals("1/1/1", state());
	}

	/** H2 cannot lock a table against inserts, so the final verification has to notice the row. */
	@Test
	void rollsBackWhenAnotherConnectionInsertsARow() throws Exception {
		var inserted = new AtomicBoolean();
		DataSource target = beforeStatement(to, sql -> {
			if (sql.startsWith("DELETE FROM") && sql.contains("PARENT") && inserted.compareAndSet(false, true)) {
				execute(to, "INSERT INTO PARENT (ID, TXT) OVERRIDING SYSTEM VALUE VALUES (-1, 'late')");
			}
			if (sql.startsWith("INSERT INTO") && sql.contains("CHILD") && !sql.contains("SQLAPP_STG")) {
				execute(to, "INSERT INTO PARENT (ID, TXT) OVERRIDING SYSTEM VALUE VALUES (-2, 'later')");
			}
		});
		var failure = assertThrows(TransferJobExecutionService.ExecutionException.class,
				() -> run("tables: [CHILD, PARENT]\ntargetPreparation: STAGED_REPLACE\n", target));
		assertTrue(inserted.get());
		assertEquals(State.ROLLED_BACK, failure.outcome().staging().state());
		assertEquals("3/1/1", state());
	}

	private TransferJobExecutionService.Outcome run(String settings, DataSource target) throws Exception {
		Path job = Files.writeString(directory.resolve(UUID.randomUUID() + ".yaml"),
				"formatVersion: 1\nsource: from\ntarget: to\nschemaMode: CREATE_MISSING\n" + settings);
		Map<String, DataSource> bindings = Map.of("from", from, "to", target);
		var service = new TransferJobExecutionService();
		return service.execute(service.review(job, bindings, directory), bindings);
	}

	/** @return rows of PARENT, rows of CHILD and old rows of CHILD */
	private String state() throws SQLException {
		try (var connection = to.getConnection();
				var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT (SELECT COUNT(*) FROM PARENT), (SELECT COUNT(*) FROM CHILD), "
						+ "(SELECT COUNT(*) FROM CHILD WHERE TXT = 'old')")) {
			rows.next();
			return rows.getInt(1) + "/" + rows.getInt(2) + "/" + rows.getInt(3);
		}
	}

	private static JdbcDataSource database() {
		var database = new JdbcDataSource();
		database.setURL("jdbc:h2:mem:staged_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
		database.setUser("SA");
		database.setPassword("");
		return database;
	}

	private static void execute(DataSource database, String... texts) throws SQLException {
		try (var connection = database.getConnection(); var statement = connection.createStatement()) {
			for (String text : texts) {
				statement.execute(text);
			}
		}
	}

	private interface Hook {
		void before(String sql) throws SQLException;
	}

	private static DataSource beforeStatement(DataSource delegate, Hook hook) {
		return proxy(DataSource.class, delegate, (name, args, value) -> value instanceof Connection connection
				? proxy(Connection.class, connection, (operation, arguments, result) -> {
					if (operation.equals("prepareStatement")) {
						hook.before((String) arguments[0]);
					}
					return result instanceof java.sql.Statement statement && operation.equals("createStatement")
							? proxy(java.sql.Statement.class, statement, (command, parameters, done) -> {
								if (command.equals("execute")) {
									hook.before((String) parameters[0]);
								}
								return done;
							})
							: result;
				})
				: value);
	}

	private interface After {
		Object apply(String method, Object[] args, Object result) throws SQLException;
	}

	private static <T> T proxy(Class<T> type, T delegate, After after) {
		return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, (self, method, args) -> {
			try {
				return after.apply(method.getName(), args, method.invoke(delegate, args));
			} catch (InvocationTargetException e) {
				throw e.getCause();
			}
		}));
	}
}
