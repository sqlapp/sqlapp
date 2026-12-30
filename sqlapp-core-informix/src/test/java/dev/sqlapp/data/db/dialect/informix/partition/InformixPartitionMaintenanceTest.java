/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.partition;

import static dev.sqlapp.data.db.dialect.informix.metadata.InformixTableReader.INFORMIX_FRAGMENT_EXPRESSION;
import static dev.sqlapp.data.db.dialect.informix.metadata.InformixTableReader.INFORMIX_FRAGMENT_HEADER;
import static dev.sqlapp.data.db.dialect.informix.metadata.InformixTableReader.INFORMIX_FRAGMENT_STRATEGY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.informix.DialectHolder;
import dev.sqlapp.data.db.maintenance.partition.DefaultPartitionRows;
import dev.sqlapp.data.db.maintenance.partition.DefaultRowMovePolicy;
import dev.sqlapp.data.db.maintenance.partition.ExistingPartition;
import dev.sqlapp.data.db.maintenance.partition.IdentifierLimit;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport;
import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionBoundValue;
import dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory;
import dev.sqlapp.data.db.maintenance.partition.PartitionEnvironment;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiry;
import dev.sqlapp.data.db.maintenance.partition.PartitionInterval;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.db.maintenance.partition.PartitionMaintenance;
import dev.sqlapp.data.db.maintenance.partition.PartitionMaintenanceResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionOperation;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanOptions;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult;
import dev.sqlapp.data.db.maintenance.partition.PlannedPartition;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Partition;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.PartitioningType;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

class InformixPartitionMaintenanceTest {

	private static final Dialect INFORMIX = DialectHolder.defaultDialect;

	private static final PartitionEnvironment ENV = new PartitionEnvironment("Informix Dynamic Server", "14.10.FC9",
			IdentifierLimit.bytes(InformixPartitionInspector.MAX_IDENTIFIER_BYTES, StandardCharsets.UTF_8));

	@Test
	void dialectProvidesInformixPartitionComponents() {
		assertInstanceOf(InformixPartitionInspector.class, INFORMIX.createPartitionInspector());
		assertInstanceOf(InformixPartitionDdlFactory.class, INFORMIX.createPartitionDdlFactory());
		assertInstanceOf(InformixPartitionApplySupport.class, INFORMIX.createPartitionApplySupport());
		assertEquals(
				Set.of(PartitionOperation.CREATE_RANGE, PartitionOperation.CREATE_RANGE_UNBOUNDED,
						PartitionOperation.CREATE_RANGE_MOVING_DEFAULT_ROWS, PartitionOperation.DETACH,
						PartitionOperation.DROP_TABLE, PartitionOperation.INITIALIZE),
				INFORMIX.createPartitionDdlFactory().supportedOperations());
		assertTrue(INFORMIX.createPartitionDdlFactory().nativeDefaultRowMove());
		assertTrue(INFORMIX.createPartitionDdlFactory().isCreateTransactional());
		assertFalse(INFORMIX.createPartitionDdlFactory().requiresNoTransaction(PartitionDdlFactory.DetachMode.NORMAL));
	}

	@Test
	void plansDateExpressionPartitionsAndGeneratesMdyAddAndDetachDdl() {
		Table table = dateFragmentedTable("informix", "events", "created_at", "rootdbs",
				fragment("events_p202601",
						"((created_at >= DATE ('01/01/2026' ) ) AND (created_at < DATE ('02/01/2026' ) ) )", "rootdbs"),
				fragment("events_p202603", "(created_at >= MDY(3, 1, 2026) AND created_at < MDY(4, 1, 2026))",
						"rootdbs"));

		Catalog catalog = catalogOf(table);
		PartitionPolicy policy = new PartitionPolicy("events-monthly", "informix", "events", PartitionInterval.MONTH,
				ZoneId.of("UTC"), 1, 2, null,
				new PartitionExpiry(PartitionExpiry.Action.DETACH, PartitionExpiry.Mode.NORMAL, 1, false, null, null),
				null, null, null);

		PartitionMaintenanceResult result = PartitionMaintenance.plan(catalog, List.of(policy),
				new PartitionPlanOptions(INFORMIX, ENV, Instant.parse("2026-04-15T00:00:00Z")));

		assertEquals(1, result.results().size());
		PartitionPolicyResult pr = result.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, pr.status(), () -> "issues=" + pr.issues());
		// Informix has no server-side named lock: the plan says so
		assertTrue(pr.issues().stream().anyMatch(i -> i.code() == PartitionPlanIssue.Code.IN_JVM_RUN_LOCK
				&& i.severity() == PartitionPlanIssue.Severity.WARNING), () -> pr.issues().toString());

		List<PlannedPartition> creates = pr.plan().creates();
		assertEquals(2, creates.size());
		assertEquals("events_p202604", creates.get(0).name());
		assertEquals(
				"ALTER FRAGMENT ON TABLE \"informix\".\"events\" ADD PARTITION \"events_p202604\""
						+ " (\"created_at\" >= MDY(4, 1, 2026) AND \"created_at\" < MDY(5, 1, 2026)) IN \"rootdbs\"",
				creates.get(0).sql().getFirst().getSqlText());
		assertEquals("events_p202605", creates.get(1).name());
		assertEquals(
				"ALTER FRAGMENT ON TABLE \"informix\".\"events\" ADD PARTITION \"events_p202605\""
						+ " (\"created_at\" >= MDY(5, 1, 2026) AND \"created_at\" < MDY(6, 1, 2026)) IN \"rootdbs\"",
				creates.get(1).sql().getFirst().getSqlText());

		List<PlannedPartition> detaches = pr.plan().expiries();
		assertEquals(1, detaches.size());
		assertEquals("events_p202601", detaches.getFirst().name());
		assertEquals(
				"ALTER FRAGMENT ON TABLE \"informix\".\"events\" DETACH PARTITION \"events_p202601\" \"events_p202601\"",
				detaches.getFirst().sql().getFirst().getSqlText());
	}

	@Test
	void plansDateTimePartitionsMatchingColumnQualifierAndSupportsHourInterval() {
		Table table = dateTimeFragmentedTable("informix", "metrics", "recorded_at", "DATETIME YEAR TO FRACTION(3)",
				"datadbs",
				fragment("metrics_p2026041500",
						"(recorded_at >= DATETIME(2026-04-15 00:00:00.000) YEAR TO FRACTION(3)"
								+ " AND recorded_at < DATETIME(2026-04-15 01:00:00.000) YEAR TO FRACTION(3))",
						"datadbs"));

		PartitionPolicy policy = new PartitionPolicy("metrics-hourly", "informix", "metrics", PartitionInterval.HOUR,
				ZoneId.of("UTC"), 1, null, null, null, null, null, null);

		PartitionMaintenanceResult result = PartitionMaintenance.plan(catalogOf(table), List.of(policy),
				new PartitionPlanOptions(INFORMIX, ENV, Instant.parse("2026-04-15T00:30:00Z")));

		PartitionPolicyResult pr = result.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, pr.status(), () -> "issues=" + pr.issues());
		assertEquals(1, pr.plan().creates().size());
		assertEquals("metrics_p2026041501", pr.plan().creates().getFirst().name());
		assertEquals("ALTER FRAGMENT ON TABLE \"informix\".\"metrics\" ADD PARTITION \"metrics_p2026041501\""
				+ " (\"recorded_at\" >= DATETIME(2026-04-15 01:00:00.000) YEAR TO FRACTION(3)"
				+ " AND \"recorded_at\" < DATETIME(2026-04-15 02:00:00.000) YEAR TO FRACTION(3)) IN \"datadbs\"",
				pr.plan().creates().getFirst().sql().getFirst().getSqlText());
	}

	@Test
	void appendsBeforeRemainderClauseAndGuardsDefaultRows() {
		Table table = dateFragmentedTable(
				"informix", "events", "created_at", "rootdbs", fragment("events_p202603",
						"(created_at >= MDY(3, 1, 2026) AND created_at < MDY(4, 1, 2026))", "rootdbs"),
				fragment("events_rem", "REMAINDER", "rootdbs"));

		DefaultPartitionRows.Reader nonEmptyReader = new DefaultPartitionRows.Reader() {
			@Override
			public DefaultPartitionRows.Facts facts(Table parent, ExistingPartition defaultPartition) {
				throw new AssertionError("nativeDefaultRowMove should not call facts()");
			}

			@Override
			public List<Long> count(Table parent, ExistingPartition defaultPartition, PartitionKey key,
					List<PartitionBound> bounds, long limit) {
				return List.of(5L);
			}
		};

		// Without defaultPartition.moveRows -> DEFAULT_PARTITION_HAS_ROWS
		PartitionPolicy noMove = new PartitionPolicy("events-monthly", "informix", "events", PartitionInterval.MONTH,
				ZoneId.of("UTC"), 0, null, null, null, null, null, null);
		PartitionPolicyResult blocked = PartitionMaintenance
				.plan(catalogOf(table), List.of(noMove),
						new PartitionPlanOptions(INFORMIX, ENV, Instant.parse("2026-04-10T00:00:00Z"), nonEmptyReader))
				.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.VALIDATION_FAILED, blocked.status());
		assertTrue(blocked.issues().stream()
				.anyMatch(i -> i.code() == PartitionPlanIssue.Code.DEFAULT_PARTITION_HAS_ROWS));

		// With defaultPartition.moveRows and maxRows >= 5 -> planned with BEFORE
		// "events_rem"
		PartitionPolicy allowMove = new PartitionPolicy("events-monthly", "informix", "events", PartitionInterval.MONTH,
				ZoneId.of("UTC"), 0, null, null, null, DefaultRowMovePolicy.move(100), null, null);
		PartitionPolicyResult allowed = PartitionMaintenance
				.plan(catalogOf(table), List.of(allowMove),
						new PartitionPlanOptions(INFORMIX, ENV, Instant.parse("2026-04-10T00:00:00Z"), nonEmptyReader))
				.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, allowed.status(), () -> "issues=" + allowed.issues());
		assertEquals(1, allowed.plan().creates().size());
		assertEquals(
				"ALTER FRAGMENT ON TABLE \"informix\".\"events\" ADD PARTITION \"events_p202604\""
						+ " (\"created_at\" >= MDY(4, 1, 2026) AND \"created_at\" < MDY(5, 1, 2026))"
						+ " IN \"rootdbs\" BEFORE \"events_rem\"",
				allowed.plan().creates().getFirst().sql().getFirst().getSqlText());
		assertNotNull(allowed.plan().creates().getFirst().defaultRowMove());
		assertEquals(5L, allowed.plan().creates().getFirst().defaultRowMove().rows());
	}

	@Test
	void generatesCountRowsAndDropTableSql() {
		Table table = dateFragmentedTable("informix", "events", "created_at", "rootdbs", fragment("events_p202603",
				"(created_at >= MDY(3, 1, 2026) AND created_at < MDY(4, 1, 2026))", "rootdbs"));
		InformixPartitionDdlFactory factory = new InformixPartitionDdlFactory(INFORMIX);
		PartitionBound bound = PartitionBound.range(
				List.of(PartitionBoundValue.of("2026-04-01", LocalDate.of(2026, 4, 1))),
				List.of(PartitionBoundValue.of("2026-05-01", LocalDate.of(2026, 5, 1))), null);
		String countSql = factory.countRows(table, PartitionKey.column("created_at", LocalDate.class), List.of(bound),
				101);
		assertEquals("SELECT (SELECT COUNT(*) FROM (SELECT FIRST 101 1 FROM \"informix\".\"events\""
				+ " WHERE \"created_at\" >= MDY(4, 1, 2026) AND \"created_at\" < MDY(5, 1, 2026)))"
				+ " FROM sysmaster:sysdual", countSql);

		Table detached = new Table("events_p202601").setSchemaName("informix");
		assertEquals("DROP TABLE \"informix\".\"events_p202601\"", factory.dropTable(detached).getFirst().getSqlText());
	}

	@Test
	void rejectsIntervalFragmentationAndTypedSubtablesAsUnsupported() {
		Table intervalTable = new Table("auto_events").setSchemaName("informix");
		intervalTable.getColumns().add(new Column("created_at").setDataType(DataType.DATE));
		Partitioning p = new Partitioning();
		p.setPartitioningType(PartitioningType.Range);
		p.getSpecifics().put(INFORMIX_FRAGMENT_STRATEGY, "N");
		p.getSpecifics().put(INFORMIX_FRAGMENT_HEADER + "-3", "created_at");
		p.getSpecifics().put(INFORMIX_FRAGMENT_HEADER + "-2", "INTERVAL(1) MONTH TO MONTH");
		p.getSpecifics().put(INFORMIX_FRAGMENT_HEADER + "-1", "rootdbs");
		p.getPartitions().add(fragment("p0", "VALUES < DATE('2026-01-01')", "rootdbs"));
		intervalTable.setPartitioning(p);

		PartitionPolicy policy = new PartitionPolicy("auto", "informix", "auto_events", PartitionInterval.MONTH,
				ZoneId.of("UTC"), 1, null, null, null, null, null, null);
		PartitionPolicyResult res = PartitionMaintenance
				.plan(catalogOf(intervalTable), List.of(policy),
						new PartitionPlanOptions(INFORMIX, ENV, Instant.parse("2026-04-01T00:00:00Z")))
				.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.UNSUPPORTED, res.status());

		Table subtable = dateFragmentedTable("informix", "child_events", "created_at", "rootdbs",
				fragment("p1", "(created_at >= MDY(3, 1, 2026) AND created_at < MDY(4, 1, 2026))", "rootdbs"));
		subtable.getInherits().add(new Table("parent_events").setSchemaName("informix"));
		PartitionPolicy subPolicy = new PartitionPolicy("sub", "informix", "child_events", PartitionInterval.MONTH,
				ZoneId.of("UTC"), 1, null, null, null, null, null, null);
		PartitionPolicyResult subRes = PartitionMaintenance
				.plan(catalogOf(subtable), List.of(subPolicy),
						new PartitionPlanOptions(INFORMIX, ENV, Instant.parse("2026-04-01T00:00:00Z")))
				.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.UNSUPPORTED, subRes.status());
	}

	@Test
	void rejectsNonHalfOpenPredicatesAndParsesVariantExpressions() {
		InformixPartitionKeys.Key dateKey = new InformixPartitionKeys.Key(InformixPartitionKeys.Key.Kind.DATE,
				"created_at", null);

		// Reversed order & flipped comparison & quoted identifier
		PartitionBound flipped = dateKey
				.parseBound("((\"created_at\" < '2026-02-01'::DATE) AND (MDY(1, 1, 2026) <= \"created_at\"))");
		assertEquals(PartitionBound.Type.RANGE, flipped.type());
		assertEquals("2026-01-01", flipped.lower().getFirst().literal());
		assertEquals("2026-02-01", flipped.upper().getFirst().literal());

		// One-sided upper bound -> [MINVALUE, 2026-01-01)
		PartitionBound minBound = dateKey.parseBound("(created_at < MDY(1, 1, 2026))");
		assertEquals(PartitionBound.Type.RANGE, minBound.type());
		assertEquals(PartitionBoundValue.Kind.MINVALUE, minBound.lower().getFirst().kind());
		assertEquals("2026-01-01", minBound.upper().getFirst().literal());

		// Inclusive upper bound (<=) or exclusive lower bound (>) must be UNKNOWN
		assertEquals(PartitionBound.Type.UNKNOWN,
				dateKey.parseBound("(created_at >= MDY(1, 1, 2026) AND created_at <= MDY(1, 31, 2026))").type());
		assertEquals(PartitionBound.Type.UNKNOWN,
				dateKey.parseBound("(created_at > MDY(1, 1, 2026) AND created_at < MDY(2, 1, 2026))").type());
		assertEquals(PartitionBound.Type.UNKNOWN,
				dateKey.parseBound("(created_at < MDY(1, 1, 2026) OR created_at >= MDY(3, 1, 2026))").type());

		// DATETIME YEAR TO DAY rejects sub-day boundaries
		assertThrows(IllegalArgumentException.class, () -> InformixPartitionKeys.DateTimeQualifier.YEAR_TO_DAY
				.formatLiteral(LocalDateTime.of(2026, 4, 15, 1, 0)));
	}

	@Test
	void infersExpressionKeyColumnForSingleColumnFragmentByExpression() {
		Table table = new Table("events").setSchemaName("informix");
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		table.getColumns().add(new Column("created_at").setDataType(DataType.DATE));
		Partitioning p = new Partitioning();
		p.getSpecifics().put(INFORMIX_FRAGMENT_STRATEGY, "E");
		p.getPartitions()
				.add(fragment("p1", "(created_at >= MDY(1, 1, 2026) AND created_at < MDY(2, 1, 2026))", "rootdbs"));
		p.getPartitions().add(fragment("p_rem", "REMAINDER", "rootdbs"));
		table.setPartitioning(p);

		Column inferred = InformixPartitionKeys.inferExpressionKeyColumn(table);
		assertNotNull(inferred);
		assertEquals("created_at", inferred.getName());
	}

	@Test
	void classifiesInformixErrorsAndEnforcesCooperativeLocks() throws Exception {
		InformixPartitionApplySupport support = new InformixPartitionApplySupport();
		assertEquals(PartitionApplySupport.FailureKind.LOCK_TIMEOUT,
				support.classify(new SQLException("Lock timeout", "IX000", -154)));
		assertEquals(PartitionApplySupport.FailureKind.LOCK_TIMEOUT,
				support.classify(new SQLException("Deadlock", "IX000", -143)));
		assertEquals(PartitionApplySupport.FailureKind.STATEMENT_TIMEOUT,
				support.classify(new SQLException("Interrupted", "IX000", -213)));
		assertEquals(PartitionApplySupport.FailureKind.CONNECTION,
				support.classify(new SQLException("Attempt to connect failed", "08001", -908)));
		assertEquals(PartitionApplySupport.FailureKind.CONNECTION,
				support.classify(new SQLNonTransientConnectionException("closed")));
		assertEquals(PartitionApplySupport.FailureKind.DDL_ERROR,
				support.classify(new SQLException("Syntax error", "42000", -201)));
		assertEquals(30, support.queryTimeoutSeconds(Duration.ofSeconds(30)));
		assertEquals(1, support.queryTimeoutSeconds(Duration.ofMillis(250)));

		Connection conn1 = mockIdentityConnection("testdb", "host1", "informix");
		Connection conn2 = mockIdentityConnection("testdb", "host1", "informix");
		TableIdentity parent = new TableIdentity(101L, "informix", "events");

		assertTrue(support.tryLock(conn1, parent));
		assertFalse(support.tryLock(conn2, parent));
		support.transactionEnded(conn1);
		assertTrue(support.tryLock(conn2, parent));
		support.runEnded(conn2);
	}

	private static Table dateFragmentedTable(String schema, String name, String keyCol, String dbspace,
			Partition... fragments) {
		Table table = new Table(name).setSchemaName(schema);
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column(keyCol).setDataType(DataType.DATE).setNotNull(true));
		Partitioning p = new Partitioning();
		p.setPartitioningType(PartitioningType.Range);
		p.getPartitioningColumns().add(table.getColumns().get(keyCol));
		p.getSpecifics().put(INFORMIX_FRAGMENT_STRATEGY, "E");
		for (Partition f : fragments) {
			if (f.getTableSpaceName() == null) {
				f.setTableSpaceName(dbspace);
			}
			p.getPartitions().add(f);
		}
		table.setPartitioning(p);
		return table;
	}

	private static Table dateTimeFragmentedTable(String schema, String name, String keyCol, String typeName,
			String dbspace, Partition... fragments) {
		Table table = new Table(name).setSchemaName(schema);
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		Column col = new Column(keyCol).setDataType(DataType.DATETIME).setDataTypeName(typeName).setNotNull(true);
		table.getColumns().add(col);
		Partitioning p = new Partitioning();
		p.setPartitioningType(PartitioningType.Range);
		p.getPartitioningColumns().add(col);
		p.getSpecifics().put(INFORMIX_FRAGMENT_STRATEGY, "E");
		for (Partition f : fragments) {
			if (f.getTableSpaceName() == null) {
				f.setTableSpaceName(dbspace);
			}
			p.getPartitions().add(f);
		}
		table.setPartitioning(p);
		return table;
	}

	private static Partition fragment(String name, String expr, String dbspace) {
		Partition p = new Partition(name).setTableSpaceName(dbspace);
		p.getSpecifics().put(INFORMIX_FRAGMENT_EXPRESSION, expr);
		return p;
	}

	private static Catalog catalogOf(Table... tables) {
		Catalog catalog = new Catalog("testdb");
		catalog.setDialect(INFORMIX);
		for (Table t : tables) {
			Schema schema = catalog.getSchemas().get(t.getSchemaName());
			if (schema == null) {
				schema = new Schema(t.getSchemaName());
				catalog.getSchemas().add(schema);
			}
			schema.getTables().add(t);
		}
		return catalog;
	}

	private static Connection mockIdentityConnection(String db, String host, String server) {
		ResultSet rs = (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(),
				new Class<?>[] { ResultSet.class }, (proxy, method, args) -> switch (method.getName()) {
				case "next" -> true;
				case "getString" -> switch ((Integer) args[0]) {
				case 1 -> db;
				case 2 -> host;
				case 3 -> server;
				default -> null;
				};
				case "close" -> null;
				default -> null;
				});
		Statement st = (Statement) Proxy.newProxyInstance(Statement.class.getClassLoader(),
				new Class<?>[] { Statement.class }, (proxy, method, args) -> switch (method.getName()) {
				case "executeQuery" -> rs;
				case "execute" -> false;
				case "close" -> null;
				default -> null;
				});
		return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> switch (method.getName()) {
				case "createStatement" -> st;
				case "isClosed" -> false;
				case "close" -> null;
				default -> null;
				});
	}
}
