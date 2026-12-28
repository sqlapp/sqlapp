/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.db2.DialectHolder;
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
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

/**
 * Unit tests for IBM Db2 LUW 11.5 / 12.1 partition maintenance (keys,
 * inspector, DDL factory, planner, and apply support).
 */
class Db2PartitionMaintenanceTest {

	private static final Dialect DIALECT = DialectHolder.Db2_1150Dialect;

	private static Table dateTable() {
		Table table = new Table("EVENTS");
		table.setSchemaName("APP");
		table.setDialect(DIALECT);
		table.getColumns().add("ID", c -> c.setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add("CREATED_AT", c -> c.setDataType(DataType.DATE).setNotNull(true));
		table.toPartitioning();
		table.getPartitioning().setPartitioningType(PartitioningType.Range);
		table.getPartitioning().getPartitioningColumns().add("CREATED_AT");
		table.getPartitioning().getPartitions().add(new Partition("EVENTS_P202601").setLowValue("'2026-01-01'")
				.setLowValueInclusive(true).setHighValue("'2026-02-01'").setHighValueInclusive(false));
		table.getPartitioning().getPartitions().add(new Partition("EVENTS_P202602").setLowValue("'2026-02-01'")
				.setLowValueInclusive(true).setHighValue("'2026-03-01'").setHighValueInclusive(false));
		return table;
	}

	private static Table timestampTable() {
		Table table = new Table("LOGS");
		table.setSchemaName("APP");
		table.setDialect(DIALECT);
		table.getColumns().add("ID", c -> c.setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add("CREATED_AT", c -> c.setDataType(DataType.TIMESTAMP).setNotNull(true));
		table.toPartitioning();
		table.getPartitioning().setPartitioningType(PartitioningType.Range);
		table.getPartitioning().getPartitioningColumns().add("CREATED_AT");
		table.getPartitioning().getPartitions()
				.add(new Partition("LOGS_P202601").setLowValue("'2026-01-01-00.00.00.000000'")
						.setLowValueInclusive(true).setHighValue("'2026-02-01-00.00.00.000000'")
						.setHighValueInclusive(false));
		return table;
	}

	@Test
	void wiresPartitionMaintenanceOnDb2115AndLaterOnly() {
		for (Dialect d : List.of(DialectHolder.defaultDialect, DialectHolder.Db2_970Dialect,
				DialectHolder.Db2_1050Dialect, DialectHolder.Db2_1110Dialect)) {
			assertNull(d.createPartitionInspector());
			assertNull(d.createPartitionDdlFactory());
			assertNull(d.createPartitionApplySupport());
		}

		for (Dialect d : List.of(DialectHolder.Db2_1150Dialect, DialectHolder.Db2_1155Dialect,
				DialectHolder.Db2_1210Dialect, DialectHolder.Db2_1212Dialect, DialectHolder.Db2_1215Dialect)) {
			assertNotNull(d.createPartitionInspector());
			assertNotNull(d.createPartitionDdlFactory());
			assertNotNull(d.createPartitionApplySupport());
		}
	}

	@Test
	void parsesAndFormatsDateAndTimestampKeys() {
		Db2PartitionKeys.Key dateKey = Db2PartitionKeys.recognize(dateTable());
		assertEquals("2026-01-01", dateKey.toLiteral("'2026-01-01'"));
		assertEquals("'2026-04-01'", dateKey.toSql(LocalDate.of(2026, 4, 1)));
		assertEquals("'2026-04-01'", dateKey.toSql(LocalDateTime.of(2026, 4, 1, 0, 0)));

		Db2PartitionKeys.Key tsKey = Db2PartitionKeys.recognize(timestampTable());
		assertEquals("2026-01-01 00:00:00.000000", tsKey.toLiteral("'2026-01-01-00.00.00.000000'"));
		assertEquals("2026-01-01 00:00:00", tsKey.toLiteral("'2026-01-01-00.00.00'"));
		assertEquals("2026-01-01 00:00:00.123456789", tsKey.toLiteral("'2026-01-01-00.00.00.123456789000'"));
		assertThrows(IllegalArgumentException.class, () -> tsKey.toLiteral("'2026-01-01-00.00.00.123456789001'"));
		assertEquals("'2026-04-01-00.00.00'", tsKey.toSql(LocalDateTime.of(2026, 4, 1, 0, 0)));
		assertEquals("'2026-04-01-00.00.00.123456'", tsKey.toSql(LocalDateTime.of(2026, 4, 1, 0, 0, 0, 123_456_000)));

		// Expression key is rejected
		Table exprTable = dateTable();
		ReferenceColumn exprCol = new ReferenceColumn("YEAR(CREATED_AT)");
		exprCol.getStatement().add("YEAR(CREATED_AT)");
		exprTable.getPartitioning().getPartitioningColumns().clear();
		exprTable.getPartitioning().getPartitioningColumns().add(exprCol);
		assertThrows(PartitionKey.UnsupportedKeyException.class, () -> Db2PartitionKeys.recognize(exprTable));

		// Composite and non-date keys are rejected
		Table composite = dateTable();
		composite.getPartitioning().setSubPartitioningType(PartitioningType.Hash);
		assertThrows(PartitionKey.UnsupportedKeyException.class, () -> Db2PartitionKeys.recognize(composite));

		Table intTable = dateTable();
		intTable.getColumns().get("CREATED_AT").setDataType(DataType.INT);
		assertThrows(PartitionKey.UnsupportedKeyException.class, () -> Db2PartitionKeys.recognize(intTable));
	}

	@Test
	void generatesAddAttachDetachAndDropDdl() {
		Db2PartitionDdlFactory factory = (Db2PartitionDdlFactory) DIALECT.createPartitionDdlFactory();
		assertFalse(factory.upperBoundsOnly());
		assertTrue(factory.isCreateTransactional());
		assertFalse(factory.requiresNoTransaction(PartitionDdlFactory.DetachMode.NORMAL));
		assertTrue(factory.supportedOperations().contains(PartitionOperation.CREATE_RANGE));
		assertTrue(factory.supportedOperations().contains(PartitionOperation.CREATE_RANGE_UNBOUNDED));
		assertTrue(factory.supportedOperations().contains(PartitionOperation.DETACH));
		assertTrue(factory.supportedOperations().contains(PartitionOperation.DROP_TABLE));
		assertFalse(factory.supportedOperations().contains(PartitionOperation.ARCHIVE_TABLE));

		Table parent = dateTable();
		Table newPart = new Table("EVENTS_P202604");
		newPart.setSchemaName("APP");
		PartitionBound bound = PartitionBound.range(
				List.of(PartitionBoundValue.of("2026-04-01", LocalDate.of(2026, 4, 1))),
				List.of(PartitionBoundValue.of("2026-05-01", LocalDate.of(2026, 5, 1))), null);

		List<SqlOperation> addOps = factory.createPartition(parent, newPart, bound);
		assertEquals(1, addOps.size());
		assertEquals(SqlType.ADD_PARTITION, addOps.get(0).getSqlType());
		assertEquals(
				"ALTER TABLE APP.EVENTS ADD PARTITION \"EVENTS_P202604\" STARTING FROM ('2026-04-01') INCLUSIVE ENDING AT ('2026-05-01') EXCLUSIVE",
				addOps.get(0).getSqlText());

		// Unbounded range omits INCLUSIVE/EXCLUSIVE on MINVALUE/MAXVALUE
		PartitionBound unbounded = PartitionBound.range(List.of(PartitionBoundValue.minValue()),
				List.of(PartitionBoundValue.of("2026-01-01", LocalDate.of(2026, 1, 1))), null);
		List<SqlOperation> unboundedOps = factory.createPartition(parent, new Table("EVENTS_PMIN"), unbounded);
		assertEquals(
				"ALTER TABLE APP.EVENTS ADD PARTITION \"EVENTS_PMIN\" STARTING FROM (MINVALUE) ENDING AT ('2026-01-01') EXCLUSIVE",
				unboundedOps.get(0).getSqlText());

		// Native ATTACH PARTITION + SET INTEGRITY
		Table source = new Table("EVENTS_STAGE");
		source.setSchemaName("APP");
		List<SqlOperation> attachOps = factory.attachPartition(parent, source, "EVENTS_P202604", bound);
		assertEquals(2, attachOps.size());
		assertEquals(SqlType.ATTACH_PARTITION, attachOps.get(0).getSqlType());
		assertEquals(
				"ALTER TABLE APP.EVENTS ATTACH PARTITION \"EVENTS_P202604\" STARTING FROM ('2026-04-01') INCLUSIVE ENDING AT ('2026-05-01') EXCLUSIVE FROM APP.EVENTS_STAGE",
				attachOps.get(0).getSqlText());
		assertEquals(SqlType.ALTER, attachOps.get(1).getSqlType());
		assertEquals("SET INTEGRITY FOR APP.EVENTS IMMEDIATE CHECKED", attachOps.get(1).getSqlText());

		// Native DETACH PARTITION ... INTO ...
		Table toDetach = new Table("EVENTS_P202601");
		toDetach.setSchemaName("APP");
		List<SqlOperation> detachOps = factory.detachPartition(parent, toDetach, PartitionDdlFactory.DetachMode.NORMAL);
		assertEquals(1, detachOps.size());
		assertEquals(SqlType.DETACH_PARTITION, detachOps.get(0).getSqlType());
		assertEquals("ALTER TABLE APP.EVENTS DETACH PARTITION \"EVENTS_P202601\" INTO APP.EVENTS_P202601",
				detachOps.get(0).getSqlText());
		assertThrows(IllegalArgumentException.class,
				() -> factory.detachPartition(parent, toDetach, PartitionDdlFactory.DetachMode.CONCURRENTLY));

		// DROP TABLE
		List<SqlOperation> dropOps = factory.dropTable(toDetach);
		assertEquals(1, dropOps.size());
		assertEquals(SqlType.DROP, dropOps.get(0).getSqlType());
		assertEquals("DROP TABLE APP.EVENTS_P202601", dropOps.get(0).getSqlText());
	}

	@Test
	void inspectorHandlesStatusesAndNonHalfOpenBounds() {
		Db2PartitionInspector inspector = (Db2PartitionInspector) DIALECT.createPartitionInspector();
		Table table = dateTable();
		// Add a logically detaching partition (STATUS='L') which should be ignored as
		// active
		Partition detaching = new Partition("EVENTS_P202512").setLowValue("'2025-12-01'").setLowValueInclusive(true)
				.setHighValue("'2026-01-01'").setHighValueInclusive(false);
		detaching.getSpecifics().put("STATUS", "L");
		table.getPartitioning().getPartitions().add(0, detaching);

		List<ExistingPartition> parts = inspector.partitionsOf(table, List.of(table));
		assertEquals(2, parts.size());
		assertEquals("EVENTS_P202601", parts.get(0).name());
		assertEquals("EVENTS_P202602", parts.get(1).name());

		// STATUS='A' (attach pending) fails table validation
		Partition attaching = new Partition("EVENTS_P202603").setLowValue("'2026-03-01'").setLowValueInclusive(true)
				.setHighValue("'2026-04-01'").setHighValueInclusive(false);
		attaching.getSpecifics().put("STATUS", "A");
		table.getPartitioning().getPartitions().add(attaching);
		List<PartitionPlanIssue> issues = inspector.validateTable(table, List.of(table));
		assertEquals(1, issues.size());
		assertTrue(issues.get(0).message().contains("SET INTEGRITY"));

		// Column-organized table fails validation
		Table colOrg = dateTable();
		colOrg.getSpecifics().put("TABLEORG", "C");
		assertFalse(inspector.validateTable(colOrg, List.of(colOrg)).isEmpty());

		// Non-half-open bound (HIGHINCLUSIVE=true) becomes UNKNOWN
		Table inclusiveHigh = dateTable();
		inclusiveHigh.getPartitioning().getPartitions().get(0).setHighValueInclusive(true);
		List<ExistingPartition> badParts = inspector.partitionsOf(inclusiveHigh, List.of(inclusiveHigh));
		assertEquals(PartitionBound.Type.UNKNOWN, badParts.get(0).bound().type());
	}

	@Test
	void plansCreatesAndDetachesEndToEnd() {
		Catalog catalog = new Catalog();
		catalog.setDialect(DIALECT);
		Schema schema = new Schema("APP");
		schema.getTables().add(dateTable());
		catalog.getSchemas().add(schema);

		PartitionPolicy policy = new PartitionPolicy("events-monthly", "APP", "EVENTS", PartitionInterval.MONTH,
				ZoneOffset.UTC, 1, 1, "EVENTS_P{start:yyyyMM}",
				new PartitionExpiry(PartitionExpiry.Action.DETACH, PartitionExpiry.Mode.NORMAL, 1, false, null, null),
				null, null, null);

		Instant now = Instant.parse("2026-03-15T00:00:00Z");
		PartitionEnvironment env = new PartitionEnvironment("DB2/LINUXX8664", "SQL11058",
				IdentifierLimit.bytes(Db2PartitionInspector.MAX_IDENTIFIER_BYTES, StandardCharsets.UTF_8));
		PartitionMaintenanceResult result = PartitionMaintenance.plan(catalog, List.of(policy),
				new PartitionPlanOptions(DIALECT, env, now));
		PartitionPolicyResult pr = result.results().get(0);
		assertEquals(PartitionPolicyResult.Status.CHANGES, pr.status(), () -> pr.issues().toString());
		assertEquals(2, pr.plan().creates().size());
		assertEquals("EVENTS_P202603", pr.plan().creates().get(0).name());
		assertEquals("EVENTS_P202604", pr.plan().creates().get(1).name());
		assertEquals(1, pr.plan().expiries().size());
		assertEquals("EVENTS_P202601", pr.plan().expiries().get(0).name());
	}

	@Test
	void classifiesDb2ErrorsAndEncodesIds() {
		Db2PartitionApplySupport support = (Db2PartitionApplySupport) DIALECT.createPartitionApplySupport();
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException(
				"The current transaction has been rolled back because of a deadlock or timeout.  Reason code \"68\".",
				"40001", -911)));
		assertEquals(FailureKind.DDL_ERROR, support.classify(new SQLException(
				"The current transaction has been rolled back because of a deadlock or timeout.  Reason code \"2\".",
				"40001", -911)));
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException(
				"Unsuccessful execution caused by deadlock or timeout. REASON CODE=68", "57033", -913)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT,
				support.classify(new SQLException("Processing was cancelled due to an interrupt", "57014", -952)));
		assertEquals(FailureKind.CONNECTION, support.classify(new SQLException("Communication error", "08001", -4499)));
		assertEquals(FailureKind.DDL_ERROR, support.classify(new SQLException("Object already exists", "42710", -601)));

		long encoded = Db2PartitionApplySupport.encodeTableId(4, 123);
		assertEquals(4, Db2PartitionApplySupport.decodeTbspaceId(encoded));
		assertEquals(123, Db2PartitionApplySupport.decodeTableId(encoded));

		Timestamp ts1 = Timestamp.valueOf("2026-01-01 00:00:00.123456");
		Timestamp ts2 = Timestamp.valueOf("2026-01-01 00:00:01.123456");
		long h1 = Db2PartitionApplySupport.hashParentId("APP", "EVENTS", ts1);
		long h2 = Db2PartitionApplySupport.hashParentId("APP", "EVENTS", ts1);
		long h3 = Db2PartitionApplySupport.hashParentId("APP", "EVENTS", ts2);
		assertEquals(h1, h2);
		assertNotEquals(h1, h3);
		assertTrue(h1 > 0);

		assertEquals(0, support.queryTimeoutSeconds(null));
		assertEquals(1, support.queryTimeoutSeconds(Duration.ofMillis(200)));
		assertEquals(30, support.queryTimeoutSeconds(Duration.ofSeconds(30)));
	}

	@Test
	void reclaimsStaleInJvmLockWhenOwningConnectionCloses() throws SQLException {
		Db2PartitionApplySupport support = new Db2PartitionApplySupport();
		dev.sqlapp.data.db.maintenance.TableIdentity parent = new dev.sqlapp.data.db.maintenance.TableIdentity(
				99L, "APP", "EVENTS_STALE_LOCK");
		boolean[] closed1 = { false };
		java.sql.Connection conn1 = localLockConnection("DB2STALE", closed1);
		java.sql.Connection conn2 = localLockConnection("DB2STALE", new boolean[] { false });

		assertTrue(support.lock(conn1, parent, Duration.ZERO));
		assertFalse(support.lock(conn2, parent, Duration.ZERO));
		closed1[0] = true;
		assertTrue(support.lock(conn2, parent, Duration.ZERO));
		support.transactionEnded(conn2);
	}

	private static java.sql.Connection localLockConnection(String dbName, boolean[] closed) {
		return lockConnection(dbName, closed, false, 0, new SQLException("DBMS_LOCK must not be called", "42501", -551));
	}

	@Test
	void planWarnsWhenTheRunLockIsInJvm() {
		Catalog catalog = new Catalog();
		catalog.setDialect(DIALECT);
		Schema schema = new Schema("APP");
		schema.getTables().add(dateTable());
		catalog.getSchemas().add(schema);
		PartitionPolicy policy = new PartitionPolicy("events-monthly", "APP", "EVENTS", PartitionInterval.MONTH,
				ZoneOffset.UTC, 1, null, null, null, null, null, null);
		Instant now = Instant.parse("2026-03-15T00:00:00Z");
		IdentifierLimit limit = IdentifierLimit.bytes(Db2PartitionInspector.MAX_IDENTIFIER_BYTES,
				StandardCharsets.UTF_8);
		for (boolean inJvm : new boolean[] { false, true }) {
			PartitionEnvironment env = new PartitionEnvironment("DB2/LINUXX8664", "SQL11058", limit, null, inJvm);
			PartitionPolicyResult pr = PartitionMaintenance
					.plan(catalog, List.of(policy), new PartitionPlanOptions(DIALECT, env, now)).results().get(0);
			assertEquals(PartitionPolicyResult.Status.CHANGES, pr.status(), () -> pr.issues().toString());
			assertEquals(inJvm,
					pr.issues().stream().anyMatch(i -> i.code() == PartitionPlanIssue.Code.IN_JVM_RUN_LOCK
							&& i.severity() == PartitionPlanIssue.Severity.WARNING),
					() -> pr.issues().toString());
		}
	}

	@Test
	void runLockUsesDbmsLockWhenTheModuleExists() throws SQLException {
		Db2PartitionApplySupport support = new Db2PartitionApplySupport();
		TableIdentity parent = new TableIdentity(43L, "APP", "EVENTS_DBMS_LOCK");
		assertTrue(support.tryLock(lockConnection("DB2LOCK", new boolean[] { false }, true, 0, null), parent));
		// 1: another session holds the lock
		assertFalse(support.tryLock(lockConnection("DB2LOCK", new boolean[] { false }, true, 1, null), parent));
	}

	/** DBMS_LOCK.REQUEST and RELEASE run on the right of SET in compound SQL. */
	@Test
	void dbmsLockFunctionsRunInCompoundSql() {
		// the form checked in the Db2 12.1 command line processor
		assertEquals("BEGIN DECLARE r INTEGER; DECLARE m VARCHAR(70); SET r = DBMS_LOCK.REQUEST('H''1', 6, 5, FALSE);"
				+ " SET m = 'DBMS_LOCK.REQUEST returned ' || VARCHAR(r);"
				+ " IF r IN (1, 2) THEN SIGNAL SQLSTATE '75L01' SET MESSAGE_TEXT = m;"
				+ " ELSEIF r NOT IN (0, 4) THEN SIGNAL SQLSTATE '75L02' SET MESSAGE_TEXT = m; END IF; END",
				Db2PartitionApplySupport.lockCall("REQUEST", "H'1", 5));
		assertEquals("BEGIN DECLARE r INTEGER; DECLARE m VARCHAR(70); SET r = DBMS_LOCK.RELEASE('H1');"
				+ " SET m = 'DBMS_LOCK.RELEASE returned ' || VARCHAR(r);"
				+ " IF r NOT IN (0, 4) THEN SIGNAL SQLSTATE '75L02' SET MESSAGE_TEXT = m; END IF; END",
				Db2PartitionApplySupport.lockCall("RELEASE", "H1", -1));
	}

	@Test
	void runLockReportsALockThatIsNotReleased() throws SQLException {
		Db2PartitionApplySupport support = new Db2PartitionApplySupport();
		TableIdentity parent = new TableIdentity(92L, "APP", "EVENTS_RELEASE");
		// 3: parameter error of DBMS_LOCK.RELEASE; the lock would stay with the session
		java.sql.Connection failing = lockConnection("DB2LOCK", new boolean[] { false }, true, 0, 3, null);
		assertTrue(support.tryLock(failing, parent));
		SQLException thrown = assertThrows(SQLException.class, () -> support.transactionEnded(failing));
		assertTrue(thrown.getMessage().contains("could not be released"), thrown.getMessage());
		// 4: the session does not own it, so it is not held
		java.sql.Connection notOwned = lockConnection("DB2LOCK", new boolean[] { false }, true, 0, 4, null);
		assertTrue(support.tryLock(notOwned, parent));
		support.runEnded(notOwned);
	}

	@Test
	void runLockDoesNotFallBackWhenDbmsLockFails() {
		Db2PartitionApplySupport support = new Db2PartitionApplySupport();
		TableIdentity parent = new TableIdentity(44L, "APP", "EVENTS_DBMS_ERROR");
		// a missing EXECUTE privilege fails the lock instead of turning into an in-JVM lock
		SQLException denied = new SQLException("SQL0551N not authorized", "42501", -551);
		SQLException thrown = assertThrows(SQLException.class,
				() -> support.tryLock(lockConnection("DB2LOCK", new boolean[] { false }, true, 0, denied), parent));
		assertEquals(-551, thrown.getErrorCode());
		SQLException parameter = assertThrows(SQLException.class,
				() -> support.tryLock(lockConnection("DB2LOCK", new boolean[] { false }, true, 3, null), parent));
		assertTrue(parameter.getMessage().contains("returned 3"), parameter.getMessage());
	}

	@Test
	void dbmsLockAvailabilityIsReadFromTheCatalog() throws SQLException {
		assertTrue(Db2PartitionApplySupport
				.isDbmsLockAvailable(lockConnection("DB2LOCK", new boolean[] { false }, true, 0, null)));
		assertFalse(Db2PartitionApplySupport
				.isDbmsLockAvailable(lockConnection("DB2LOCK", new boolean[] { false }, false, 0, null)));
		// Db2 11.5 keeps DBMS_LOCK in a table and loses track of it: an in-JVM lock
		majorVersion = 11;
		try {
			assertFalse(Db2PartitionApplySupport
					.isDbmsLockAvailable(lockConnection("DB2LOCK", new boolean[] { false }, true, 0, null)));
		} finally {
			majorVersion = 12;
		}
	}

	/** {@code getDatabaseMajorVersion()} of the lock connections. */
	private static int majorVersion = 12;

	/** {@code getAutoCommit()} of the lock connections, and their rollbacks. */
	private static boolean autoCommit = true;

	private static int rollbacks;

	/**
	 * A release in manual commit is rolled back: Db2 does not let a connection
	 * close with the unit of work of the release open (ERRORCODE -4471).
	 */
	@Test
	void releaseInManualCommitEndsItsUnitOfWork() throws SQLException {
		Db2PartitionApplySupport support = new Db2PartitionApplySupport();
		TableIdentity parent = new TableIdentity(93L, "APP", "EVENTS_UOW");
		autoCommit = false;
		rollbacks = 0;
		try {
			java.sql.Connection connection = lockConnection("DB2LOCK", new boolean[] { false }, true, 0, null);
			assertTrue(support.tryLock(connection, parent));
			support.transactionEnded(connection);
			assertEquals(1, rollbacks);
			// nothing is held: no unit of work is started
			support.transactionEnded(connection);
			assertEquals(1, rollbacks);
		} finally {
			autoCommit = true;
		}
	}

	/**
	 * A connection for the run lock: {@code moduleExists} is what
	 * {@code SYSCAT.MODULES} shows, {@code requestResult} what
	 * {@code DBMS_LOCK.REQUEST} returns, and {@code callError}, when given, the
	 * error of {@code DBMS_LOCK.ALLOCATE_UNIQUE}.
	 */
	private static java.sql.Connection lockConnection(String dbName, boolean[] closed, boolean moduleExists,
			int requestResult, SQLException callError) {
		return lockConnection(dbName, closed, moduleExists, requestResult, 0, callError);
	}

	/** As above, with {@code releaseResult} what {@code DBMS_LOCK.RELEASE} returns. */
	private static java.sql.Connection lockConnection(String dbName, boolean[] closed, boolean moduleExists,
			int requestResult, int releaseResult, SQLException callError) {
		ClassLoader loader = Db2PartitionMaintenanceTest.class.getClassLoader();
		return (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(loader,
				new Class<?>[] { java.sql.Connection.class }, (p, m, a) -> switch (m.getName()) {
				case "isClosed" -> closed[0];
				case "getAutoCommit" -> autoCommit;
				case "rollback" -> {
					rollbacks++;
					yield null;
				}
				case "getMetaData" -> java.lang.reflect.Proxy.newProxyInstance(loader,
						new Class<?>[] { java.sql.DatabaseMetaData.class }, (mp, mm, ma) -> switch (mm.getName()) {
						case "getDatabaseMajorVersion" -> majorVersion;
						default -> throw new UnsupportedOperationException(mm.getName());
						});
				case "prepareCall" -> {
					if (callError != null) {
						throw callError;
					}
					yield (java.sql.CallableStatement) java.lang.reflect.Proxy.newProxyInstance(loader,
							new Class<?>[] { java.sql.CallableStatement.class }, (sp, sm, sa) -> switch (sm.getName()) {
							case "setString", "registerOutParameter", "close" -> null;
							case "execute" -> true;
							case "getString" -> "HANDLE-1";
							default -> throw new UnsupportedOperationException(sm.getName());
							});
				}
				case "prepareStatement" -> {
					String sql = (String) a[0];
					if (!sql.contains("SYSCAT.MODULES")) {
						throw new UnsupportedOperationException(sql);
					}
					int value = moduleExists ? 1 : 0;
					yield (java.sql.PreparedStatement) java.lang.reflect.Proxy.newProxyInstance(loader,
							new Class<?>[] { java.sql.PreparedStatement.class }, (sp, sm, sa) -> switch (sm.getName()) {
							case "setString", "setInt", "close" -> null;
							case "executeQuery" -> {
								boolean[] read = { false };
								yield (java.sql.ResultSet) java.lang.reflect.Proxy.newProxyInstance(loader,
										new Class<?>[] { java.sql.ResultSet.class }, (rp, rm, ra) -> switch (rm.getName()) {
										case "next" -> !read[0] && (read[0] = true);
										case "getInt" -> value;
										case "close" -> null;
										default -> throw new UnsupportedOperationException(rm.getName());
										});
							}
							default -> throw new UnsupportedOperationException(sm.getName());
							});
				}
				case "createStatement" -> (java.sql.Statement) java.lang.reflect.Proxy.newProxyInstance(loader,
						new Class<?>[] { java.sql.Statement.class }, (sp, sm, sa) -> switch (sm.getName()) {
						// the compound statement of DBMS_LOCK gives its result by SQLSTATE
						case "execute" -> {
							String sql = (String) sa[0];
							int result = sql.contains("DBMS_LOCK.REQUEST") ? requestResult : releaseResult;
							if (sql.contains("DBMS_LOCK.REQUEST") && (result == 1 || result == 2)) {
								throw new SQLException("DBMS_LOCK.REQUEST returned " + result, "75L01", -438);
							}
							if (result != 0 && result != 4) {
								throw new SQLException("DBMS_LOCK returned " + result, "75L02", -438);
							}
							yield false;
						}
						case "executeQuery" -> {
							boolean[] read = { false };
							yield (java.sql.ResultSet) java.lang.reflect.Proxy.newProxyInstance(loader,
									new Class<?>[] { java.sql.ResultSet.class }, (rp, rm, ra) -> switch (rm.getName()) {
									case "next" -> !read[0] && (read[0] = true);
									case "getString" -> dbName;
									case "close" -> null;
									default -> throw new UnsupportedOperationException(rm.getName());
									});
						}
						case "close" -> null;
						default -> throw new UnsupportedOperationException(sm.getName());
						});
				default -> throw new UnsupportedOperationException(m.getName());
				});
	}
}
