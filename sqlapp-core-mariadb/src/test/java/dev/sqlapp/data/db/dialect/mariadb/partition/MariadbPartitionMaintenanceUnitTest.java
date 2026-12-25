/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.maintenance.partition.ExistingPartition;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport.FailureKind;
import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionBoundValue;
import dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory.DetachMode;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Partition;
import dev.sqlapp.data.schemas.PartitioningType;
import dev.sqlapp.data.schemas.Table;

class MariadbPartitionMaintenanceUnitTest {

	private static Table parent() {
		Table table = new Table("orders");
		table.setSchemaName("shop");
		Column created = new Column("created");
		created.setDataTypeName("date");
		table.getColumns().add(created);
		table.toPartitioning();
		table.getPartitioning().setPartitioningType(PartitioningType.Range);
		table.getPartitioning().getPartitioningColumns().addExpression("to_days(`created`)");
		return table;
	}

	private static PartitionBound bound(LocalDate lower, LocalDate upper) {
		return PartitionBound.range(List.of(PartitionBoundValue.of(lower.toString(), lower)),
				List.of(PartitionBoundValue.of(upper.toString(), upper)), null);
	}

	@Test
	void dialectVersionBoundariesEnablePartitionMaintenanceFrom105AndNativeConvertFrom107() {
		Dialect d104 = DialectResolver.getInstance().getDialect("MariaDB", 10, 4, 34);
		assertNull(d104.createPartitionDdlFactory());
		assertNull(d104.createPartitionInspector());
		assertNull(d104.createPartitionApplySupport());

		Dialect d105 = DialectResolver.getInstance().getDialect("MariaDB", 10, 5, 29);
		MariadbPartitionDdlFactory f105 = assertInstanceOf(MariadbPartitionDdlFactory.class,
				d105.createPartitionDdlFactory());
		assertFalse(f105.usesNativeConvert());
		assertTrue(f105.finishesPendingDetaches());
		assertInstanceOf(MariadbPartitionInspector.class, d105.createPartitionInspector());
		assertInstanceOf(MariadbPartitionApplySupport.class, d105.createPartitionApplySupport());

		Dialect d106 = DialectResolver.getInstance().getDialect("MariaDB", 10, 6, 20);
		MariadbPartitionDdlFactory f106 = assertInstanceOf(MariadbPartitionDdlFactory.class,
				d106.createPartitionDdlFactory());
		assertFalse(f106.usesNativeConvert());

		for (int[] ver : new int[][] { { 10, 7, 0 }, { 10, 11, 8 }, { 11, 4, 5 }, { 11, 8, 2 }, { 12, 1, 0 } }) {
			Dialect d = DialectResolver.getInstance().getDialect("MariaDB", ver[0], ver[1], ver[2]);
			MariadbPartitionDdlFactory f = assertInstanceOf(MariadbPartitionDdlFactory.class,
					d.createPartitionDdlFactory());
			assertTrue(f.usesNativeConvert(), "Expected nativeConvert for " + ver[0] + "." + ver[1]);
			assertFalse(f.finishesPendingDetaches());
			assertInstanceOf(MariadbPartitionInspector.class, d.createPartitionInspector());
			assertInstanceOf(MariadbPartitionApplySupport.class, d.createPartitionApplySupport());
		}
	}

	@Test
	void mariadb105DetachesByExchangeAndDropWithFinalize() {
		MariadbPartitionDdlFactory factory = new MariadbPartitionDdlFactory(false);
		List<String> sql = factory.detachPartition(parent(), new Table("orders_p202401"), DetachMode.NORMAL).stream()
				.map(SqlOperation::getSqlText).toList();
		assertEquals(List.of("CREATE TABLE `shop`.`orders_p202401` LIKE `shop`.`orders`",
				"ALTER TABLE `shop`.`orders_p202401` REMOVE PARTITIONING",
				"LOCK TABLES `shop`.`orders` WRITE, `shop`.`orders_p202401` WRITE",
				"ALTER TABLE `shop`.`orders` EXCHANGE PARTITION `orders_p202401` WITH TABLE `shop`.`orders_p202401`",
				"ALTER TABLE `shop`.`orders` DROP PARTITION `orders_p202401`", "UNLOCK TABLES"), sql);
		assertEquals(sql, factory.detachPartition(parent(), new Table("orders_p202401"), DetachMode.FINALIZE).stream()
				.map(SqlOperation::getSqlText).toList());
		assertTrue(factory.requiresNoTransaction(DetachMode.NORMAL));
		assertTrue(factory.finishesPendingDetaches());
		assertThrows(IllegalArgumentException.class,
				() -> factory.detachPartition(parent(), new Table("p"), DetachMode.CONCURRENTLY));
	}

	@Test
	void mariadb107PlusDetachesWithNativeConvertPartition() {
		MariadbPartitionDdlFactory factory = new MariadbPartitionDdlFactory(true);
		List<String> sql = factory.detachPartition(parent(), new Table("orders_p202401"), DetachMode.NORMAL).stream()
				.map(SqlOperation::getSqlText).toList();
		assertEquals(List
				.of("ALTER TABLE `shop`.`orders` CONVERT PARTITION `orders_p202401` TO TABLE `shop`.`orders_p202401`"),
				sql);
		assertTrue(factory.requiresNoTransaction(DetachMode.NORMAL));
		assertFalse(factory.finishesPendingDetaches());
		assertTrue(factory.detachPreconditionDescription().contains("CONVERT PARTITION"));
		assertThrows(IllegalArgumentException.class,
				() -> factory.detachPartition(parent(), new Table("p"), DetachMode.CONCURRENTLY));
		assertThrows(IllegalArgumentException.class,
				() -> factory.detachPartition(parent(), new Table("p"), DetachMode.FINALIZE));
	}

	@Test
	void creationAndMaxvalueSplitUseMariadbAlterTableGrammar() {
		MariadbPartitionDdlFactory factory = new MariadbPartitionDdlFactory(true);
		assertEquals("ALTER TABLE `shop`.`orders` ADD PARTITION (PARTITION `orders_p202402` VALUES LESS THAN (739311))",
				factory.createPartition(parent(), new Table("orders_p202402"),
						bound(LocalDate.of(2024, 2, 1), LocalDate.of(2024, 3, 1))).get(0).getSqlText());
		assertEquals(
				"ALTER TABLE `shop`.`orders` REORGANIZE PARTITION `pmax` INTO (PARTITION `orders_p202402` VALUES LESS THAN (739311), PARTITION `pmax` VALUES LESS THAN (MAXVALUE))",
				factory.splitUnboundedPartition(parent(), new Table("orders_p202402"),
						bound(LocalDate.of(2024, 2, 1), LocalDate.of(2024, 3, 1)), "pmax").get(0).getSqlText());
		Table detached = new Table("orders_p202401");
		detached.setSchemaName("shop");
		assertEquals("ALTER TABLE `shop`.`orders_p202401` RENAME TO `arch`.`orders_p202401`",
				factory.archiveTable(detached, "arch").get(0).getSqlText());
		assertEquals("DROP TABLE `shop`.`orders_p202401`", factory.dropTable(detached).get(0).getSqlText());
	}

	@Test
	void inspectorPendingBehaviorDependsOnNativeConvert() {
		Table parent = parent();
		Partition p1 = new Partition("orders_p202401");
		p1.setHighValue("739282");
		parent.getPartitioning().getPartitions().add(p1);

		Table sameNameTable = new Table("orders_p202401");
		sameNameTable.setSchemaName("shop");

		List<ExistingPartition> legacy = new MariadbPartitionInspector(false).partitionsOf(parent,
				List.of(sameNameTable));
		assertEquals(1, legacy.size());
		assertTrue(legacy.get(0).detachPending());

		List<ExistingPartition> nativeConvert = new MariadbPartitionInspector(true).partitionsOf(parent,
				List.of(sameNameTable));
		assertEquals(1, nativeConvert.size());
		assertFalse(nativeConvert.get(0).detachPending());
	}

	@Test
	void statementTimeoutFormattingAndSettingComparisonHandleDecimals() {
		MariadbPartitionApplySupport support = new MariadbPartitionApplySupport(true);
		assertEquals("max_statement_time", support.statementTimeoutVariable());
		assertEquals("information_schema.INNODB_SYS_TABLES", support.innodbTablesTable());
		assertEquals("0.001", support.formatStatementTimeout(Duration.ofMillis(1)));
		assertEquals("1.500", support.formatStatementTimeout(Duration.ofMillis(1500)));
		assertEquals("30.000", support.formatStatementTimeout(Duration.ofSeconds(30)));
		assertTrue(support.isValidSettingValue("0"));
		assertTrue(support.isValidSettingValue("0.000000"));
		assertTrue(support.isValidSettingValue("86400"));
		assertFalse(support.isValidSettingValue("0; DROP TABLE x"));
		assertTrue(support.settingValuesEqual("0", "0.000000"));
		assertTrue(support.settingValuesEqual("1.500", "1.500000"));
		assertFalse(support.settingValuesEqual("1.500", "2.000"));
	}

	@Test
	void classifiesMariaDbTimeoutAndLockErrors() {
		MariadbPartitionApplySupport support = new MariadbPartitionApplySupport(true);
		assertEquals(FailureKind.STATEMENT_TIMEOUT,
				support.classify(new SQLException("Query execution was interrupted (max_statement_time exceeded)",
						"70100", MariadbPartitionApplySupport.ER_STATEMENT_TIMEOUT)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT,
				support.classify(new SQLTimeoutException("Statement cancelled", "70100")));
		assertEquals(FailureKind.LOCK_TIMEOUT,
				support.classify(new SQLException("Lock wait timeout exceeded", "HY000", 1205)));
		assertEquals(FailureKind.CONNECTION, support.classify(new SQLException("Socket closed", "08S01")));
	}
}
