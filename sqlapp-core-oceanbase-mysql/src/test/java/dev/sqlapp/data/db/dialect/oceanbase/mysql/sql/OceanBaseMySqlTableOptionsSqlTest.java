/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.sql;

import static dev.sqlapp.data.db.dialect.oceanbase.mysql.sql.OceanBaseMySqlTableOptions.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql42;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql43;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DefaultSchemaEqualsHandler;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.PartitioningType;
import dev.sqlapp.data.schemas.Table;

class OceanBaseMySqlTableOptionsSqlTest {
	private final Dialect dialect = new OceanBaseMySql43();

	private static Table table() {
		var table = new Table("t");
		table.getColumns().add("id", c -> c.setDataType(DataType.INT));
		table.setPrimaryKey("pk", table.getColumns().get("id"));
		return table;
	}

	private String create(final Dialect dialect, final Table table) {
		return dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).getFirst().getSqlText();
	}

	private List<String> alter(final Table original, final Table target) {
		var difference = original.diff(target, new DefaultSchemaEqualsHandler());
		return dialect.createSqlFactoryRegistry().getSqlFactory(difference).createDiffSql(difference).stream()
				.map(SqlOperation::getSqlText).toList();
	}

	@Test
	void createEmitsOptionsAndPutsTheColumnGroupAfterThePartitionClause() {
		var table = table();
		table.getSpecifics().put(COMPRESSION, "LZ4_1.0");
		table.getSpecifics().put(BLOCK_SIZE, "32768");
		table.getSpecifics().put(TABLEGROUP, "Tg 1");
		table.getSpecifics().put(TABLE_MODE, "queuing");
		table.getSpecifics().put(DUPLICATE_SCOPE, "cluster");
		table.getSpecifics().put(ORGANIZATION, "heap");
		table.getSpecifics().put(COLUMN_GROUP, "ALL COLUMNS ,each   column");
		String sql = create(dialect, table);
		assertTrue(sql.contains(" ORGANIZATION HEAP COMPRESSION = 'lz4_1.0' BLOCK_SIZE = 32768 TABLEGROUP = `Tg 1`"
				+ " TABLE_MODE = 'QUEUING' DUPLICATE_SCOPE = 'CLUSTER'"), sql);
		assertTrue(sql.endsWith(" WITH COLUMN GROUP(all columns, each column)"), sql);

		var partitioned = table();
		var partitioning = new Partitioning(PartitioningType.Hash);
		partitioning.getPartitioningColumns().add(partitioned.getColumns().get("id"));
		partitioning.setPartitionSize(4);
		partitioned.setPartitioning(partitioning);
		partitioned.getSpecifics().put(COMPRESSION, "lz4_1.0");
		partitioned.getSpecifics().put(COLUMN_GROUP, "each column");
		String partitionedSql = create(dialect, partitioned);
		int compressionPos = partitionedSql.indexOf("COMPRESSION = 'lz4_1.0'");
		int partitionPos = partitionedSql.indexOf("PARTITION BY");
		int columnGroupPos = partitionedSql.indexOf("WITH COLUMN GROUP(each column)");
		assertTrue(compressionPos > 0 && partitionPos > compressionPos && columnGroupPos > partitionPos,
				partitionedSql);

		var plain = create(dialect, table());
		for (String option : List.of("COMPRESSION", "BLOCK_SIZE", "TABLEGROUP", "TABLE_MODE", "DUPLICATE_SCOPE",
				"ORGANIZATION", "COLUMN GROUP"))
			assertFalse(plain.contains(option), plain);
		// Built-in defaults stored explicitly are not repeated.
		var defaults = table();
		defaults.getSpecifics().put(TABLE_MODE, "NORMAL");
		defaults.getSpecifics().put(DUPLICATE_SCOPE, "NONE");
		defaults.getSpecifics().put(ORGANIZATION, "INDEX");
		assertEquals(plain, create(dialect, defaults));
	}

	@Test
	void invalidValuesFailInsteadOfReachingTheServer() {
		for (String[] option : new String[][] { { COMPRESSION, "lz4'; DROP TABLE x; --" }, { BLOCK_SIZE, "0" },
				{ BLOCK_SIZE, "16k" }, { TABLE_MODE, "fast" }, { DUPLICATE_SCOPE, "zone" }, { ORGANIZATION, "hash" },
				{ COLUMN_GROUP, "g1(a, b)" } }) {
			var table = table();
			table.getSpecifics().put(option[0], option[1]);
			assertThrows(IllegalArgumentException.class, () -> create(dialect, table), option[0]);
		}
	}

	@Test
	void release42RefusesColumnGroupsAndHeapTables() {
		var release42 = new OceanBaseMySql42();
		for (String[] option : new String[][] { { COLUMN_GROUP, "each column" }, { ORGANIZATION, "HEAP" } }) {
			var table = table();
			table.getSpecifics().put(option[0], option[1]);
			var e = assertThrows(IllegalArgumentException.class, () -> create(release42, table));
			assertTrue(e.getMessage().contains("OceanBase 4.3"), e.getMessage());
		}
		var table = table();
		table.getSpecifics().put(COMPRESSION, "lz4_1.0");
		table.getSpecifics().put(TABLE_MODE, "QUEUING");
		assertTrue(create(release42, table).contains("COMPRESSION = 'lz4_1.0' TABLE_MODE = 'QUEUING'"));

		var originalColumns = table();
		originalColumns.getSpecifics().put(COLUMN_GROUP, "each column");
		var diff = originalColumns.diff(table(), new DefaultSchemaEqualsHandler());
		var alterError = assertThrows(IllegalArgumentException.class,
				() -> release42.createSqlFactoryRegistry().getSqlFactory(diff).createDiffSql(diff));
		assertTrue(alterError.getMessage().contains("OceanBase 4.3"), alterError.getMessage());
	}

	@Test
	void alterSetsChangedOptionsAndRestoresDefaultsForRemovedOnes() {
		var original = table();
		original.getSpecifics().put(COMPRESSION, "lz4_1.0");
		original.getSpecifics().put(BLOCK_SIZE, "32768");
		original.getSpecifics().put(TABLEGROUP, "tg1");
		original.getSpecifics().put(TABLE_MODE, "QUEUING");
		original.getSpecifics().put(DUPLICATE_SCOPE, "CLUSTER");
		assertEquals(List.of("ALTER TABLE t COMPRESSION = 'zstd_1.3.8', BLOCK_SIZE = 16384, TABLEGROUP = '',"
				+ " TABLE_MODE = 'NORMAL', DUPLICATE_SCOPE = 'NONE'"), alter(original, table()));
		var target = table();
		target.getSpecifics().put(COMPRESSION, "none");
		target.getSpecifics().put(TABLEGROUP, "tg2");
		assertEquals(List.of("ALTER TABLE t COMPRESSION = 'none', BLOCK_SIZE = 16384, TABLEGROUP = tg2,"
				+ " TABLE_MODE = 'NORMAL', DUPLICATE_SCOPE = 'NONE'"), alter(original, target));
	}

	@Test
	void alterRewritesColumnGroupsInSeparateStatementsAndRefusesOrganizationChanges() {
		var row = table();
		var columns = table();
		columns.getSpecifics().put(COLUMN_GROUP, "each column");
		assertEquals(List.of("ALTER TABLE t ADD COLUMN GROUP(each column)"), alter(row, columns));
		assertEquals(List.of("ALTER TABLE t DROP COLUMN GROUP(each column)"), alter(columns, row));
		var both = table();
		both.getSpecifics().put(COLUMN_GROUP, "all columns, each column");
		both.getSpecifics().put(COMPRESSION, "lz4_1.0");
		assertEquals(List.of("ALTER TABLE t COMPRESSION = 'lz4_1.0'", "ALTER TABLE t DROP COLUMN GROUP(each column)",
				"ALTER TABLE t ADD COLUMN GROUP(all columns, each column)"), alter(columns, both));

		var heap = table();
		heap.getSpecifics().put(ORGANIZATION, "HEAP");
		var e = assertThrows(UnsupportedOperationException.class, () -> alter(row, heap));
		assertTrue(e.getMessage().contains("organization"), e.getMessage());

		// Default organization (INDEX) and case-only differences are no-ops.
		var explicitIndex = table();
		explicitIndex.getSpecifics().put(ORGANIZATION, "index");
		assertEquals(List.of(), alter(row, explicitIndex));
		assertEquals(List.of(), alter(explicitIndex, row));
		var heapLower = table();
		heapLower.getSpecifics().put(ORGANIZATION, "heap");
		assertEquals(List.of(), alter(heap, heapLower));

		// Explicit defaults and case-only option differences emit no ALTER statement.
		var explicitDefaults = table();
		explicitDefaults.getSpecifics().put(COMPRESSION, "ZSTD_1.3.8");
		explicitDefaults.getSpecifics().put(BLOCK_SIZE, "16384");
		explicitDefaults.getSpecifics().put(TABLEGROUP, "");
		explicitDefaults.getSpecifics().put(TABLE_MODE, "normal");
		explicitDefaults.getSpecifics().put(DUPLICATE_SCOPE, "none");
		assertEquals(List.of(), alter(row, explicitDefaults));
		assertEquals(List.of(), alter(explicitDefaults, row));

		var upper = table();
		upper.getSpecifics().put(COMPRESSION, "LZ4_1.0");
		upper.getSpecifics().put(TABLE_MODE, "queuing");
		upper.getSpecifics().put(DUPLICATE_SCOPE, "cluster");
		var lower = table();
		lower.getSpecifics().put(COMPRESSION, "lz4_1.0");
		lower.getSpecifics().put(TABLE_MODE, "QUEUING");
		lower.getSpecifics().put(DUPLICATE_SCOPE, "CLUSTER");
		assertEquals(List.of(), alter(upper, lower));
	}

	@Test
	void catalogCodesMapToOptionNamesAndUnknownCodesFail() {
		assertEquals("NORMAL", tableMode(0));
		assertEquals("QUEUING", tableMode(1));
		assertEquals("MODERATE", tableMode(3));
		assertEquals("SUPER", tableMode(4));
		assertEquals("EXTREME", tableMode(0x10205));
		assertEquals("QUEUING", tableMode(0x40010201L));
		assertEquals("HEAP", organization(0x40010200L));
		assertEquals("INDEX", organization(0x10205));
		assertThrows(IllegalStateException.class, () -> tableMode(2));
		assertThrows(IllegalStateException.class, () -> tableMode(6));
		assertEquals("NONE", duplicateScope(0));
		assertEquals("CLUSTER", duplicateScope(1));
		assertThrows(IllegalStateException.class, () -> duplicateScope(2));
		assertNull(columnGroup(0, 0, 0));
		assertEquals("all columns", columnGroup(1, 0, 0));
		assertEquals("each column", columnGroup(0, 3, 0));
		assertEquals("all columns, each column", columnGroup(1, 2, 0));
		assertThrows(IllegalStateException.class, () -> columnGroup(1, 0, 1));
	}
}
