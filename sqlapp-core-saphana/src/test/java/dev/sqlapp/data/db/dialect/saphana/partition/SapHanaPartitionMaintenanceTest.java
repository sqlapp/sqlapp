/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.saphana.DialectHolder;
import dev.sqlapp.data.db.maintenance.partition.DefaultPartitionRows;
import dev.sqlapp.data.db.maintenance.partition.DefaultRowMovePolicy;
import dev.sqlapp.data.db.maintenance.partition.ExistingPartition;
import dev.sqlapp.data.db.maintenance.partition.IdentifierLimit;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport.FailureKind;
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
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Partition;
import dev.sqlapp.data.schemas.PartitioningType;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

/**
 * Unit tests for SAP HANA 2.0 partition maintenance (inspector, DDL factory,
 * planner integration, and apply support).
 */
class SapHanaPartitionMaintenanceTest {

	private static final Dialect DIALECT = DialectHolder.defaultDialect;
	private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
	private static final PartitionEnvironment ENV = new PartitionEnvironment("HDB", "2.00.088.00",
			IdentifierLimit.characters(SapHanaPartitionInspector.MAX_IDENTIFIER_CHARACTERS));

	private static Table dateTable(boolean withOthers) {
		Table table = new Table("ORDERS");
		table.setSchemaName("APP");
		table.setDialect(DIALECT);
		table.setTableDataStoreType(Table.TableDataStoreType.Column);
		table.getColumns().add("ID", c -> c.setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add("CREATED_AT", c -> c.setDataType(DataType.DATE).setNotNull(true));
		table.toPartitioning();
		table.getPartitioning().setPartitioningType(PartitioningType.Range);
		table.getPartitioning().getPartitioningColumns().add("CREATED_AT");
		table.getPartitioning().getPartitions()
				.add(new Partition("1").setLowValue("20261001").setHighValue("20261101"));
		table.getPartitioning().getPartitions()
				.add(new Partition("2").setLowValue("20261101").setHighValue("20261201"));
		if (withOthers) {
			table.getPartitioning().getPartitions().add(new Partition("3"));
		}
		return table;
	}

	private static Table timestampTable(DataType dataType) {
		Table table = new Table("EVENTS");
		table.setSchemaName("APP");
		table.setDialect(DIALECT);
		table.setTableDataStoreType(Table.TableDataStoreType.Column);
		table.getColumns().add("ID", c -> c.setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add("CREATED_AT", c -> c.setDataType(dataType).setNotNull(true));
		table.toPartitioning();
		table.getPartitioning().setPartitioningType(PartitioningType.Range);
		table.getPartitioning().getPartitioningColumns().add("CREATED_AT");
		table.getPartitioning().getPartitions()
				.add(new Partition("1").setLowValue("20261101").setHighValue("20261201"));
		table.getPartitioning().getPartitions().add(new Partition("2"));
		return table;
	}

	private static Catalog catalogOf(Table... tables) {
		Catalog catalog = new Catalog();
		catalog.setDialect(DIALECT);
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

	@Test
	void wiresPartitionMaintenanceOnSapHanaAndCloudDialects() {
		for (Dialect d : List.of(DialectHolder.defaultDialect, DialectHolder.cloudDialect)) {
			assertNotNull(d.createPartitionInspector());
			assertNotNull(d.createPartitionDdlFactory());
			assertNotNull(d.createPartitionApplySupport());
		}
	}

	@Test
	void inspectorValidatesUnsupportedTableShapes() {
		SapHanaPartitionInspector inspector = new SapHanaPartitionInspector();

		Table rowTable = dateTable(false);
		rowTable.setTableDataStoreType(Table.TableDataStoreType.Row);
		assertTrue(inspector.validateTable(rowTable, List.of(rowTable)).stream().anyMatch(PartitionPlanIssue::isError));

		Table definitionBacked = dateTable(false);
		definitionBacked.getSpecifics().put("PARTITIONING_REPRESENTATION", "DEFINITION");
		assertTrue(inspector.validateTable(definitionBacked, List.of(definitionBacked)).stream()
				.anyMatch(PartitionPlanIssue::isError));

		Table subpartitioned = dateTable(false);
		subpartitioned.getPartitioning().setSubPartitioningType(PartitioningType.Range);
		assertTrue(inspector.validateTable(subpartitioned, List.of(subpartitioned)).stream()
				.anyMatch(PartitionPlanIssue::isError));

		Table dynamicFlag = dateTable(true);
		dynamicFlag.getPartitioning().getPartitions().getLast().getSpecifics().put("IS_DYNAMIC", "TRUE");
		assertTrue(inspector.validateTable(dynamicFlag, List.of(dynamicFlag)).stream()
				.anyMatch(PartitionPlanIssue::isError));

		Table dynamicInterval = dateTable(true);
		dynamicInterval.getPartitioning().getPartitions().getLast().getSpecifics().put("DYNAMIC_RANGE_INTERVAL",
				"1 MONTH");
		assertTrue(inspector.validateTable(dynamicInterval, List.of(dynamicInterval)).stream()
				.anyMatch(PartitionPlanIssue::isError));

		Table valid = dateTable(true);
		assertTrue(inspector.validateTable(valid, List.of(valid)).isEmpty());
	}

	@Test
	void inspectorParsesRangeBoundsOthersUnboundedAndSingleValue() {
		Table table = dateTable(true);
		table.getPartitioning().getPartitions().add(0, new Partition("0").setHighValue("'2026-10-01'"));
		table.getPartitioning().getPartitions()
				.add(new Partition("4").setLowValue("DATE '2027-01-01'").setHighValue("DATE '2027-01-01'"));

		SapHanaPartitionInspector inspector = new SapHanaPartitionInspector();
		List<ExistingPartition> parts = inspector.partitionsOf(table, List.of(table));
		assertEquals(5, parts.size());

		// Unbounded lower: VALUES < '2026-10-01'
		assertEquals(PartitionBound.Type.RANGE, parts.get(0).bound().type());
		assertEquals(PartitionBoundValue.Kind.MINVALUE, parts.get(0).bound().lower().get(0).kind());
		assertEquals("2026-10-01", parts.get(0).bound().upper().get(0).literal());

		// Bounded range
		assertEquals("2026-10-01", parts.get(1).bound().lower().get(0).literal());
		assertEquals("2026-11-01", parts.get(1).bound().upper().get(0).literal());

		// OTHERS -> DEFAULT
		assertEquals(PartitionBound.Type.DEFAULT, parts.get(3).bound().type());

		// Single-value partition -> UNKNOWN
		assertEquals(PartitionBound.Type.UNKNOWN, parts.get(4).bound().type());

		// Compact yyyyMMdd on TIMESTAMP / SECONDDATE normalizes to midnight ISO
		// timestamp
		List<ExistingPartition> tsParts = inspector.partitionsOf(timestampTable(DataType.TIMESTAMP), List.of());
		assertEquals("2026-11-01 00:00:00", tsParts.get(0).bound().lower().get(0).literal());
		assertEquals("2026-12-01 00:00:00", tsParts.get(0).bound().upper().get(0).literal());
	}

	@Test
	void ddlFactoryGeneratesAddPartitionAndCountRowsSql() {
		SapHanaPartitionDdlFactory factory = new SapHanaPartitionDdlFactory(DIALECT);
		assertEquals(1000, factory.manyPartitionsWarning());
		assertTrue(factory.supportedOperations().contains(PartitionOperation.CREATE_RANGE));
		assertTrue(factory.supportedOperations().contains(PartitionOperation.CREATE_RANGE_MOVING_DEFAULT_ROWS));
		assertFalse(factory.supportedOperations().contains(PartitionOperation.DETACH));
		PartitionKey columnKey = PartitionKey.column("CREATED_AT", LocalDate.class);
		assertTrue(factory.supportedIntervalUnits(columnKey).contains(PartitionInterval.Unit.DAY));
		assertTrue(factory.supportedIntervalUnits(columnKey).contains(PartitionInterval.Unit.MONTH));
		assertTrue(factory.supportedIntervalUnits(columnKey).contains(PartitionInterval.Unit.YEAR));
		assertFalse(factory.supportedIntervalUnits(columnKey).contains(PartitionInterval.Unit.HOUR));
		PartitionKey hourKey = PartitionKey.converted("CREATED_AT", "TIMESTAMP", LocalDateTime.class,
				"hour(CREATED_AT)", PartitionInterval.HOUR);
		assertTrue(factory.supportedIntervalUnits(hourKey).contains(PartitionInterval.Unit.HOUR));
		assertFalse(factory.upperBoundsOnly());
		assertTrue(factory.nativeDefaultRowMove());
		assertFalse(factory.isCreateTransactional());

		Table parent = dateTable(true);
		Table part = new Table("ORDERS_P202612").setSchemaName("APP");
		PartitionBound dateBound = PartitionBound.range(
				List.of(PartitionBoundValue.of("2026-12-01", LocalDate.of(2026, 12, 1))),
				List.of(PartitionBoundValue.of("2027-01-01", LocalDate.of(2027, 1, 1))), null);

		List<SqlOperation> ops = factory.createPartition(parent, part, dateBound);
		assertEquals(1, ops.size());
		assertEquals(SqlType.ADD_PARTITION, ops.get(0).getSqlType());
		assertEquals("ALTER TABLE APP.ORDERS ADD PARTITION '2026-12-01' <= VALUES < '2027-01-01'",
				ops.get(0).getSqlText());

		// SECONDDATE / TIMESTAMP bounds must be formatted as date-only literals
		PartitionBound tsDayBound = PartitionBound.range(
				List.of(PartitionBoundValue.of("2026-12-01T00:00", LocalDateTime.of(2026, 12, 1, 0, 0))),
				List.of(PartitionBoundValue.of("2026-12-02T00:00", LocalDateTime.of(2026, 12, 2, 0, 0))), null);
		List<SqlOperation> tsOps = factory.createPartition(timestampTable(DataType.TIMESTAMP),
				new Table("EVENTS_P20261201").setSchemaName("APP"), tsDayBound);
		assertEquals("ALTER TABLE APP.EVENTS ADD PARTITION '2026-12-01' <= VALUES < '2026-12-02'",
				tsOps.get(0).getSqlText());

		// Non-midnight timestamp bounds are rejected
		PartitionBound tsHourBound = PartitionBound.range(
				List.of(PartitionBoundValue.of("2026-12-01T01:00", LocalDateTime.of(2026, 12, 1, 1, 0))),
				List.of(PartitionBoundValue.of("2026-12-01T02:00", LocalDateTime.of(2026, 12, 1, 2, 0))), null);
		assertThrows(IllegalArgumentException.class, () -> factory.createPartition(timestampTable(DataType.TIMESTAMP),
				new Table("EVENTS_P2026120101").setSchemaName("APP"), tsHourBound));

		String countSql = factory.countRows(parent, PartitionKey.column("CREATED_AT", LocalDate.class),
				List.of(dateBound), 1001);
		assertEquals(
				"SELECT (SELECT COUNT(*) FROM (SELECT 1 FROM APP.ORDERS WHERE CREATED_AT >= '2026-12-01' AND CREATED_AT < '2027-01-01' LIMIT 1001)) FROM DUMMY",
				countSql);

		assertThrows(IllegalArgumentException.class,
				() -> factory.detachPartition(parent, part, PartitionDdlFactory.DetachMode.NORMAL));
	}

	@Test
	void plansMissingPartitionsAndReportsExpiredWithRetention() {
		Table table = dateTable(false);
		PartitionPolicy policy = new PartitionPolicy("orders-monthly", "APP", "ORDERS", PartitionInterval.MONTH, TOKYO,
				1, 1, null, null, null, null);
		Instant baseTime = Instant.parse("2026-12-10T00:00:00Z");

		PartitionMaintenanceResult result = PartitionMaintenance.plan(catalogOf(table), List.of(policy),
				new PartitionPlanOptions(DIALECT, ENV, baseTime, null, null));
		PartitionPolicyResult pr = result.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, pr.status());
		// SAP HANA has no server-side named lock: the plan says so
		assertTrue(pr.issues().stream().anyMatch(i -> i.code() == PartitionPlanIssue.Code.IN_JVM_RUN_LOCK
				&& i.severity() == PartitionPlanIssue.Severity.WARNING), () -> pr.issues().toString());
		assertEquals(2, pr.plan().creates().size());
		assertEquals("ALTER TABLE APP.ORDERS ADD PARTITION '2026-12-01' <= VALUES < '2027-01-01'",
				pr.plan().creates().get(0).sql().getFirst().getSqlText());
		assertEquals("ALTER TABLE APP.ORDERS ADD PARTITION '2027-01-01' <= VALUES < '2027-02-01'",
				pr.plan().creates().get(1).sql().getFirst().getSqlText());
		assertFalse(pr.plan().creates().get(0).transactional());

		// Retention = 1 month from 2026-12-01 => cutoff 2026-11-01 => partition
		// [2026-10-01, 2026-11-01) is expired
		assertEquals(1, pr.plan().expired().size());
		assertEquals("1", pr.plan().expired().getFirst().name());
	}

	@Test
	void plansDateGranularityPartitionsOnTimestampAndSecondDate() {
		Instant baseTime = Instant.parse("2026-12-01T00:15:00+09:00");
		for (DataType dt : List.of(DataType.TIMESTAMP, DataType.DATETIME)) {
			Table table = timestampTable(dt);
			PartitionPolicy policy = new PartitionPolicy("events-monthly", "APP", "EVENTS", PartitionInterval.MONTH,
					TOKYO, 1, null, null, null, null, null);
			PartitionMaintenanceResult result = PartitionMaintenance.plan(catalogOf(table), List.of(policy),
					new PartitionPlanOptions(DIALECT, ENV, baseTime, null, null));
			PartitionPolicyResult pr = result.results().getFirst();
			assertEquals(PartitionPolicyResult.Status.CHANGES, pr.status());
			assertEquals(2, pr.plan().creates().size());
			assertEquals("ALTER TABLE APP.EVENTS ADD PARTITION '2026-12-01' <= VALUES < '2027-01-01'",
					pr.plan().creates().get(0).sql().getFirst().getSqlText());
			assertEquals("ALTER TABLE APP.EVENTS ADD PARTITION '2027-01-01' <= VALUES < '2027-02-01'",
					pr.plan().creates().get(1).sql().getFirst().getSqlText());
		}
	}

	@Test
	void reportsUnsupportedForHourInterval() {
		Instant baseTime = Instant.parse("2026-12-01T00:15:00+09:00");
		for (Table table : List.of(timestampTable(DataType.TIMESTAMP), timestampTable(DataType.DATETIME),
				dateTable(false))) {
			PartitionPolicy policy = new PartitionPolicy("events-hourly", "APP", table.getName(),
					PartitionInterval.HOUR, TOKYO, 1, null, null, null, null, null);
			PartitionPolicyResult pr = PartitionMaintenance.plan(catalogOf(table), List.of(policy),
					new PartitionPlanOptions(DIALECT, ENV, baseTime, null, null)).results().getFirst();
			assertEquals(PartitionPolicyResult.Status.UNSUPPORTED, pr.status());
			assertTrue(pr.issues().stream().anyMatch(i -> i.code() == PartitionPlanIssue.Code.UNSUPPORTED_OPERATION));
		}
	}

	@Test
	void plansExpressionKeysForHourMonthAndYear() {
		PartitionKey.Resolver resolver = new PartitionKey.Resolver() {
			@Override
			public PartitionKey resolve(Table parent) {
				return SapHanaPartitionKeys.recognize(parent).toPartitionKey();
			}

			@Override
			public List<Instant> truncate(PartitionKey key, List<Instant> values) {
				throw new AssertionError("SAP HANA converted keys do not use databaseBounds()");
			}
		};

		// 1. HOUR(CREATED_AT) on TIMESTAMP and SECONDDATE
		Instant hourBase = Instant.parse("2026-12-01T00:15:00+09:00");
		for (DataType dt : List.of(DataType.TIMESTAMP, DataType.DATETIME)) {
			Table table = new Table("EVENTS");
			table.setSchemaName("APP");
			table.setDialect(DIALECT);
			table.setTableDataStoreType(Table.TableDataStoreType.Column);
			table.getColumns().add("ID", c -> c.setDataType(DataType.BIGINT).setNotNull(true));
			table.getColumns().add("CREATED_AT", c -> c.setDataType(dt).setNotNull(true));
			table.toPartitioning();
			table.getPartitioning().setPartitioningType(PartitioningType.Range);
			table.getPartitioning().getPartitioningColumns().addExpression("HOUR(CREATED_AT)");
			table.getPartitioning().getPartitions()
					.add(new Partition("1").setLowValue("2026120100").setHighValue("2026120101"));
			table.getPartitioning().getPartitions().add(new Partition("2"));

			PartitionPolicy policy = new PartitionPolicy("events-hourly", "APP", "EVENTS", PartitionInterval.HOUR,
					TOKYO, 1, null, null, null, null, null);
			PartitionPolicyResult pr = PartitionMaintenance.plan(catalogOf(table), List.of(policy),
					new PartitionPlanOptions(DIALECT, ENV, hourBase, null, resolver)).results().getFirst();
			assertEquals(PartitionPolicyResult.Status.CHANGES, pr.status(), () -> pr.issues().toString());
			assertEquals(1, pr.plan().creates().size());
			assertEquals("ALTER TABLE APP.EVENTS ADD PARTITION '2026120101' <= VALUES < '2026120102'",
					pr.plan().creates().getFirst().sql().getFirst().getSqlText());
		}

		// countRows for HOUR(CREATED_AT) uses full timestamp literals in WHERE
		SapHanaPartitionDdlFactory factory = new SapHanaPartitionDdlFactory(DIALECT);
		PartitionKey hourKey = PartitionKey.converted("CREATED_AT", "TIMESTAMP", LocalDateTime.class,
				"hour(CREATED_AT)", PartitionInterval.HOUR);
		PartitionBound hourBound = PartitionBound.range(
				List.of(PartitionBoundValue.of("2026-12-01T01:00", LocalDateTime.of(2026, 12, 1, 1, 0))),
				List.of(PartitionBoundValue.of("2026-12-01T02:00", LocalDateTime.of(2026, 12, 1, 2, 0))), null);
		assertEquals(
				"SELECT (SELECT COUNT(*) FROM (SELECT 1 FROM APP.EVENTS WHERE CREATED_AT >= '2026-12-01 01:00:00' AND CREATED_AT < '2026-12-01 02:00:00' LIMIT 101)) FROM DUMMY",
				factory.countRows(timestampTable(DataType.TIMESTAMP), hourKey, List.of(hourBound), 101));

		// 2. MONTH(CREATED_AT) on DATE
		Table monthTable = new Table("ORDERS_M");
		monthTable.setSchemaName("APP");
		monthTable.setDialect(DIALECT);
		monthTable.setTableDataStoreType(Table.TableDataStoreType.Column);
		monthTable.getColumns().add("CREATED_AT", c -> c.setDataType(DataType.DATE).setNotNull(true));
		monthTable.toPartitioning();
		monthTable.getPartitioning().setPartitioningType(PartitioningType.Range);
		monthTable.getPartitioning().getPartitioningColumns().addExpression("MONTH(CREATED_AT)");
		monthTable.getPartitioning().getPartitions()
				.add(new Partition("1").setLowValue("202611").setHighValue("202612"));
		Instant monthBase = Instant.parse("2026-12-10T00:00:00Z");
		PartitionPolicy monthPolicy = new PartitionPolicy("orders-month-expr", "APP", "ORDERS_M",
				PartitionInterval.MONTH, TOKYO, 1, null, null, null, null, null);
		PartitionPolicyResult monthRes = PartitionMaintenance.plan(catalogOf(monthTable), List.of(monthPolicy),
				new PartitionPlanOptions(DIALECT, ENV, monthBase, null, resolver)).results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, monthRes.status(), () -> monthRes.issues().toString());
		assertEquals(2, monthRes.plan().creates().size());
		assertEquals("ALTER TABLE APP.ORDERS_M ADD PARTITION 202612 <= VALUES < 202701",
				monthRes.plan().creates().get(0).sql().getFirst().getSqlText());
		assertEquals("ALTER TABLE APP.ORDERS_M ADD PARTITION 202701 <= VALUES < 202702",
				monthRes.plan().creates().get(1).sql().getFirst().getSqlText());

		// DAY policy on MONTH(CREATED_AT) -> KEY_UNIT_MISMATCH
		PartitionPolicy dayOnMonth = new PartitionPolicy("orders-day-on-month", "APP", "ORDERS_M",
				PartitionInterval.DAY, TOKYO, 0, null, null, null, null, null);
		PartitionPolicyResult mismatch = PartitionMaintenance.plan(catalogOf(monthTable), List.of(dayOnMonth),
				new PartitionPlanOptions(DIALECT, ENV, monthBase, null, resolver)).results().getFirst();
		assertEquals(PartitionPolicyResult.Status.VALIDATION_FAILED, mismatch.status());
		assertTrue(mismatch.issues().stream().anyMatch(i -> i.code() == PartitionPlanIssue.Code.KEY_UNIT_MISMATCH));

		// 3. YEAR(CREATED_AT) on DATE
		Table yearTable = new Table("ORDERS_Y");
		yearTable.setSchemaName("APP");
		yearTable.setDialect(DIALECT);
		yearTable.setTableDataStoreType(Table.TableDataStoreType.Column);
		yearTable.getColumns().add("CREATED_AT", c -> c.setDataType(DataType.DATE).setNotNull(true));
		yearTable.toPartitioning();
		yearTable.getPartitioning().setPartitioningType(PartitioningType.Range);
		yearTable.getPartitioning().getPartitioningColumns().addExpression("YEAR(CREATED_AT)");
		yearTable.getPartitioning().getPartitions().add(new Partition("1").setLowValue("2025").setHighValue("2026"));
		PartitionPolicy yearPolicy = new PartitionPolicy("orders-year-expr", "APP", "ORDERS_Y", PartitionInterval.YEAR,
				TOKYO, 1, null, null, null, null, null);
		PartitionPolicyResult yearRes = PartitionMaintenance.plan(catalogOf(yearTable), List.of(yearPolicy),
				new PartitionPlanOptions(DIALECT, ENV, monthBase, null, resolver)).results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, yearRes.status(), () -> yearRes.issues().toString());
		assertEquals(2, yearRes.plan().creates().size());
		assertEquals("ALTER TABLE APP.ORDERS_Y ADD PARTITION 2026 <= VALUES < 2027",
				yearRes.plan().creates().get(0).sql().getFirst().getSqlText());
		assertEquals("ALTER TABLE APP.ORDERS_Y ADD PARTITION 2027 <= VALUES < 2028",
				yearRes.plan().creates().get(1).sql().getFirst().getSqlText());

		// 4. Rejects HOUR() on DATE and unsupported expressions
		Table hourOnDate = new Table("BAD_HOUR");
		hourOnDate.setSchemaName("APP");
		hourOnDate.getColumns().add("CREATED_AT", c -> c.setDataType(DataType.DATE));
		hourOnDate.toPartitioning().getPartitioning().setPartitioningType(PartitioningType.Range);
		hourOnDate.getPartitioning().getPartitioningColumns().addExpression("HOUR(CREATED_AT)");
		assertThrows(PartitionKey.UnsupportedKeyException.class, () -> SapHanaPartitionKeys.recognize(hourOnDate));

		Table unknownExpr = new Table("BAD_EXPR");
		unknownExpr.setSchemaName("APP");
		unknownExpr.getColumns().add("CREATED_AT", c -> c.setDataType(DataType.TIMESTAMP));
		unknownExpr.toPartitioning().getPartitioning().setPartitioningType(PartitioningType.Range);
		unknownExpr.getPartitioning().getPartitioningColumns().addExpression("DAY(CREATED_AT)");
		assertThrows(PartitionKey.UnsupportedKeyException.class, () -> SapHanaPartitionKeys.recognize(unknownExpr));
	}

	@Test
	void enforcesDefaultPartitionRowMoveGuardForOthersPartition() {
		Table table = dateTable(true);
		Instant baseTime = Instant.parse("2026-12-10T00:00:00Z");
		DefaultPartitionRows.Reader hasRowsReader = new DefaultPartitionRows.Reader() {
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

		// Without moveRows -> DEFAULT_PARTITION_HAS_ROWS
		PartitionPolicy noMove = new PartitionPolicy("orders-monthly", "APP", "ORDERS", PartitionInterval.MONTH, TOKYO,
				0, null, null, null, null, null);
		PartitionPolicyResult blocked = PartitionMaintenance.plan(catalogOf(table), List.of(noMove),
				new PartitionPlanOptions(DIALECT, ENV, baseTime, hasRowsReader, null)).results().getFirst();
		assertEquals(PartitionPolicyResult.Status.VALIDATION_FAILED, blocked.status());
		assertTrue(blocked.issues().stream()
				.anyMatch(i -> i.code() == PartitionPlanIssue.Code.DEFAULT_PARTITION_HAS_ROWS));

		// With moveRows and maxRows=3 (< 5) -> DEFAULT_ROWS_OVER_LIMIT
		PartitionPolicy tooSmall = new PartitionPolicy("orders-monthly", "APP", "ORDERS", PartitionInterval.MONTH,
				TOKYO, 0, null, null, null, DefaultRowMovePolicy.move(3), null);
		PartitionPolicyResult overLimit = PartitionMaintenance.plan(catalogOf(table), List.of(tooSmall),
				new PartitionPlanOptions(DIALECT, ENV, baseTime, hasRowsReader, null)).results().getFirst();
		assertEquals(PartitionPolicyResult.Status.VALIDATION_FAILED, overLimit.status());
		assertTrue(
				overLimit.issues().stream().anyMatch(i -> i.code() == PartitionPlanIssue.Code.DEFAULT_ROWS_OVER_LIMIT));

		// With moveRows and maxRows=10 (>= 5) -> planned with DefaultRowMove (sql ==
		// null)
		PartitionPolicy allowed = new PartitionPolicy("orders-monthly", "APP", "ORDERS", PartitionInterval.MONTH, TOKYO,
				0, null, null, null, DefaultRowMovePolicy.move(10), null);
		PartitionPolicyResult ok = PartitionMaintenance.plan(catalogOf(table), List.of(allowed),
				new PartitionPlanOptions(DIALECT, ENV, baseTime, hasRowsReader, null)).results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, ok.status());
		assertEquals(1, ok.plan().creates().size());
		assertNotNull(ok.plan().creates().getFirst().defaultRowMove());
		assertEquals(5L, ok.plan().creates().getFirst().defaultRowMove().rows());
		assertTrue(ok.plan().creates().getFirst().isReady());
	}

	/** The drop names the bounds, in the form of the key, and not the number. */
	@Test
	void plansDirectDropOfExpiredPartitionsByBounds() {
		PartitionPolicy policy = new PartitionPolicy("orders-monthly", "APP", "ORDERS", PartitionInterval.MONTH, TOKYO,
				0, 1, null, new PartitionExpiry(PartitionExpiry.Action.DROP_PARTITION, PartitionExpiry.Mode.NORMAL, 1,
						false, null, null),
				null, null);
		PartitionPolicyResult pr = PartitionMaintenance
				.plan(catalogOf(dateTable(true)), List.of(policy), new PartitionPlanOptions(DIALECT, ENV,
						Instant.parse("2026-12-10T00:00:00Z"), null, null))
				.results().getFirst();
		assertEquals(1, pr.plan().expiries().size(), () -> pr.issues().toString());
		assertEquals("ALTER TABLE APP.ORDERS DROP PARTITION '2026-10-01' <= VALUES < '2026-11-01'",
				pr.plan().expiries().getFirst().sql().getFirst().getSqlText());
		assertFalse(pr.plan().expiries().getFirst().transactional());

		SapHanaPartitionDdlFactory factory = new SapHanaPartitionDdlFactory(DIALECT);
		assertEquals("ALTER TABLE APP.EVENTS DROP PARTITION '2026-11-01' <= VALUES < '2026-12-01'",
				factory.dropPartition(timestampTable(DataType.TIMESTAMP), new Table("1")).getFirst().getSqlText());
		Table subpartitioned = dateTable(false);
		subpartitioned.getPartitioning().setSubPartitioningType(PartitioningType.Hash);
		assertEquals(
				"ALTER TABLE APP.ORDERS DROP PARTITION RANGE (CREATED_AT)"
						+ " (PARTITION '2026-11-01' <= VALUES < '2026-12-01')",
				factory.dropPartition(subpartitioned, new Table("2")).getFirst().getSqlText());
		// OTHERS and an unknown partition are never dropped
		assertThrows(IllegalArgumentException.class, () -> factory.dropPartition(dateTable(true), new Table("3")));
		assertThrows(IllegalArgumentException.class, () -> factory.dropPartition(dateTable(true), new Table("9")));
	}

	@Test
	void reportsUnsupportedWhenExpiryDetachIsConfigured() {
		Table table = dateTable(false);
		PartitionPolicy policy = new PartitionPolicy("orders-monthly", "APP", "ORDERS", PartitionInterval.MONTH, TOKYO,
				0, 1, null,
				new PartitionExpiry(PartitionExpiry.Action.DETACH, PartitionExpiry.Mode.NORMAL, 1, false, null, null),
				null, null);
		Instant baseTime = Instant.parse("2026-12-10T00:00:00Z");

		PartitionPolicyResult pr = PartitionMaintenance
				.plan(catalogOf(table), List.of(policy), new PartitionPlanOptions(DIALECT, ENV, baseTime, null, null))
				.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.UNSUPPORTED, pr.status());
		assertTrue(pr.issues().stream().anyMatch(i -> i.code() == PartitionPlanIssue.Code.UNSUPPORTED_OPERATION));
	}

	@Test
	void applySupportClassifiesErrorsChecksTimeoutsAndManagesLocalLocks() throws SQLException {
		SapHanaPartitionApplySupport support = new SapHanaPartitionApplySupport();
		assertTrue(support.isCloseSafeWithoutAbort());
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException("lock wait", "HY000", 131)));
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException("deadlock", "HY000", 133)));
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException("nowait", "HY000", 146)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLException("cancelled", "HY000", 139)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLException("timeout", "HY000", 613)));
		assertEquals(FailureKind.CONNECTION, support.classify(new SQLException("conn failed", "08001", -10709)));
		assertEquals(FailureKind.CONNECTION, support.classify(new SQLTransientConnectionException("broken")));
		assertEquals(FailureKind.DDL_ERROR, support.classify(new SQLException("syntax", "42000", 257)));

		assertEquals(0, support.queryTimeoutSeconds(null));
		assertEquals(1, support.queryTimeoutSeconds(Duration.ofMillis(1)));
		assertEquals(30, support.queryTimeoutSeconds(Duration.ofSeconds(30)));

		// Cooperative lock evicts closed connection owners cleanly
		AtomicBoolean closed1 = new AtomicBoolean(false);
		Connection conn1 = stubConnection(closed1);
		Connection conn2 = stubConnection(new AtomicBoolean(false));
		TableIdentity parent = new TableIdentity(424242L, "APP", "ORDERS");

		assertTrue(support.tryLock(conn1, parent));
		assertFalse(support.tryLock(conn2, parent));
		closed1.set(true);
		assertTrue(support.tryLock(conn2, parent));
		support.transactionEnded(conn2);
		assertTrue(support.tryLock(conn2, parent));
		support.runEnded(conn2);
	}

	private static Connection stubConnection(AtomicBoolean closed) {
		return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> {
					return switch (method.getName()) {
					case "isClosed" -> closed.get();
					case "createStatement" -> throw new SQLException("no db in unit test");
					case "equals" -> proxy == args[0];
					case "hashCode" -> System.identityHashCode(proxy);
					case "toString" -> "StubConnection";
					default -> null;
					};
				});
	}
}
