/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb;

import static org.junit.jupiter.api.Assertions.*;
import java.util.Map;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.tidb.metadata.TiDbExtendedTableOptions;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

class TiDbPhysicalOptionsTest {
	@Test
	void readsServerOptionsWithoutReadingQuotedCommentTextAsSql() {
		Table table = new Table("t");
		TiDbExtendedTableOptions.read(table, """
				CREATE TABLE `t` (`created` datetime COMMENT 'text ) TTL=evil', `note` varchar(50) DEFAULT ')')
				ENGINE=InnoDB COMMENT='AUTO_ID_CACHE=999 TTL_ENABLE=''ON'''
				/*T![auto_id_cache] AUTO_ID_CACHE=1 */ /*T! PRE_SPLIT_REGIONS=2 */
				/*T![ttl] TTL=`created` + INTERVAL 7 DAY */ /*T![ttl] TTL_ENABLE='OFF' TTL_JOB_INTERVAL='1h' */
				""");
		assertEquals("1", table.getSpecifics().get(TiDB.AUTO_ID_CACHE));
		assertEquals("2", table.getSpecifics().get(TiDB.PRE_SPLIT_REGIONS));
		assertEquals("created", table.getSpecifics().get(TiDB.TTL_COLUMN));
		assertEquals("7", table.getSpecifics().get(TiDB.TTL_INTERVAL));
		assertEquals("DAY", table.getSpecifics().get(TiDB.TTL_UNIT));
		assertEquals("OFF", table.getSpecifics().get(TiDB.TTL_ENABLE));
	}

	@Test
	void quotedPolicyNamesDoNotBecomePhysicalOptions() {
		var table = new Table("t");
		TiDbExtendedTableOptions.read(table,
				"CREATE TABLE `t` (`id` INT) PLACEMENT POLICY=`AUTO_ID_CACHE=999 TTL=invalid`");
		assertTrue(table.getSpecifics().isEmpty());
	}

	@Test
	void rejectsUnsupportedTtlExpressionsRatherThanDroppingThem() {
		assertThrows(IllegalStateException.class, () -> TiDbExtendedTableOptions.read(new Table("t"),
				"CREATE TABLE `t` (`created` datetime) TTL=`created` + INTERVAL (1+2) DAY"));
	}

	@Test
	void generatesAndValidatesTtlAndTiFlashOptions() {
		var table = new Table("events");
		table.getColumns().add("created", c -> c.setDataType(DataType.TIMESTAMP));
		table.getSpecifics().putAll(Map.of(TiDB.TTL_COLUMN, "created", TiDB.TTL_INTERVAL, "7", TiDB.TTL_UNIT, "DAY",
				TiDB.TTL_ENABLE, "OFF", TiDB.TTL_JOB_INTERVAL, "1h", TiDB.TIFLASH_REPLICAS, "1",
				TiDB.TIFLASH_LABELS, "zone,rack"));
		var registry = new TiDb76().createSqlFactoryRegistry();
		var sql = registry.createSql(table, SqlType.CREATE);
		assertTrue(sql.getFirst().getSqlText().contains("TTL=`created` + INTERVAL 7 DAY"));
		assertTrue(sql.getLast().getSqlText().contains("SET TIFLASH REPLICA 1 LOCATION LABELS 'zone','rack'"));
		table.getSpecifics().put(TiDB.TTL_INTERVAL, "0");
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.CREATE));
	}

	@Test
	void optionsAreStrictAndKeepNumericTinyIntMapping() {
		var original = new TiDb76();
		assertEquals(original, new dev.sqlapp.data.db.dialect.tidb.resolver.TiDbDialectResolver()
				.applyDialectOptions(original, null));
		var resolver = DialectResolver.getInstance();
		var dialect = (TiDb75) resolver.getDialect("TiDB", 8, 5, null,
				Map.of("mysql.tinyInt1Mapping", "NUMERIC", "tidb.readExtendedTableOptions", "true",
						"tidb.maintenanceClusterId", "cluster-a"));
		assertTrue(dialect.isReadExtendedTableOptions());
		assertEquals("cluster-a", dialect.getMaintenanceClusterId());
		assertEquals(dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping.NUMERIC, dialect.getTinyInt1Mapping());
		var remapped = (TiDb75) new dev.sqlapp.data.db.dialect.tidb.resolver.TiDbDialectResolver()
				.applyDialectOptions(dialect, Map.of("mysql.tinyInt1Mapping", "BOOLEAN"));
		assertTrue(remapped.isReadExtendedTableOptions());
		assertEquals("cluster-a", remapped.getMaintenanceClusterId());
		assertThrows(IllegalArgumentException.class, () -> resolver.getDialect("TiDB", 8, 5, null,
				Map.of("tidb.readExtendedTableOptions", "yes")));
		assertThrows(IllegalArgumentException.class, () -> resolver.getDialect("TiDB", 8, 5, null,
				Map.of("tidb.maintenanceClusterId", "")));
	}
}
