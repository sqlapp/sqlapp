/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.zos.purge;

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
import dev.sqlapp.data.db.dialect.db2.zos.Db2Zos12;
import dev.sqlapp.data.db.dialect.db2.zos.Db2Zos13;
import dev.sqlapp.data.db.maintenance.purge.CountMode;
import dev.sqlapp.data.db.maintenance.purge.ForeignKeyPolicy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeAction;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeFilter;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlan;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanner;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeRetention;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeStatement;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport.FailureKind;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableMetadata;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;

/**
 * SQL, catalog reading, table kinds, timeouts and failure classification of row
 * purge on Db2 for z/OS, without a server.
 */
class Db2ZosRowPurgeSupportTest {

	private static final Db2Zos13 DIALECT = new Db2Zos13();

	private final Db2ZosRowPurgeSupport support = new Db2ZosRowPurgeSupport(DIALECT);

	private static Table table(String name) {
		Table table = new Table(name);
		table.setSchemaName("APP");
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("CREATED_AT").setDataType(DataType.TIMESTAMP));
		table.getColumns().add(new Column("STATUS").setDataType(DataType.VARCHAR));
		return table;
	}

	private static RowPurgePlan plan(boolean skipLocked, List<RowPurgeFilter> filters) {
		RowPurgePolicy policy = new RowPurgePolicy("jobs", null, "APP", "JOBS", "CREATED_AT", ZoneId.of("UTC"),
				new RowPurgeRetention(RowPurgeRetention.Unit.DAY, 90), null, filters, RowPurgeAction.DELETE,
				new RowPurgePolicy.Execution(1000, 100000, Duration.ofMinutes(10), Duration.ZERO, false,
						ForeignKeyPolicy.DENY, skipLocked, 0));
		RowPurgeTableMetadata metadata = new RowPurgeTableMetadata(table("JOBS"), RowPurgeTableMetadata.Kind.REGULAR,
				Db2ZosRowPurgeSupport.STRATEGY, Set.of(), List.of(), List.of(), List.of());
		return new RowPurgePlanner().plan(policy, List.of(metadata), Instant.parse("2026-12-25T00:00:00Z"));
	}

	@Test
	void db2TwelveAndThirteenPurgeRowsWithARunLockInTheJvm() {
		assertInstanceOf(Db2ZosRowPurgeSupport.class, DIALECT.createRowPurgeSupport());
		assertInstanceOf(Db2ZosRowPurgeSupport.class, new Db2Zos12().createRowPurgeSupport());
		assertTrue(DIALECT.createRowPurgeSupport().isInJvmRunLock());
		Db2ZosMaintenanceSessionSupport v13 = (Db2ZosMaintenanceSessionSupport) DIALECT
				.createMaintenanceSessionSupport();
		Db2ZosMaintenanceSessionSupport v12 = (Db2ZosMaintenanceSessionSupport) new Db2Zos12()
				.createMaintenanceSessionSupport();
		assertTrue(v13.hasLockTimeout());
		assertFalse(v12.hasLockTimeout());
	}

	@Test
	void deletesABatchWithAFetchClauseWithoutACast() {
		RowPurgePlan plan = plan(false,
				List.of(new RowPurgeFilter("STATUS", RowPurgeFilter.Operator.EQUALS, List.of("CLOSED"))));
		assertFalse(plan.hasErrors(), plan.issues().toString());
		RowPurgeStatement statement = support.deleteStatement(plan);
		assertEquals("DELETE FROM \"APP\".\"JOBS\" WHERE \"CREATED_AT\" < ? AND \"STATUS\" = ? "
				+ "FETCH FIRST ? ROWS ONLY", statement.sql());
		assertEquals(List.of(RowPurgeStatement.Marker.CUTOFF, "CLOSED", RowPurgeStatement.Marker.LIMIT),
				statement.parameters());
		assertEquals("SELECT COUNT(*) FROM (SELECT 1 FROM \"APP\".\"JOBS\" WHERE \"CREATED_AT\" < ? AND \"STATUS\" = ? "
				+ "FETCH FIRST ? ROWS ONLY) s", support.countStatement(plan, CountMode.BOUNDED).sql());
		assertEquals("SELECT COUNT(*) FROM \"APP\".\"JOBS\" WHERE \"CREATED_AT\" < ? AND \"STATUS\" = ?",
				support.countStatement(plan, CountMode.EXACT).sql());
	}

	@Test
	void skipLockedIsUnsupported() {
		assertTrue(plan(true, List.of()).issues().stream()
				.anyMatch(i -> i.code() == RowPurgePlanIssue.Code.UNSUPPORTED_OPTION));
	}

	@Test
	void regularHistoryAndArchiveTablesArePurged() {
		List<RowPurgePlanIssue> issues = new ArrayList<>();
		assertEquals(RowPurgeTableMetadata.Kind.REGULAR, Db2ZosRowPurgeSupport.kind("T", "", "", false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.PARTITIONED, Db2ZosRowPurgeSupport.kind("T", "", "", true, issues));
		assertEquals(RowPurgeTableMetadata.Kind.REGULAR, Db2ZosRowPurgeSupport.kind("H", "", "", false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.REGULAR, Db2ZosRowPurgeSupport.kind("R", null, null, false, issues));
		assertTrue(issues.isEmpty());
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED,
				Db2ZosRowPurgeSupport.kind("T", "JOBS_HIST", "", false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED,
				Db2ZosRowPurgeSupport.kind("T", "", "JOBS_ARC", false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, Db2ZosRowPurgeSupport.kind("G", "", "", false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, Db2ZosRowPurgeSupport.kind("M", "", "", false, issues));
		assertEquals(4, issues.size());
		assertTrue(issues.getFirst().message().contains("history table JOBS_HIST"));
	}

	@Test
	void inspectsEveryTableWithFourCatalogQueries() throws SQLException {
		List<String> queries = new ArrayList<>();
		Connection connection = connection(queries, sql -> {
			if (sql.contains("FROM SYSIBM.SYSTABLES")) {
				return List.of(new Object[] { "APP", "JOBS", "T", "", "", 1, 270, 5, "2026-01-01-00.00.00.000000" },
						new Object[] { "APP", "AUDIT", "T", "AUDIT_HIST", "", 0, 270, 6, "2026-01-01" });
			}
			if (sql.contains("FROM SYSIBM.SYSINDEXES")) {
				return List.<Object[]>of(new Object[] { "APP", "JOBS", "IX_CREATED" });
			}
			if (sql.contains("FROM SYSIBM.SYSRELS")) {
				return List.<Object[]>of(new Object[] { "APP", "JOBS", "FK_STEP", "APP", "STEPS", "C" });
			}
			if (sql.contains("FROM SYSIBM.SYSTRIGGERS")) {
				return List.of(new Object[] { "APP", "JOBS", "TR_DEL" }, new Object[] { "APP", "JOBS", "TR_DEL" });
			}
			return List.of();
		});
		Table jobs = table("JOBS");
		jobs.getIndexes().add(new Index("IX_CREATED", jobs.getColumns().get("CREATED_AT")));
		jobs.getIndexes().add(new Index("IX_EXPR", jobs.getColumns().get("STATUS")));
		List<RowPurgeSupport.Inspection> inspections = support.inspect(connection,
				List.of(jobs, table("AUDIT"), table("MISSING")));
		assertEquals(4, queries.size());
		assertTrue(queries.stream().allMatch(q -> q.contains("(CREATOR = ? AND NAME = ?) OR")
				|| q.contains("(TBCREATOR = ? AND TBNAME = ?) OR") || q.contains("(REFTBCREATOR = ? AND REFTBNAME = ?)")
				|| q.contains("(TBOWNER = ? AND TBNAME = ?) OR")), queries.toString());
		assertEquals(2, inspections.size());
		RowPurgeTableMetadata metadata = inspections.getFirst().metadata();
		assertEquals(RowPurgeTableMetadata.Kind.PARTITIONED, metadata.kind());
		assertEquals(Db2ZosRowPurgeSupport.STRATEGY, metadata.strategy());
		assertEquals(Set.of("IX_CREATED"), metadata.rangeIndexNames());
		assertEquals("STEPS", metadata.incomingForeignKeys().getFirst().getTableName());
		assertEquals(CascadeRule.Cascade, metadata.incomingForeignKeys().getFirst().getDeleteRule());
		assertEquals(List.of("TR_DEL"), metadata.deleteTriggerNames());
		assertEquals((270L << 16) | 5, inspections.getFirst().identity().id());
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, inspections.get(1).metadata().kind());
		assertNull(inspections.get(1).metadata().strategy());
	}

	@Test
	void setsAndRestoresTheLockTimeoutOnDb2Thirteen() throws SQLException {
		List<String> executed = new ArrayList<>();
		int[] current = { 60 };
		Connection connection = connection(executed, sql -> {
			if (sql.startsWith("SET CURRENT LOCK TIMEOUT ")) {
				current[0] = Integer.parseInt(sql.substring("SET CURRENT LOCK TIMEOUT ".length()));
				return List.of();
			}
			return List.<Object[]>of(new Object[] { current[0] });
		});
		Db2ZosMaintenanceSessionSupport v13 = new Db2ZosMaintenanceSessionSupport(true);
		Map<String, String> saved = v13.setSessionTimeouts(connection, Duration.ofMillis(2500), Duration.ofSeconds(9));
		assertEquals(3, current[0]);
		assertEquals(Map.of(Db2ZosMaintenanceSessionSupport.LOCK_TIMEOUT, "60"), saved);
		assertTrue(v13.restoreSessionSettings(connection, saved));
		assertEquals(60, current[0]);
		assertEquals(32767, Db2ZosMaintenanceSessionSupport.lockTimeoutSeconds(Duration.ofDays(1)));
		assertEquals(0, Db2ZosMaintenanceSessionSupport.lockTimeoutSeconds(Duration.ZERO));
		executed.clear();
		Db2ZosMaintenanceSessionSupport v12 = new Db2ZosMaintenanceSessionSupport(false);
		assertEquals(Map.of(), v12.setSessionTimeouts(connection, Duration.ofSeconds(5), Duration.ofSeconds(9)));
		assertTrue(executed.isEmpty());
		assertEquals(10, v12.queryTimeoutSeconds(Duration.ofMillis(9001)));
	}

	@Test
	void reasonCodeTellsLockTimeoutsFromDeadlocks() {
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException(
				"DB2 SQL Error: SQLCODE=-911, SQLSTATE=40001, SQLERRMC=00C9008E;00000302;DB1.TS1, DRIVER=4.33.31",
				"40001", -911)));
		assertEquals(FailureKind.DEADLOCK, support.classify(new SQLException(
				"DB2 SQL Error: SQLCODE=-911, SQLSTATE=40001, SQLERRMC=00C90088;00000302;DB1.TS1, DRIVER=4.33.31",
				"40001", -911)));
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException(
				"DB2 SQL Error: SQLCODE=-913, SQLSTATE=57033, SQLERRMC=00C9008E;00000302, DRIVER=4.33.31", "57033",
				-913)));
		assertEquals(FailureKind.DEADLOCK, support.classify(new SQLException("rolled back", "40001", -911)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLException("interrupted", "57014", -952)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLTimeoutException("timeout")));
		assertEquals(FailureKind.CONSTRAINT, support.classify(new SQLException("restricted", "23504", -532)));
		assertEquals(FailureKind.CONNECTION, support.classify(new SQLException("link", "08001", -4499)));
		assertEquals(FailureKind.OTHER, support.classify(new SQLException("denied", "42501", -551)));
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
