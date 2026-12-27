/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i.purge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.db2.i.Db2I74;
import dev.sqlapp.data.db.dialect.db2.i.Db2I75;
import dev.sqlapp.data.db.dialect.db2.i.Db2I76;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.purge.CountMode;
import dev.sqlapp.data.db.maintenance.purge.ForeignKeyPolicy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeAction;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlan;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanner;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeRetention;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport.FailureKind;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableMetadata;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;

/**
 * SQL, catalog reading, table kinds and failure classification of row purge on
 * Db2 for i, without a server.
 */
class Db2IRowPurgeSupportTest {

	private static final Db2I75 DIALECT = new Db2I75();

	private final Db2IRowPurgeSupport support = new Db2IRowPurgeSupport(DIALECT);

	private static Table table(String name) {
		Table table = new Table(name);
		table.setSchemaName("APP");
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("CREATED_AT").setDataType(DataType.TIMESTAMP));
		return table;
	}

	@Test
	void db2ForISevenFourToSevenSixPurgeRowsWithARunLockInTheJvm() {
		for (var dialect : List.of(new Db2I74(), DIALECT, new Db2I76())) {
			assertInstanceOf(Db2IRowPurgeSupport.class, dialect.createRowPurgeSupport());
			assertInstanceOf(Db2IMaintenanceSessionSupport.class, dialect.createMaintenanceSessionSupport());
		}
		assertTrue(support.isInJvmRunLock());
	}

	@Test
	void deletesABatchWithAFetchClause() {
		RowPurgePolicy policy = new RowPurgePolicy("jobs", null, "APP", "JOBS", "CREATED_AT", ZoneId.of("UTC"),
				new RowPurgeRetention(RowPurgeRetention.Unit.DAY, 90), null, List.of(), RowPurgeAction.DELETE,
				new RowPurgePolicy.Execution(1000, 100000, Duration.ofMinutes(10), Duration.ZERO, false,
						ForeignKeyPolicy.DENY, false, 0));
		RowPurgePlan plan = new RowPurgePlanner().plan(policy,
				List.of(new RowPurgeTableMetadata(table("JOBS"), RowPurgeTableMetadata.Kind.PARTITIONED,
						Db2IRowPurgeSupport.STRATEGY, Set.of(), List.of(), List.of(), List.of())),
				Instant.parse("2026-12-25T00:00:00Z"));
		assertFalse(plan.hasErrors(), plan.issues().toString());
		assertEquals("DELETE FROM \"APP\".\"JOBS\" WHERE \"CREATED_AT\" < ? FETCH FIRST ? ROWS ONLY",
				support.deleteStatement(plan).sql());
		assertEquals("SELECT COUNT(*) FROM (SELECT 1 FROM \"APP\".\"JOBS\" WHERE \"CREATED_AT\" < ? "
				+ "FETCH FIRST ? ROWS ONLY) s", support.countStatement(plan, CountMode.BOUNDED).sql());
	}

	@Test
	void sqlTablesWithoutASystemPeriodArePurged() {
		List<RowPurgePlanIssue> issues = new ArrayList<>();
		assertEquals(RowPurgeTableMetadata.Kind.REGULAR, Db2IRowPurgeSupport.kind("T", "NO", false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.PARTITIONED, Db2IRowPurgeSupport.kind("T", "YES", false, issues));
		assertTrue(issues.isEmpty());
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, Db2IRowPurgeSupport.kind("T", "NO", true, issues));
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED,
				Db2IRowPurgeSupport.kind("T", "DISTRIBUTED", false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, Db2IRowPurgeSupport.kind("L", "NO", false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, Db2IRowPurgeSupport.kind("V", "NO", false, issues));
		assertEquals(4, issues.size());
	}

	@Test
	void inspectsEveryTableWithFourCatalogQueries() throws SQLException {
		List<String> queries = new ArrayList<>();
		Connection connection = connection(queries, sql -> {
			if (sql.contains("FROM QSYS2.SYSTABLES")) {
				return List.of(new Object[] { "APP", "JOBS", "T", "NO", 0 },
						new Object[] { "APP", "AUDIT", "T", "NO", 1 });
			}
			if (sql.contains("FROM QSYS2.SYSINDEXES")) {
				return List.<Object[]>of(new Object[] { "APP", "JOBS", "IX_CREATED" });
			}
			if (sql.contains("FROM QSYS2.SYSREFCST")) {
				return List.<Object[]>of(new Object[] { "APP", "JOBS", "FK_STEP", "APP", "STEPS", "RESTRICT" });
			}
			if (sql.contains("FROM QSYS2.SYSTRIGGERS")) {
				return List.<Object[]>of(new Object[] { "APP", "JOBS", "TR_DEL" });
			}
			return List.of();
		});
		Table jobs = table("JOBS");
		jobs.getIndexes().add(new Index("IX_CREATED", jobs.getColumns().get("CREATED_AT")));
		List<RowPurgeSupport.Inspection> inspections = support.inspect(connection,
				List.of(jobs, table("AUDIT"), table("MISSING")));
		assertEquals(4, queries.size());
		assertEquals(2, inspections.size());
		RowPurgeTableMetadata metadata = inspections.getFirst().metadata();
		assertEquals(RowPurgeTableMetadata.Kind.REGULAR, metadata.kind());
		assertEquals(Set.of("IX_CREATED"), metadata.rangeIndexNames());
		assertEquals(CascadeRule.Restrict, metadata.incomingForeignKeys().getFirst().getDeleteRule());
		assertEquals(List.of("TR_DEL"), metadata.deleteTriggerNames());
		assertEquals("APP.JOBS", inspections.getFirst().identity().uid());
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, inspections.get(1).metadata().kind());
		assertNull(inspections.get(1).metadata().strategy());
	}

	@Test
	void identifiesTheDatabaseByItsRelationalDatabaseNameAndSetsNoLockTimeout() throws SQLException {
		List<String> executed = new ArrayList<>();
		Connection connection = connection(executed, sql -> List.<Object[]>of(new Object[] { "S1234567" }));
		Db2IMaintenanceSessionSupport session = new Db2IMaintenanceSessionSupport();
		assertEquals(new DatabaseIdentity("Db2 for i", "S1234567", "S1234567"), session.identify(connection));
		executed.clear();
		assertEquals(Map.of(), session.setSessionTimeouts(connection, Duration.ofSeconds(5), Duration.ofSeconds(9)));
		assertTrue(executed.isEmpty());
		assertEquals(9, session.queryTimeoutSeconds(Duration.ofSeconds(9)));
	}

	@Test
	void classifiesRecordLocksAndTheQueryGovernor() {
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(
				new SQLException("[SQL0913] Row or object JOBS in APP type *FILE in use.", "57033", -913)));
		assertEquals(FailureKind.DEADLOCK, support.classify(new SQLException("rolled back", "40001", -911)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(
				new SQLException("[SQL0666] Estimated query processing time exceeds limit.", "57005", -666)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLException("cancelled", "57014", -952)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLTimeoutException("timeout")));
		assertEquals(FailureKind.CONSTRAINT, support.classify(new SQLException("restricted", "23504", -532)));
		assertEquals(FailureKind.OTHER, support.classify(new SQLException("[SQL7008] not valid", "55019", -7008)));
	}

	/**
	 * @param executed the SQL of each query or statement, in order
	 * @param rows     the rows of a query by its SQL
	 */
	static Connection connection(List<String> executed, Function<String, List<Object[]>> rows) {
		return proxy(Connection.class, (p, m, a) -> switch (m.getName()) {
		case "prepareStatement" -> statement(PreparedStatement.class, (String) a[0], executed, rows);
		case "createStatement" -> statement(Statement.class, null, executed, rows);
		default -> fallback(m.getReturnType());
		});
	}

	private static <T extends Statement> T statement(Class<T> type, String prepared, List<String> executed,
			Function<String, List<Object[]>> rows) {
		return proxy(type, (p, m, a) -> switch (m.getName()) {
		case "executeQuery" -> {
			String sql = prepared != null ? prepared : (String) a[0];
			executed.add(sql);
			yield resultSet(rows.apply(sql));
		}
		case "execute" -> {
			executed.add((String) a[0]);
			rows.apply((String) a[0]);
			yield false;
		}
		default -> fallback(m.getReturnType());
		});
	}

	private static ResultSet resultSet(List<Object[]> rows) {
		int[] row = { -1 };
		return proxy(ResultSet.class, (p, m, a) -> switch (m.getName()) {
		case "next" -> ++row[0] < rows.size();
		case "getString" -> {
			Object value = rows.get(row[0])[(Integer) a[0] - 1];
			yield value == null ? null : value.toString();
		}
		case "getInt" -> ((Number) rows.get(row[0])[(Integer) a[0] - 1]).intValue();
		case "getObject" -> rows.get(row[0])[(Integer) a[0] - 1];
		case "wasNull" -> false;
		default -> fallback(m.getReturnType());
		});
	}

	static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
		return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
	}

	static Object fallback(Class<?> type) {
		if (type == boolean.class) {
			return false;
		}
		if (type == int.class) {
			return 0;
		}
		if (type == long.class) {
			return 0L;
		}
		return null;
	}
}
