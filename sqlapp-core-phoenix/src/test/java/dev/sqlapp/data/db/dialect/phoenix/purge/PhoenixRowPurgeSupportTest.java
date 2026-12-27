/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.phoenix.purge;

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
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.phoenix.DialectHolder;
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
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;

/**
 * SQL, catalog reading, warnings and failure classification of row purge on
 * Apache Phoenix, without a server.
 */
class PhoenixRowPurgeSupportTest {

	private final PhoenixRowPurgeSupport support = new PhoenixRowPurgeSupport(DialectHolder.defaultDialect4_7);

	private static Table table(String schema, String name) {
		Table table = new Table(name);
		table.setSchemaName(schema);
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("CREATED_AT").setDataType(DataType.TIMESTAMP));
		table.getColumns().add(new Column("STATUS").setDataType(DataType.VARCHAR));
		return table;
	}

	@Test
	void phoenixFourSevenAndLaterPurgeRowsWithARunLockInTheJvm() {
		assertNull(DialectHolder.defaultDialect4_3.createRowPurgeSupport());
		for (var dialect : List.of(DialectHolder.defaultDialect4_7, DialectHolder.defaultDialect4_9,
				DialectHolder.defaultDialect5_3_1)) {
			assertInstanceOf(PhoenixRowPurgeSupport.class, dialect.createRowPurgeSupport());
			assertInstanceOf(PhoenixMaintenanceSessionSupport.class, dialect.createMaintenanceSessionSupport());
		}
		assertTrue(support.isInJvmRunLock());
	}

	@Test
	void deletesABatchWithALimitAndTheCutoffAsTheTimestampOfItsInstant() {
		RowPurgePolicy policy = new RowPurgePolicy("jobs", null, null, "JOBS", "CREATED_AT", ZoneId.of("Asia/Tokyo"),
				new RowPurgeRetention(RowPurgeRetention.Unit.DAY, 90), null,
				List.of(new RowPurgeFilter("STATUS", RowPurgeFilter.Operator.EQUALS, List.of("CLOSED"))),
				RowPurgeAction.DELETE, new RowPurgePolicy.Execution(1000, 100000, Duration.ofMinutes(10),
						Duration.ZERO, false, ForeignKeyPolicy.DENY, false, 0));
		RowPurgePlan plan = new RowPurgePlanner().plan(policy,
				List.of(new RowPurgeTableMetadata(table(null, "JOBS"), RowPurgeTableMetadata.Kind.REGULAR,
						PhoenixRowPurgeSupport.STRATEGY, Set.of(), List.of(), List.of(), List.of())),
				Instant.parse("2026-12-25T00:00:00Z"));
		assertFalse(plan.hasErrors(), plan.issues().toString());
		RowPurgeStatement delete = support.deleteStatement(plan);
		assertEquals("DELETE FROM \"JOBS\" WHERE \"CREATED_AT\" < ? AND \"STATUS\" = ? LIMIT ?", delete.sql());
		assertEquals(List.of(new RowPurgeStatement.TimestampCutoff(ZoneId.of("Asia/Tokyo")), "CLOSED",
				RowPurgeStatement.Marker.LIMIT), delete.parameters());
		assertEquals("SELECT COUNT(*) FROM (SELECT \"CREATED_AT\" FROM \"JOBS\" WHERE \"CREATED_AT\" < ? "
				+ "AND \"STATUS\" = ? LIMIT ?) s", support.countStatement(plan, CountMode.BOUNDED).sql());
		assertEquals("SELECT COUNT(*) FROM \"JOBS\" WHERE \"CREATED_AT\" < ? AND \"STATUS\" = ?",
				support.countStatement(plan, CountMode.EXACT).sql());
	}

	@Test
	void warnsOnTablesThatAreNotTransactional() {
		List<RowPurgePlanIssue> issues = new ArrayList<>();
		assertEquals(RowPurgeTableMetadata.Kind.REGULAR, PhoenixRowPurgeSupport.kind("u", true, issues));
		assertTrue(issues.isEmpty());
		assertEquals(RowPurgeTableMetadata.Kind.REGULAR, PhoenixRowPurgeSupport.kind("u", false, issues));
		assertEquals(RowPurgePlanIssue.Code.CONCURRENT_UPDATE_UNDETECTED, issues.getFirst().code());
		assertFalse(issues.getFirst().isError());
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, PhoenixRowPurgeSupport.kind("v", false, issues));
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, PhoenixRowPurgeSupport.kind("s", true, issues));
	}

	@Test
	void inspectsEveryTableWithOneCatalogQuery() throws SQLException {
		List<String> queries = new ArrayList<>();
		List<Object> bound = new ArrayList<>();
		Connection connection = connection(queries, bound, List.of(new Object[] { null, "JOBS", "u", Boolean.TRUE },
				new Object[] { "APP", "EVENTS", "u", null }));
		Table jobs = table(null, "JOBS");
		Index active = new Index("IX_CREATED", jobs.getColumns().get("CREATED_AT"));
		active.getSpecifics().put(PhoenixRowPurgeSupport.INDEX_STATE, "a");
		Index building = new Index("IX_STATUS", jobs.getColumns().get("STATUS"));
		building.getSpecifics().put(PhoenixRowPurgeSupport.INDEX_STATE, "b");
		jobs.getIndexes().add(active);
		jobs.getIndexes().add(building);
		List<RowPurgeSupport.Inspection> inspections = support.inspect(connection,
				List.of(jobs, table("APP", "EVENTS"), table("APP", "MISSING")));
		assertEquals(1, queries.size());
		assertTrue(queries.getFirst().contains(
				"((TABLE_SCHEM IS NULL AND TABLE_NAME = ?) OR (TABLE_SCHEM = ? AND TABLE_NAME = ?) OR "
						+ "(TABLE_SCHEM = ? AND TABLE_NAME = ?))"),
				queries.getFirst());
		assertEquals(List.of("JOBS", "APP", "EVENTS", "APP", "MISSING"), bound);
		assertEquals(2, inspections.size());
		RowPurgeTableMetadata metadata = inspections.getFirst().metadata();
		assertEquals(Set.of("IX_CREATED"), metadata.rangeIndexNames());
		assertTrue(metadata.issues().isEmpty());
		assertEquals(".JOBS", inspections.getFirst().identity().uid());
		assertEquals(RowPurgePlanIssue.Code.CONCURRENT_UPDATE_UNDETECTED,
				inspections.get(1).metadata().issues().getFirst().code());
	}

	@Test
	void namesTheClusterWithoutCredentials() {
		assertEquals("zk1,zk2:2181:/hbase",
				PhoenixMaintenanceSessionSupport.cluster("jdbc:phoenix:zk1,zk2:2181:/hbase:svc@EXAMPLE.COM:/etc/k.keytab"));
		assertEquals("zk1:/hbase", PhoenixMaintenanceSessionSupport.cluster("jdbc:phoenix:zk1:/hbase"));
		assertEquals("zk1", PhoenixMaintenanceSessionSupport.cluster("jdbc:phoenix:zk1;phoenix.schema.isNamespaceMappingEnabled=true"));
		assertEquals("zk1:2181", PhoenixMaintenanceSessionSupport.cluster("jdbc:phoenix+zk:zk1:2181"));
		assertEquals("http://pqs:8765", PhoenixMaintenanceSessionSupport
				.cluster("jdbc:phoenix:thin:url=http://user:secret@pqs:8765;serialization=PROTOBUF"));
		assertNull(PhoenixMaintenanceSessionSupport.cluster(null));
	}

	@Test
	void classifiesTimeouts() {
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLTimeoutException("timed out")));
		assertEquals(FailureKind.STATEMENT_TIMEOUT,
				support.classify(new SQLException("ERROR 6000 (TIM01): Operation timed out.", "TIM01", 6000)));
		assertEquals(FailureKind.OTHER, support.classify(new SQLException("ERROR 729", "LIM01", 729)));
	}

	private static Connection connection(List<String> queries, List<Object> bound, List<Object[]> rows) {
		return proxy(Connection.class, (p, m, a) -> m.getName().equals("prepareStatement")
				? proxy(PreparedStatement.class, (sp, sm, sa) -> switch (sm.getName()) {
				case "setString" -> {
					bound.add(sa[1]);
					yield null;
				}
				case "executeQuery" -> {
					queries.add((String) a[0]);
					yield resultSet(rows);
				}
				default -> fallback(sm.getReturnType());
				})
				: fallback(m.getReturnType()));
	}

	private static ResultSet resultSet(List<Object[]> rows) {
		int[] row = { -1 };
		return proxy(ResultSet.class, (p, m, a) -> switch (m.getName()) {
		case "next" -> ++row[0] < rows.size();
		case "getString" -> (String) rows.get(row[0])[(Integer) a[0] - 1];
		case "getObject" -> rows.get(row[0])[(Integer) a[0] - 1];
		default -> fallback(m.getReturnType());
		});
	}

	private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
		return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
	}

	private static Object fallback(Class<?> type) {
		if (type == boolean.class) {
			return false;
		}
		if (type == int.class) {
			return 0;
		}
		return null;
	}
}
