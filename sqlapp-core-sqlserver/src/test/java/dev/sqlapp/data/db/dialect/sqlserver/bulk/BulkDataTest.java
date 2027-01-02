/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.bulk;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Types;
import java.math.BigDecimal;
import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.sqlserver.DialectHolder;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkInsertResolver;
import dev.sqlapp.jdbc.bulk.BulkOption;

class BulkDataTest {
	@Test
	void streamsRowsAndOmitsServerGeneratedColumns() throws Exception {
		final Table table = createTable();
		try (BulkData data = new BulkData(table, BulkOption.defaults())) {
			assertEquals(Set.of(1, 2), data.getColumnOrdinals());
			assertEquals("name", data.getColumnName(1));
			assertEquals(Types.NVARCHAR, data.getColumnType(1));
			assertEquals(100, data.getPrecision(1));
			assertEquals("amount", data.getColumnName(2));
			assertEquals(2, data.getScale(2));
			assertTrue(data.next());
			assertArrayEquals(new Object[] { "alpha", new BigDecimal("12.34") }, data.getRowData());
			assertFalse(data.next());
			assertEquals(1, data.getRowCount());
		}
	}

	@Test
	void sendsDecimalWithoutPrecisionWithAValidPrecisionAndScale() throws Exception {
		final Table table = new Table("t");
		table.getColumns().add(new Column("amount").setDataType(DataType.NUMERIC));
		try (BulkData data = new BulkData(table, BulkOption.defaults())) {
			// Bulk copy rejects precision 0 and rounds to the scale it is given.
			assertEquals(38, data.getPrecision(1));
			assertEquals(19, data.getScale(1));
		}
	}

	@Test
	void sendsBooleanAsBit() throws Exception {
		final Table table = new Table("t");
		table.getColumns().add(new Column("a").setDataType(DataType.BOOLEAN));
		try (BulkData data = new BulkData(table, BulkOption.defaults())) {
			assertEquals(Types.BIT, data.getColumnType(1));
		}
	}

	@Test
	void sendsFloatAsDouble() throws Exception {
		final Table table = new Table("t");
		table.getColumns().add(new Column("a").setDataType(DataType.FLOAT).setLength(53));
		try (BulkData data = new BulkData(table, BulkOption.defaults())) {
			assertEquals(Types.DOUBLE, data.getColumnType(1));
		}
	}

	@Test
	void sendsUuidAsText() throws Exception {
		final Table table = new Table("t");
		table.getColumns().add(new Column("a").setDataType(DataType.UUID));
		final var id = java.util.UUID.randomUUID();
		final var row = table.newRow();
		row.put("a", id);
		table.getRows().add(row);
		try (BulkData data = new BulkData(table, BulkOption.defaults())) {
			assertEquals(Types.CHAR, data.getColumnType(1));
			assertEquals(36, data.getPrecision(1));
			assertTrue(data.next());
			assertArrayEquals(new Object[] { id.toString() }, data.getRowData());
		}
	}

	@Test
	void sendsDateAsIsoText() throws Exception {
		final Table table = new Table("t");
		table.getColumns().add(new Column("a").setDataType(DataType.DATE));
		final var row = table.newRow();
		row.put("a", java.time.LocalDate.of(2026, 3, 8));
		table.getRows().add(row);
		try (BulkData data = new BulkData(table, BulkOption.defaults())) {
			assertTrue(data.next());
			assertArrayEquals(new Object[] { "2026-03-08" }, data.getRowData());
		}
	}

	@Test
	void sendsTimeAsTextWithSecondsAndFraction() throws Exception {
		final Table table = new Table("t");
		table.getColumns().add(new Column("a").setDataType(DataType.TIME).setLength(7));
		for (final String text : new String[] { "03:04:00", "03:04:05.1234567" }) {
			final var row = table.newRow();
			row.put("a", java.time.LocalTime.parse(text));
			table.getRows().add(row);
		}
		try (BulkData data = new BulkData(table, BulkOption.defaults())) {
			assertTrue(data.next());
			assertArrayEquals(new Object[] { "03:04:00.000000000" }, data.getRowData());
			assertTrue(data.next());
			assertArrayEquals(new Object[] { "03:04:05.123456700" }, data.getRowData());
		}
	}

	/** The driver sends temporal values as text whose length is the precision. */
	@Test
	void sendsTemporalValuesInATextThatFits() throws Exception {
		final Table table = new Table("t");
		table.getColumns().add(new Column("a").setDataType(DataType.TIMESTAMP).setLength(6).setScale(3));
		table.getColumns().add(new Column("b").setDataType(DataType.DATETIME));
		table.getColumns().add(new Column("c").setDataType(DataType.TIMESTAMP_WITH_TIMEZONE));
		final var row = table.newRow();
		row.put("a", java.sql.Timestamp.valueOf("2026-01-02 03:04:59.9996"));
		row.put("b", java.sql.Timestamp.valueOf("2026-01-02 03:04:59.987"));
		row.put("c", java.time.OffsetDateTime.parse("2026-01-02T03:04:59+02:00"));
		table.getRows().add(row);
		try (BulkData data = new BulkData(table, BulkOption.defaults())) {
			assertEquals(50, data.getPrecision(1));
			assertEquals(microsoft.sql.Types.DATETIMEOFFSET, data.getColumnType(3));
			assertTrue(data.next());
			assertArrayEquals(
					new Object[] { "2026-01-02 03:05:00", "2026-01-02 03:04:59.987",
							microsoft.sql.DateTimeOffset
									.valueOf(java.time.OffsetDateTime.parse("2026-01-02T03:04:59+02:00")) },
					data.getRowData());
		}
	}

	@Test
	void includesIdentityWhenRequested() throws Exception {
		final Table table = createTable();
		try (BulkData data = new BulkData(table, BulkOption.builder().keepIdentity(true).build())) {
			assertEquals(Set.of(1, 2, 3), data.getColumnOrdinals());
			assertEquals("id", data.getColumnName(1));
			assertTrue(data.next());
			assertArrayEquals(new Object[] { 10, "alpha", new BigDecimal("12.34") }, data.getRowData());
		}
	}

	@Test
	void mapsAllCommonOptions() throws Exception {
		final var source = BulkOption.builder().batchSize(500).bulkCopyTimeout(42).checkConstraints(true)
				.fireTriggers(true).keepIdentity(true).keepNulls(true).tableLock(true).useTransaction(true)
				.allowEncryptedValueModifications(true).build();
		final var target = BulkData.toSqlServerOptions(source);
		assertEquals(500, target.getBatchSize());
		assertEquals(42, target.getBulkCopyTimeout());
		assertTrue(target.isCheckConstraints());
		assertTrue(target.isFireTriggers());
		assertTrue(target.isKeepIdentity());
		assertTrue(target.isKeepNulls());
		assertTrue(target.isTableLock());
		assertTrue(target.isUseInternalTransaction());
		assertTrue(target.isAllowEncryptedValueModifications());
	}

	@Test
	void resolvesSqlServerProviderAndRejectsBadAccessOrder() throws Exception {
		assertTrue(BulkInsertResolver.resolve(DialectHolder.defaultDialect2022) instanceof SqlServerBulkInsertExecutor);
		try (BulkData data = new BulkData(createTable(), BulkOption.defaults())) {
			assertThrows(java.sql.SQLException.class, data::getRowData);
			assertThrows(IllegalArgumentException.class, () -> data.getColumnName(0));
		}
	}

	private Table createTable() {
		final Table table = new Table("target");
		table.setDialect(DialectHolder.defaultDialect2022);
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setIdentity(true));
		table.getColumns().add(new Column("name").setDataType(DataType.NVARCHAR).setLength(100));
		table.getColumns().add(new Column("amount").setDataType(DataType.DECIMAL).setLength(10).setScale(2));
		table.getColumns().add(new Column("computed").setDataType(DataType.INT).setFormula("[id] + 1"));
		table.getRows().add(row -> {
			row.put("id", 10);
			row.put("name", "alpha");
			row.put("amount", 12.34);
			row.put("computed", 11);
		});
		return table;
	}
}
