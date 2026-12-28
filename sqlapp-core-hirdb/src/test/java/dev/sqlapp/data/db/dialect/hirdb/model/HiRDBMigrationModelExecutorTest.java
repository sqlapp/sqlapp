/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.hirdb.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.sql.rowset.RowSetMetaDataImpl;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.hirdb.DialectHolder;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelColumn;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;

class HiRDBMigrationModelExecutorTest {
	@Test
	void providerRegistersHiRDBWithPerModelPublicationContract() {
		var executor = MigrationModelExecutorResolver.resolve(DialectHolder.defaultDialect);
		assertInstanceOf(HiRDBMigrationModelExecutor.class, executor);
		assertFalse(executor.supportsTransactions());
		assertFalse(executor.supportsTreeSteps());
		assertTrue(executor.supportsStorage(dev.sqlapp.data.schemas.migration.MigrationModel.Storage.DEFAULT));
	}
	@Test
	void tableParametersAreEvaluatedForDescriptionAndBoundForStaging() throws Exception {
		for (Object value : new Object[] { 7, "O'Reilly", null }) {
			var jdbc = new ModelJdbc();
			var parameters = new HashMap<String, Object>();
			parameters.put("value", value);
			parameters.put("enabled", true);
			var model = new MigrationModel("RESULT", "APP",
					"SELECT CAST(/*value*/0 AS INTEGER) AS ID FROM INPUT /*if enabled*/WHERE ID>0/*end*/",
					MigrationModel.Materialization.TABLE, parameters);
			var executor = new HiRDBMigrationModelExecutor(DialectHolder.defaultDialect);
			var connection = jdbc.connection();
			executor.beginRun(connection, List.of(model), MigrationModelExecutionSettings.DEFAULT);
			executor.materialize(connection, model, model.sql());
			assertEquals(2, jdbc.modelSql.size());
			assertTrue(jdbc.modelSql.stream().allMatch(sql -> sql.contains("CAST(? AS INTEGER)")
					&& sql.contains("WHERE ID>0") && !sql.contains("/*")));
			assertEquals(1, jdbc.bound.size());
			assertEquals(value, jdbc.bound.getFirst());
			var creates = jdbc.executed.stream().filter(sql -> sql.startsWith("CREATE ")).toList();
			assertEquals(2, creates.size());
			assertTrue(creates.stream().allMatch(sql -> sql.contains("\"ID\"")));
			assertEquals(1, jdbc.commits);
			assertTrue(jdbc.autoCommit);
		}
	}

	@Test
	void failedParameterizedStageRollsBackBeforePublishing() throws Exception {
		var jdbc = new ModelJdbc();
		jdbc.failStage = true;
		var model = new MigrationModel("RESULT", "APP", "SELECT CAST(/*value*/0 AS INTEGER) AS ID FROM INPUT",
				MigrationModel.Materialization.TABLE, Map.of("value", 7));
		var executor = new HiRDBMigrationModelExecutor(DialectHolder.defaultDialect);
		var connection = jdbc.connection();
		executor.beginRun(connection, List.of(model), MigrationModelExecutionSettings.DEFAULT);
		assertThrows(SQLException.class, () -> executor.materialize(connection, model, model.sql()));
		assertEquals(0, jdbc.commits);
		assertEquals(1, jdbc.rollbacks);
		assertFalse(jdbc.executed.stream().anyMatch(sql -> sql.startsWith("INSERT INTO \"APP\".\"RESULT\"")));
		assertTrue(jdbc.executed.stream().anyMatch(sql -> sql.startsWith("DROP TABLE")));
		assertTrue(jdbc.autoCommit);
	}

	@Test
	void incrementalBuildPublishesLineageAndOnlyReplacesMatchingKeys() throws Exception {
		var jdbc = new ModelJdbc();
		var model = new MigrationModel("RESULT", "APP",
				"SELECT ID FROM INPUT /*if isIncremental*/WHERE ID>1/*end*/", MigrationModel.Materialization.INCREMENTAL,
				Map.of(), List.of(new MigrationModelColumn("ID", DataType.INT, null, null, true)), List.of("ID"));
		var executor = new HiRDBMigrationModelExecutor(DialectHolder.defaultDialect);
		var connection = jdbc.connection();
		executor.beginRun(connection, List.of(model), MigrationModelExecutionSettings.DEFAULT);
		assertFalse(executor.incrementalState(connection, model).exists());
		executor.materializeIncremental(connection, model, model.sql(), false, "lineage-1");
		assertEquals("lineage-1", executor.incrementalState(connection, model).fingerprint());
		executor.materializeIncremental(connection, model, model.sql(), true, "lineage-1");
		assertTrue(jdbc.modelSql.stream().anyMatch(sql -> sql.contains("WHERE ID>1")));
		assertTrue(jdbc.executed.stream().anyMatch(sql -> sql.startsWith("DELETE FROM \"APP\".\"RESULT\" WHERE EXISTS")
				&& sql.contains("\"RESULT\".\"ID\"=S.\"ID\"")));
		assertEquals(2, jdbc.commits);
		int statements = jdbc.executed.size();
		assertThrows(IllegalArgumentException.class,
				() -> executor.materializeIncremental(connection, model, model.sql(), true, "lineage-2"));
		assertEquals(statements, jdbc.executed.size());
		executor.endRun(connection);
		assertThrows(IllegalStateException.class, () -> executor.incrementalState(connection, model));
	}

	@Test
	void viewCreationUsesProbeAndRejectsParametersBeforeDdl() throws Exception {
		var jdbc = new ModelJdbc();
		var executor = new HiRDBMigrationModelExecutor(DialectHolder.defaultDialect);
		var connection = jdbc.connection();
		var view = new MigrationModel("RESULT", "APP", "SELECT ID FROM INPUT", MigrationModel.Materialization.VIEW, Map.of());
		executor.beginRun(connection, List.of(view), MigrationModelExecutionSettings.DEFAULT);
		executor.materialize(connection, view, view.sql());
		assertEquals(2, jdbc.executed.stream().filter(sql -> sql.startsWith("CREATE VIEW")).count());
		assertTrue(jdbc.executed.stream().anyMatch(sql -> sql.startsWith("DROP VIEW \"APP\".\"SQLAPP_V_")));
		assertEquals(0, jdbc.commits);
		var parameterized = new MigrationModel("RESULT", "APP", "SELECT /*value*/0 AS ID FROM INPUT",
				MigrationModel.Materialization.VIEW, Map.of("value", 1));
		int before = jdbc.executed.size();
		assertThrows(IllegalArgumentException.class,
				() -> executor.beginRun(connection, List.of(parameterized), MigrationModelExecutionSettings.DEFAULT));
		assertEquals(before, jdbc.executed.size());
		assertThrows(IllegalStateException.class, () -> executor.materialize(connection, view, view.sql()));
	}

	@Test
	void reservedLineageRelationCannotBeAUserModel() throws Exception {
		var jdbc = new ModelJdbc();
		var executor = new HiRDBMigrationModelExecutor(DialectHolder.defaultDialect);
		var model = new MigrationModel(HiRDBMigrationModelExecutor.STATE, "APP", "SELECT ID FROM INPUT",
				MigrationModel.Materialization.TABLE, Map.of());
		assertThrows(IllegalArgumentException.class,
				() -> executor.beginRun(jdbc.connection(), List.of(model), MigrationModelExecutionSettings.DEFAULT));
		assertTrue(jdbc.executed.isEmpty());
	}

	@Test
	void uncertainPublicationKeepsReconciliationEvidenceWithoutRowValues() throws Exception {
		var jdbc = new ModelJdbc();
		jdbc.failCommit = true;
		var executor = new HiRDBMigrationModelExecutor(DialectHolder.defaultDialect);
		var model = new MigrationModel("RESULT", "APP", "SELECT ID FROM INPUT", MigrationModel.Materialization.TABLE, Map.of());
		var connection = jdbc.connection();
		executor.beginRun(connection, List.of(model), MigrationModelExecutionSettings.DEFAULT);
		var failure = assertThrows(dev.sqlapp.jdbc.transform.MigrationModelPublicationException.class,
				() -> executor.materialize(connection, model, model.sql()));
		assertEquals(dev.sqlapp.jdbc.transform.MigrationModelPublicationException.Outcome.COMMIT_UNCERTAIN, failure.outcome());
		assertTrue(executor.describeFailure(failure).contains("COMMIT_UNCERTAIN"));
		assertTrue(executor.describeFailure(failure).contains("SQLAPP_M_"));
		assertFalse(executor.describeFailure(failure).contains("secret-row-value"));
		var viewFailure = new HiRDBModelViews.Failure("HiRDB view restoration failed; reconcile RESULT",
				new SQLException("secret-row-value"));
		assertEquals(viewFailure.getMessage(), executor.describeFailure(viewFailure));
	}

	private static final class ModelJdbc {
		final List<String> modelSql = new ArrayList<>();
		final List<String> executed = new ArrayList<>();
		final List<Object> bound = new ArrayList<>();
		boolean autoCommit = true;
		boolean failStage;
		boolean failCommit;
		int commits;
		int rollbacks;

		Connection connection() {
			return proxy(Connection.class, (p, method, args) -> switch (method.getName()) {
			case "getAutoCommit" -> autoCommit;
			case "setAutoCommit" -> { autoCommit = (boolean) args[0]; yield null; }
			case "commit" -> { commits++; if (failCommit) throw new SQLException("secret-row-value"); yield null; }
			case "rollback" -> { rollbacks++; yield null; }
			case "getMetaData" -> proxy(DatabaseMetaData.class, (mp, mm, ma) -> switch (mm.getName()) {
				case "getDatabaseMajorVersion" -> 10;
				case "getColumns" -> emptyRows();
				default -> fallback(mm.getReturnType());
			});
			case "prepareStatement" -> prepared((String) args[0]);
			case "createStatement" -> proxy(Statement.class, (sp, sm, sa) -> {
				if (sm.getName().equals("execute")) executed.add((String) sa[0]);
				if (sm.getName().equals("executeQuery")) return emptyRows();
				return fallback(sm.getReturnType());
			});
			default -> fallback(method.getReturnType());
			});
		}

		PreparedStatement prepared(String sql) {
			boolean modelQuery = sql.contains("FROM INPUT");
			if (modelQuery) modelSql.add(sql);
			return proxy(PreparedStatement.class, (p, method, args) -> {
				if (method.getName().equals("getMetaData")) {
					var metadata = new RowSetMetaDataImpl();
					metadata.setColumnCount(1);
					metadata.setColumnName(1, "ID");
					metadata.setColumnLabel(1, "ID");
					metadata.setColumnType(1, Types.INTEGER);
					metadata.setColumnTypeName(1, "INTEGER");
					return metadata;
				}
				if (method.getName().equals("executeQuery")) return emptyRows();
				if (modelQuery && method.getName().startsWith("set") && args != null && args.length >= 2)
					bound.add(method.getName().equals("setNull") ? null : args[1]);
				if (method.getName().equals("execute") || method.getName().equals("executeUpdate")) {
					executed.add(sql);
					if (failStage && modelQuery) throw new SQLException("stage failed");
				}
				return fallback(method.getReturnType());
			});
		}

		ResultSet emptyRows() {
			return proxy(ResultSet.class, (p, method, args) -> fallback(method.getReturnType()));
		}

		static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
			return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
		}

		static Object fallback(Class<?> type) {
			if (type == boolean.class) return false;
			if (type == int.class) return 0;
			if (type == long.class) return 0L;
			return null;
		}
	}
}
