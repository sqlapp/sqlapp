/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.oracle.DialectHolder;
import dev.sqlapp.data.db.maintenance.partition.DefaultRowMovePolicy;
import dev.sqlapp.data.db.maintenance.partition.ExistingPartition;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport.FailureKind;
import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionBoundValue;
import dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiry;
import dev.sqlapp.data.db.maintenance.partition.PartitionInterval;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.db.maintenance.partition.PartitionMaintenance;
import dev.sqlapp.data.db.maintenance.partition.PartitionMaintenanceResult;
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
 * Unit tests for Oracle 18c+ partition maintenance (keys, inspector, DDL
 * factory, planner, and apply support).
 */
class OraclePartitionMaintenanceUnitTest {

	private static final Dialect DIALECT = DialectHolder.oracle19cDialect;

	private static Table dateTable(boolean withMaxValue) {
		Table table = new Table("EVENTS");
		table.setSchemaName("APP");
		table.setDialect(DIALECT);
		table.getColumns().add("ID", c -> c.setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add("CREATED_AT", c -> c.setDataType(DataType.DATETIME).setNotNull(true));
		table.toPartitioning();
		table.getPartitioning().setPartitioningType(PartitioningType.Range);
		table.getPartitioning().getPartitioningColumns().add("CREATED_AT");
		table.getPartitioning().getPartitions().add(new Partition("EVENTS_P202601")
				.setHighValue("TO_DATE(' 2026-02-01 00:00:00', 'SYYYY-MM-DD HH24:MI:SS', 'NLS_CALENDAR=GREGORIAN')"));
		table.getPartitioning().getPartitions().add(new Partition("EVENTS_P202602")
				.setHighValue("TO_DATE(' 2026-03-01 00:00:00', 'SYYYY-MM-DD HH24:MI:SS', 'NLS_CALENDAR=GREGORIAN')"));
		if (withMaxValue) {
			table.getPartitioning().getPartitions().add(new Partition("PMAX").setHighValue("MAXVALUE"));
		}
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
				.add(new Partition("LOGS_P202601").setHighValue("TIMESTAMP' 2026-02-01 00:00:00'"));
		return table;
	}

	@Test
	void wiresPartitionMaintenanceOnOracle18cAndLaterOnly() {
		assertNull(DialectHolder.oracle12cDialect.createPartitionInspector());
		assertNull(DialectHolder.oracle12cDialect.createPartitionDdlFactory());
		assertNull(DialectHolder.oracle12cDialect.createPartitionApplySupport());

		for (Dialect d : List.of(DialectHolder.oracle18cDialect, DialectHolder.oracle19cDialect,
				DialectHolder.oracle23aiDialect, DialectHolder.oracle26aiDialect)) {
			assertNotNull(d.createPartitionInspector());
			assertNotNull(d.createPartitionDdlFactory());
			assertNotNull(d.createPartitionApplySupport());
		}
	}

	@Test
	void parsesAndFormatsDateAndTimestampKeys() {
		OraclePartitionKeys.Key dateKey = OraclePartitionKeys.recognize(dateTable(false));
		assertEquals("2026-02-01T00:00:00", dateKey
				.toLiteral("TO_DATE(' 2026-02-01 00:00:00', 'SYYYY-MM-DD HH24:MI:SS', 'NLS_CALENDAR=GREGORIAN')"));
		assertEquals("TO_DATE('2026-04-01 00:00:00', 'SYYYY-MM-DD HH24:MI:SS', 'NLS_CALENDAR=GREGORIAN')",
				dateKey.toSql(LocalDateTime.of(2026, 4, 1, 0, 0)));
		assertEquals("TO_DATE('2026-04-01 00:00:00', 'SYYYY-MM-DD HH24:MI:SS', 'NLS_CALENDAR=GREGORIAN')",
				dateKey.toSql(LocalDate.of(2026, 4, 1)));

		OraclePartitionKeys.Key tsKey = OraclePartitionKeys.recognize(timestampTable());
		assertEquals("2026-02-01T00:00:00", tsKey.toLiteral("TIMESTAMP' 2026-02-01 00:00:00'"));
		assertEquals("TIMESTAMP '2026-04-01 00:00:00'", tsKey.toSql(LocalDateTime.of(2026, 4, 1, 0, 0)));

		// Composite and interval partitioning are rejected
		Table composite = dateTable(false);
		composite.getPartitioning().setSubPartitioningType(PartitioningType.Hash);
		assertThrows(PartitionKey.UnsupportedKeyException.class, () -> OraclePartitionKeys.recognize(composite));

		Table interval = dateTable(false);
		interval.getPartitioning().getSpecifics().put("INTERVAL", "NUMTOYMINTERVAL(1,'MONTH')");
		assertThrows(PartitionKey.UnsupportedKeyException.class, () -> OraclePartitionKeys.recognize(interval));
	}

	@Test
	void inspectorReadsBoundsAndDetectsPendingDetach() {
		Table parent = dateTable(true);
		Table staging = new Table("EVENTS_P202601");
		staging.setSchemaName("APP");
		OraclePartitionInspector inspector = new OraclePartitionInspector();
		List<ExistingPartition> parts = inspector.partitionsOf(parent, List.of(parent, staging));
		assertEquals(3, parts.size());
		assertTrue(parts.get(0).detachPending());
		assertFalse(parts.get(1).detachPending());
		assertTrue(parts.get(2).bound().upper().get(0).kind() == PartitionBoundValue.Kind.MAXVALUE);
	}

	@Test
	void ddlFactoryReusesAlterTableForCreateSplitAndDetach() {
		OraclePartitionDdlFactory factory = new OraclePartitionDdlFactory(DIALECT);
		Table parent = dateTable(false);
		Table newPart = new Table("EVENTS_P202603").setSchemaName("APP");
		PartitionBound bound = PartitionBound.range(
				List.of(PartitionBoundValue.of("2026-03-01T00:00:00", LocalDateTime.of(2026, 3, 1, 0, 0))),
				List.of(PartitionBoundValue.of("2026-04-01T00:00:00", LocalDateTime.of(2026, 4, 1, 0, 0))), null);

		List<SqlOperation> createOps = factory.createPartition(parent, newPart, bound);
		assertEquals(1, createOps.size());
		assertEquals(SqlType.ADD_PARTITION, createOps.get(0).getSqlType());
		assertEquals(
				"ALTER TABLE APP.EVENTS ADD PARTITION EVENTS_P202603 VALUES LESS THAN"
						+ " (TO_DATE('2026-04-01 00:00:00', 'SYYYY-MM-DD HH24:MI:SS', 'NLS_CALENDAR=GREGORIAN'))",
				createOps.get(0).getSqlText());

		List<SqlOperation> splitOps = factory.splitUnboundedPartition(dateTable(true), newPart, bound, "PMAX");
		assertEquals(1, splitOps.size());
		assertEquals(SqlType.ADD_PARTITION, splitOps.get(0).getSqlType());
		assertTrue(splitOps.get(0).getSqlText().contains("SPLIT PARTITION PMAX AT (TO_DATE('2026-04-01 00:00:00'"),
				splitOps.get(0).getSqlText());
		assertTrue(splitOps.get(0).getSqlText().contains("INTO (PARTITION EVENTS_P202603, PARTITION PMAX)"),
				splitOps.get(0).getSqlText());

		Table oldPart = new Table("EVENTS_P202601").setSchemaName("APP");
		List<SqlOperation> detachOps = factory.detachPartition(parent, oldPart, PartitionDdlFactory.DetachMode.NORMAL);
		assertEquals(List.of(SqlType.CREATE, SqlType.DETACH_PARTITION, SqlType.DROP_PARTITION),
				detachOps.stream().map(SqlOperation::getSqlType).toList());
		assertEquals("CREATE TABLE APP.EVENTS_P202601 FOR EXCHANGE WITH TABLE APP.EVENTS",
				detachOps.get(0).getSqlText());
		assertEquals("ALTER TABLE APP.EVENTS EXCHANGE PARTITION EVENTS_P202601 WITH TABLE APP.EVENTS_P202601"
				+ " WITH VALIDATION UPDATE INDEXES", detachOps.get(1).getSqlText());
		assertEquals("ALTER TABLE APP.EVENTS DROP PARTITION EVENTS_P202601 UPDATE INDEXES",
				detachOps.get(2).getSqlText());

		assertThrows(IllegalArgumentException.class,
				() -> factory.detachPartition(parent, oldPart, PartitionDdlFactory.DetachMode.CONCURRENTLY));
		assertEquals("DROP TABLE APP.EVENTS_P202601 PURGE", factory.dropTable(oldPart).get(0).getSqlText());
		assertEquals("SELECT COUNT(*) FROM (SELECT 1 FROM APP.EVENTS PARTITION (PMAX) WHERE ROWNUM <= 101)",
				factory.countUnboundedRows(dateTable(true), "PMAX", 101));
	}

	@Test
	void plansAdvanceCreationMaxValueSplitAndDetach() {
		Catalog catalog = new Catalog();
		Schema schema = new Schema("APP");
		schema.setDialect(DIALECT);
		schema.getTables().add(dateTable(false));
		schema.getTables().add(timestampTable());
		catalog.getSchemas().add(schema);

		PartitionPolicy datePolicy = new PartitionPolicy("events-monthly", "APP", "EVENTS", PartitionInterval.MONTH,
				ZoneOffset.UTC, 1, 1, "EVENTS_P{start:yyyyMM}",
				new PartitionExpiry(PartitionExpiry.Action.DETACH, PartitionExpiry.Mode.NORMAL, 1));
		PartitionPolicy tsPolicy = new PartitionPolicy("logs-monthly", "APP", "LOGS", PartitionInterval.MONTH,
				ZoneOffset.UTC, 1, null, "LOGS_P{start:yyyyMM}");

		PartitionPlanOptions options = new PartitionPlanOptions(DIALECT, null, Instant.parse("2026-03-15T00:00:00Z"));
		PartitionMaintenanceResult result = PartitionMaintenance.plan(catalog, List.of(datePolicy, tsPolicy), options);

		PartitionPolicyResult eventsResult = result.results().get(0);
		assertEquals(PartitionPolicyResult.Status.CHANGES, eventsResult.status(),
				() -> eventsResult.issues().toString());
		assertEquals(List.of("EVENTS_P202603", "EVENTS_P202604"),
				eventsResult.plan().creates().stream().map(p -> p.name()).toList());
		assertEquals(List.of("EVENTS_P202601"), eventsResult.plan().expiries().stream().map(p -> p.name()).toList());

		PartitionPolicyResult logsResult = result.results().get(1);
		assertEquals(PartitionPolicyResult.Status.CHANGES, logsResult.status(), () -> logsResult.issues().toString());
		assertEquals(List.of("LOGS_P202602", "LOGS_P202603", "LOGS_P202604"),
				logsResult.plan().creates().stream().map(p -> p.name()).toList());
	}

	@Test
	void plansSplitOfMaxValuePartitionWhenMoveRowsEnabled() {
		Catalog catalog = new Catalog();
		Schema schema = new Schema("APP");
		schema.setDialect(DIALECT);
		schema.getTables().add(dateTable(true));
		catalog.getSchemas().add(schema);

		PartitionPolicy policy = new PartitionPolicy("events-split", "APP", "EVENTS", PartitionInterval.MONTH,
				ZoneOffset.UTC, 0, null, "EVENTS_P{start:yyyyMM}", null, new DefaultRowMovePolicy(true, 1000L));
		PartitionMaintenanceResult maintenanceResult = PartitionMaintenance.plan(catalog, List.of(policy),
				new PartitionPlanOptions(DIALECT, null, Instant.parse("2026-03-15T00:00:00Z")));
		PartitionPolicyResult result = maintenanceResult.results().get(0);
		assertEquals(PartitionPolicyResult.Status.CHANGES, result.status(), () -> result.issues().toString());
		assertEquals(1, result.plan().creates().size());
		assertTrue(result.plan().creates().get(0).sql().get(0).getSqlText().contains("SPLIT PARTITION PMAX"));
	}

	@Test
	void classifiesOracleSqlExceptions() {
		OraclePartitionApplySupport support = new OraclePartitionApplySupport();
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException("resource busy", "61000", 54)));
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException("timeout", "61000", 4021)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLException("cancelled", "72000", 1013)));
		assertEquals(FailureKind.CONNECTION, support.classify(new SQLException("io error", "08006", 17002)));
		assertEquals(FailureKind.DDL_ERROR, support.classify(new SQLException("invalid", "42000", 14099)));
	}

	@Test
	void reclaimsStaleInJvmLockWhenOwningConnectionCloses() throws SQLException {
		OraclePartitionApplySupport support = new OraclePartitionApplySupport();
		dev.sqlapp.data.db.maintenance.TableIdentity parent = new dev.sqlapp.data.db.maintenance.TableIdentity(77L,
				"APP", "EVENTS_STALE_LOCK");
		boolean[] closed1 = { false };
		java.sql.Connection conn1 = oracleLocalLockConnection(closed1);
		java.sql.Connection conn2 = oracleLocalLockConnection(new boolean[] { false });

		assertTrue(support.lock(conn1, parent, java.time.Duration.ZERO));
		assertFalse(support.lock(conn2, parent, java.time.Duration.ZERO));
		closed1[0] = true;
		assertTrue(support.lock(conn2, parent, java.time.Duration.ZERO));
		support.transactionEnded(conn2);
	}

	@Test
	void runLockUsesDbmsLockWhenTheUserCanExecuteIt() throws SQLException {
		OraclePartitionApplySupport support = new OraclePartitionApplySupport();
		dev.sqlapp.data.db.maintenance.TableIdentity parent = new dev.sqlapp.data.db.maintenance.TableIdentity(78L,
				"APP", "EVENTS_DBMS_LOCK");
		assertTrue(support.tryLock(oracleLockConnection(new boolean[] { false }, true, 0, null), parent));
		// 1: another session holds the lock
		assertFalse(support.tryLock(oracleLockConnection(new boolean[] { false }, true, 1, null), parent));
	}

	@Test
	void runLockReportsALockThatIsNotReleased() throws SQLException {
		OraclePartitionApplySupport support = new OraclePartitionApplySupport();
		dev.sqlapp.data.db.maintenance.TableIdentity parent = new dev.sqlapp.data.db.maintenance.TableIdentity(80L,
				"APP", "EVENTS_RELEASE");
		// 3: parameter error of DBMS_LOCK.RELEASE; the lock would stay with the session
		java.sql.Connection failing = oracleLockConnection(new boolean[] { false }, true, 0, 3, null);
		assertTrue(support.tryLockSession(failing, parent));
		// false: the applier discards the connection
		assertFalse(support.unlockSession(failing, parent));
		// 4: the session does not own it, so it is not held
		java.sql.Connection notOwned = oracleLockConnection(new boolean[] { false }, true, 0, 4, null);
		assertTrue(support.tryLock(notOwned, parent));
		support.transactionEnded(notOwned);
		java.sql.Connection held = oracleLockConnection(new boolean[] { false }, true, 0, 5, null);
		assertTrue(support.tryLock(held, parent));
		SQLException thrown = assertThrows(SQLException.class, () -> support.runEnded(held));
		assertTrue(thrown.getMessage().contains("could not be released"), thrown.getMessage());
	}

	@Test
	void runLockDoesNotFallBackWhenDbmsLockFails() {
		OraclePartitionApplySupport support = new OraclePartitionApplySupport();
		dev.sqlapp.data.db.maintenance.TableIdentity parent = new dev.sqlapp.data.db.maintenance.TableIdentity(79L,
				"APP", "EVENTS_DBMS_ERROR");
		// a transient error of DBMS_LOCK must not turn into an in-JVM lock
		SQLException transientError = new SQLException("ORA-04068: existing state of packages has been discarded",
				"72000", 4068);
		SQLException thrown = assertThrows(SQLException.class,
				() -> support.tryLock(oracleLockConnection(new boolean[] { false }, true, 0, transientError), parent));
		assertEquals(4068, thrown.getErrorCode());
		// 3: parameter error, reported instead of being taken for contention
		SQLException parameter = assertThrows(SQLException.class,
				() -> support.tryLock(oracleLockConnection(new boolean[] { false }, true, 3, null), parent));
		assertTrue(parameter.getMessage().contains("returned 3"), parameter.getMessage());
	}

	@Test
	void inspectorReportsInJvmRunLockWhenDbmsLockIsNotVisible() throws SQLException {
		assertTrue(OraclePartitionApplySupport
				.isDbmsLockAvailable(oracleLockConnection(new boolean[] { false }, true, 0, null)));
		assertFalse(OraclePartitionApplySupport
				.isDbmsLockAvailable(oracleLockConnection(new boolean[] { false }, false, 0, null)));
	}

	@Test
	void partitionStateReturnsPartitionIdBeforeExchangeAndTableIdAfterExchange() throws SQLException {
		OraclePartitionApplySupport support = new OraclePartitionApplySupport();
		dev.sqlapp.data.db.maintenance.TableIdentity parent = new dev.sqlapp.data.db.maintenance.TableIdentity(10L,
				"APP", "EVENTS");

		java.sql.Connection beforeExchange = oracleDetachStateConnection(1001L, 2002L, false, true);
		dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport.PartitionState s1 = support.partitionState(beforeExchange,
				parent, "APP", "EVENTS_P202601");
		assertEquals(dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport.PartitionState.Kind.DETACH_PENDING, s1.kind());
		assertEquals(1001L, s1.id());

		java.sql.Connection afterExchange = oracleDetachStateConnection(2002L, 1001L, true, false);
		dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport.PartitionState s2 = support.partitionState(afterExchange,
				parent, "APP", "EVENTS_P202601");
		assertEquals(dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport.PartitionState.Kind.DETACH_PENDING, s2.kind());
		assertEquals(1001L, s2.id());

		// Originally empty partition after EXCHANGE (both empty, IDs swapped)
		java.sql.Connection afterEmptyExchange = oracleDetachStateConnection(2002L, 1001L, false, false);
		dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport.PartitionState s3 = support
				.partitionState(afterEmptyExchange, parent, "APP", "EVENTS_P202601");
		assertEquals(dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport.PartitionState.Kind.DETACH_PENDING, s3.kind());
		assertEquals(1001L, s3.id());
	}

	@Test
	void checkDetachPermissionsRequiresLockPrivilegeOnOtherSchema() throws SQLException {
		OraclePartitionApplySupport support = new OraclePartitionApplySupport();
		dev.sqlapp.data.db.maintenance.TableIdentity parent = new dev.sqlapp.data.db.maintenance.TableIdentity(10L,
				"APP", "EVENTS");

		// Other user with ALTER ANY TABLE + CREATE ANY TABLE, no LOCK ANY TABLE and no
		// object privilege -> DENIED
		java.sql.Connection missingLock = oraclePrivilegeConnection("MAINT",
				java.util.Set.of("ALTER ANY TABLE", "CREATE ANY TABLE"), false);
		dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport.PermissionCheck denied = support
				.checkDetachPermissions(missingLock, parent, "APP");
		assertEquals(dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport.PermissionCheck.Result.DENIED, denied.result());
		assertTrue(denied.message().contains("LOCK ANY TABLE"), denied.message());

		// Granted via LOCK ANY TABLE
		java.sql.Connection withLockAny = oraclePrivilegeConnection("MAINT",
				java.util.Set.of("ALTER ANY TABLE", "CREATE ANY TABLE", "LOCK ANY TABLE"), false);
		assertEquals(dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport.PermissionCheck.Result.GRANTED,
				support.checkDetachPermissions(withLockAny, parent, "APP").result());

		// Granted via non-READ object privilege on the table
		dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport.PermissionCheck withObjPriv = support.checkDetachPermissions(
				oraclePrivilegeConnection("MAINT", java.util.Set.of("ALTER ANY TABLE", "CREATE ANY TABLE"), true),
				parent, "APP");
		assertEquals(dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport.PermissionCheck.Result.GRANTED,
				withObjPriv.result());

		// Schema owner needs no extra system privileges
		assertEquals(dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport.PermissionCheck.Result.GRANTED, support
				.checkDetachPermissions(oraclePrivilegeConnection("APP", java.util.Set.of(), false), parent, "APP")
				.result());
	}

	private static java.sql.Connection oraclePrivilegeConnection(String currentUser, java.util.Set<String> sysPrivs,
			boolean hasObjectPrivilege) {
		return (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(
				OraclePartitionMaintenanceUnitTest.class.getClassLoader(), new Class<?>[] { java.sql.Connection.class },
				(p, m, a) -> switch (m.getName()) {
				case "createStatement" -> (java.sql.Statement) java.lang.reflect.Proxy.newProxyInstance(
						OraclePartitionMaintenanceUnitTest.class.getClassLoader(),
						new Class<?>[] { java.sql.Statement.class }, (sp, sm, sa) -> switch (sm.getName()) {
						case "executeQuery" -> {
							boolean[] read = { false };
							yield (java.sql.ResultSet) java.lang.reflect.Proxy.newProxyInstance(
									OraclePartitionMaintenanceUnitTest.class.getClassLoader(),
									new Class<?>[] { java.sql.ResultSet.class }, (rp, rm, ra) -> switch (rm.getName()) {
									case "next" -> !read[0] && (read[0] = true);
									case "getString" -> currentUser;
									case "close" -> null;
									default -> throw new UnsupportedOperationException(rm.getName());
									});
						}
						case "close" -> null;
						default -> throw new UnsupportedOperationException(sm.getName());
						});
				case "prepareStatement" -> {
					String sql = (String) a[0];
					String[] bound = { null };
					yield (java.sql.PreparedStatement) java.lang.reflect.Proxy.newProxyInstance(
							OraclePartitionMaintenanceUnitTest.class.getClassLoader(),
							new Class<?>[] { java.sql.PreparedStatement.class }, (sp, sm, sa) -> switch (sm.getName()) {
							case "setString" -> {
								if ((Integer) sa[0] == 1) {
									bound[0] = (String) sa[1];
								}
								yield null;
							}
							case "close" -> null;
							case "executeQuery" -> {
								boolean[] read = { false };
								int count = sql.contains("SESSION_PRIVS") ? (sysPrivs.contains(bound[0]) ? 1 : 0)
										: (hasObjectPrivilege ? 1 : 0);
								yield (java.sql.ResultSet) java.lang.reflect.Proxy.newProxyInstance(
										OraclePartitionMaintenanceUnitTest.class.getClassLoader(),
										new Class<?>[] { java.sql.ResultSet.class },
										(rp, rm, ra) -> switch (rm.getName()) {
										case "next" -> !read[0] && (read[0] = true);
										case "getInt" -> count;
										case "close" -> null;
										default -> throw new UnsupportedOperationException(rm.getName());
										});
							}
							default -> throw new UnsupportedOperationException(sm.getName());
							});
				}
				default -> throw new UnsupportedOperationException(m.getName());
				});
	}

	@Test
	void executeDetachLocksAndRefusesDropWhenRowsArriveAfterExchange() throws SQLException {
		OraclePartitionApplySupport support = new OraclePartitionApplySupport();
		dev.sqlapp.data.db.maintenance.TableIdentity parent = new dev.sqlapp.data.db.maintenance.TableIdentity(10L,
				"APP", "EVENTS");
		List<String> executedSqls = new java.util.ArrayList<>();
		java.sql.Connection conn = oracleDetachGuardConnection(executedSqls);
		dev.sqlapp.data.db.maintenance.partition.PlannedPartition detach = new dev.sqlapp.data.db.maintenance.partition.PlannedPartition("APP",
				"EVENTS_P202601",
				PartitionBound.range(List.of(PartitionBoundValue.minValue()),
						List.of(PartitionBoundValue.of("2026-02-01")), null),
				null, List.of(new SqlOperation("ALTER TABLE APP.EVENTS DROP PARTITION EVENTS_P202601 UPDATE INDEXES",
						SqlType.DROP_PARTITION)),
				false, List.of());

		SQLException ex = assertThrows(SQLException.class,
				() -> support.executeDetach(conn, parent, detach, new java.util.ArrayList<>()));
		assertTrue(ex.getMessage().contains("refusing to drop non-empty partition"), ex.getMessage());
		assertTrue(
				executedSqls.stream()
						.anyMatch(s -> s.startsWith(
								"LOCK TABLE \"APP\".\"EVENTS\" PARTITION (\"EVENTS_P202601\") IN EXCLUSIVE MODE")),
				executedSqls.toString());
		assertFalse(executedSqls.stream().anyMatch(s -> s.contains("DROP PARTITION")), executedSqls.toString());
	}

	@Test
	void executeDetachSkipsDuplicateExchangeForAlreadyExchangedEmptyPartition() throws SQLException {
		OraclePartitionApplySupport support = new OraclePartitionApplySupport();
		dev.sqlapp.data.db.maintenance.TableIdentity parent = new dev.sqlapp.data.db.maintenance.TableIdentity(10L,
				"APP", "EVENTS");
		List<String> executed = new java.util.ArrayList<>();
		java.sql.Connection conn = oracleDetachStateConnection(2002L, 1001L, false, false);
		dev.sqlapp.data.db.maintenance.partition.PlannedPartition detach = new dev.sqlapp.data.db.maintenance.partition.PlannedPartition("APP",
				"EVENTS_P202601",
				PartitionBound.range(
						List.of(PartitionBoundValue.minValue()), List.of(PartitionBoundValue.of("2026-02-01")), null),
				null,
				List.of(new SqlOperation(
						"ALTER TABLE APP.EVENTS EXCHANGE PARTITION EVENTS_P202601 WITH TABLE APP.EVENTS_P202601 WITH VALIDATION UPDATE INDEXES",
						SqlType.DETACH_PARTITION)),
				false, List.of());

		support.executeDetach(conn, parent, detach, executed);
		assertTrue(executed.isEmpty(), "EXCHANGE must be skipped when standalone ID < partition ID: " + executed);
	}

	private static java.sql.Connection oracleLocalLockConnection(boolean[] closed) {
		return oracleLockConnection(closed, false, 0, new SQLException("DBMS_LOCK must not be called", "65000", 6550));
	}

	/**
	 * A connection for the run lock: {@code dbmsLockVisible} is what
	 * {@code ALL_OBJECTS} shows, {@code requestResult} what
	 * {@code DBMS_LOCK.REQUEST} returns, and {@code callError}, when given, the
	 * error of the PL/SQL call.
	 */
	private static java.sql.Connection oracleLockConnection(boolean[] closed, boolean dbmsLockVisible,
			int requestResult, SQLException callError) {
		return oracleLockConnection(closed, dbmsLockVisible, requestResult, 0, callError);
	}

	/**
	 * As above, with {@code releaseResult} what {@code DBMS_LOCK.RELEASE} returns.
	 */
	private static java.sql.Connection oracleLockConnection(boolean[] closed, boolean dbmsLockVisible,
			int requestResult, int releaseResult, SQLException callError) {
		ClassLoader loader = OraclePartitionMaintenanceUnitTest.class.getClassLoader();
		return (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(loader,
				new Class<?>[] { java.sql.Connection.class }, (p, m, a) -> switch (m.getName()) {
				case "isClosed" -> closed[0];
				case "prepareCall" -> {
					if (callError != null) {
						throw callError;
					}
					yield (java.sql.CallableStatement) java.lang.reflect.Proxy.newProxyInstance(loader,
							new Class<?>[] { java.sql.CallableStatement.class }, (sp, sm, sa) -> switch (sm.getName()) {
							case "setString", "setInt", "registerOutParameter", "close" -> null;
							case "execute" -> true;
							case "getString" -> "HANDLE-1";
							case "getInt" -> ((String) a[0]).contains("RELEASE(") ? releaseResult : requestResult;
							default -> throw new UnsupportedOperationException(sm.getName());
							});
				}
				case "prepareStatement" -> {
					String sql = (String) a[0];
					if (!sql.contains("ALL_OBJECTS")) {
						throw new UnsupportedOperationException(sql);
					}
					yield (java.sql.PreparedStatement) java.lang.reflect.Proxy.newProxyInstance(loader,
							new Class<?>[] { java.sql.PreparedStatement.class }, (sp, sm, sa) -> switch (sm.getName()) {
							case "executeQuery" -> {
								boolean[] read = { false };
								yield (java.sql.ResultSet) java.lang.reflect.Proxy.newProxyInstance(loader,
										new Class<?>[] { java.sql.ResultSet.class },
										(rp, rm, ra) -> switch (rm.getName()) {
										case "next" -> !read[0] && (read[0] = true);
										case "getInt" -> dbmsLockVisible ? 1 : 0;
										case "close" -> null;
										default -> throw new UnsupportedOperationException(rm.getName());
										});
							}
							case "close" -> null;
							default -> throw new UnsupportedOperationException(sm.getName());
							});
				}
				case "createStatement" -> (java.sql.Statement) java.lang.reflect.Proxy.newProxyInstance(loader,
						new Class<?>[] { java.sql.Statement.class }, (sp, sm, sa) -> switch (sm.getName()) {
						case "executeQuery" -> {
							boolean[] read = { false };
							yield (java.sql.ResultSet) java.lang.reflect.Proxy.newProxyInstance(loader,
									new Class<?>[] { java.sql.ResultSet.class }, (rp, rm, ra) -> switch (rm.getName()) {
									case "next" -> !read[0] && (read[0] = true);
									case "getString" -> (Integer) ra[0] == 1 ? "ORCL" : "PDB1";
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

	private static java.sql.Connection oracleDetachStateConnection(long partId, long tableId, boolean standaloneHasRows,
			boolean partitionHasRows) {
		return (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(
				OraclePartitionMaintenanceUnitTest.class.getClassLoader(), new Class<?>[] { java.sql.Connection.class },
				(p, m, a) -> switch (m.getName()) {
				case "prepareStatement" -> {
					String sql = (String) a[0];
					yield (java.sql.PreparedStatement) java.lang.reflect.Proxy.newProxyInstance(
							OraclePartitionMaintenanceUnitTest.class.getClassLoader(),
							new Class<?>[] { java.sql.PreparedStatement.class }, (sp, sm, sa) -> switch (sm.getName()) {
							case "setString", "close" -> null;
							case "executeQuery" -> {
								boolean[] read = { false };
								yield (java.sql.ResultSet) java.lang.reflect.Proxy.newProxyInstance(
										OraclePartitionMaintenanceUnitTest.class.getClassLoader(),
										new Class<?>[] { java.sql.ResultSet.class },
										(rp, rm, ra) -> switch (rm.getName()) {
										case "next" -> !read[0] && (read[0] = true);
										case "getLong" -> sql.contains("TABLE PARTITION") ? partId : tableId;
										case "close" -> null;
										default -> throw new UnsupportedOperationException(rm.getName());
										});
							}
							default -> throw new UnsupportedOperationException(sm.getName());
							});
				}
				case "createStatement" -> (java.sql.Statement) java.lang.reflect.Proxy.newProxyInstance(
						OraclePartitionMaintenanceUnitTest.class.getClassLoader(),
						new Class<?>[] { java.sql.Statement.class }, (sp, sm, sa) -> switch (sm.getName()) {
						case "executeQuery" -> {
							String sql = (String) sa[0];
							boolean has = sql.contains("PARTITION (") ? partitionHasRows : standaloneHasRows;
							boolean[] read = { false };
							yield (java.sql.ResultSet) java.lang.reflect.Proxy.newProxyInstance(
									OraclePartitionMaintenanceUnitTest.class.getClassLoader(),
									new Class<?>[] { java.sql.ResultSet.class }, (rp, rm, ra) -> switch (rm.getName()) {
									case "next" -> has && !read[0] && (read[0] = true);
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

	private static java.sql.Connection oracleDetachGuardConnection(List<String> executedSqls) {
		boolean[] autoCommit = { true };
		return (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(
				OraclePartitionMaintenanceUnitTest.class.getClassLoader(), new Class<?>[] { java.sql.Connection.class },
				(p, m, a) -> switch (m.getName()) {
				case "getAutoCommit" -> autoCommit[0];
				case "setAutoCommit" -> {
					autoCommit[0] = (Boolean) a[0];
					yield null;
				}
				case "rollback" -> null;
				case "prepareStatement" -> (java.sql.PreparedStatement) java.lang.reflect.Proxy.newProxyInstance(
						OraclePartitionMaintenanceUnitTest.class.getClassLoader(),
						new Class<?>[] { java.sql.PreparedStatement.class }, (sp, sm, sa) -> switch (sm.getName()) {
						case "setString", "close" -> null;
						case "executeQuery" -> {
							boolean[] read = { false };
							yield (java.sql.ResultSet) java.lang.reflect.Proxy.newProxyInstance(
									OraclePartitionMaintenanceUnitTest.class.getClassLoader(),
									new Class<?>[] { java.sql.ResultSet.class }, (rp, rm, ra) -> switch (rm.getName()) {
									case "next" -> !read[0] && (read[0] = true);
									case "close" -> null;
									default -> throw new UnsupportedOperationException(rm.getName());
									});
						}
						default -> throw new UnsupportedOperationException(sm.getName());
						});
				case "createStatement" -> (java.sql.Statement) java.lang.reflect.Proxy.newProxyInstance(
						OraclePartitionMaintenanceUnitTest.class.getClassLoader(),
						new Class<?>[] { java.sql.Statement.class }, (sp, sm, sa) -> switch (sm.getName()) {
						case "setQueryTimeout", "close" -> null;
						case "execute" -> {
							executedSqls.add((String) sa[0]);
							yield false;
						}
						case "executeQuery" -> {
							boolean[] read = { false };
							yield (java.sql.ResultSet) java.lang.reflect.Proxy.newProxyInstance(
									OraclePartitionMaintenanceUnitTest.class.getClassLoader(),
									new Class<?>[] { java.sql.ResultSet.class }, (rp, rm, ra) -> switch (rm.getName()) {
									case "next" -> !read[0] && (read[0] = true);
									case "close" -> null;
									default -> throw new UnsupportedOperationException(rm.getName());
									});
						}
						default -> throw new UnsupportedOperationException(sm.getName());
						});
				default -> throw new UnsupportedOperationException(m.getName());
				});
	}
}
