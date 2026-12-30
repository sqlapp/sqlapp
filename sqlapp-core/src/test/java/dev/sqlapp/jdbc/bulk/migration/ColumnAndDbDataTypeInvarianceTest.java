/**
 * Copyright (C) 2007-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.bulk.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.util.Base64;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import dev.sqlapp.config.SqlappConfig;
import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.Table;

class ColumnAndDbDataTypeInvarianceTest {

	@AfterEach
	void tearDown() {
		SqlappConfig.resetDefault();
	}

	@Test
	void sqlLiteralResumeTokenHashAndBinaryDisplayStayInvariantUnderIsoConfig() {
		final Dialect dialect = DialectResolver.getInstance().getDialect("standard", 1, 0);
		final Table table = new Table("events");
		final Column tsColumn = new Column("created_at").setDataType(DataType.TIMESTAMP);
		final Column binColumn = new Column("payload_bin").setDataType(DataType.BINARY);
		final Column blobColumn = new Column("payload_blob").setDataType(DataType.BLOB);
		table.getColumns().add(tsColumn);
		table.getColumns().add(binColumn);
		table.getColumns().add(blobColumn);
		table.setDialect(dialect);

		final Timestamp ts = Timestamp.valueOf("2026-12-29 10:15:30");
		final byte[] bytes = "ABC".getBytes(StandardCharsets.UTF_8);
		final Row row = table.newRow();
		row.put(tsColumn, ts);
		row.put(binColumn, bytes);
		row.put(blobColumn, bytes);

		final DefaultBulkMigrationKeysetCodec codec = new DefaultBulkMigrationKeysetCodec();

		final String baselineLiteral = dialect.getSqlValueDefinition(tsColumn, ts);
		final String baselineToken = codec.encode(List.of(tsColumn), row);
		final String baselineHash = BulkMigrationHash.rows(List.of(row), List.of(tsColumn, binColumn));
		final String baselineCsvBinary = binColumn.getFormatter().format(bytes);
		final String baselineDisplayBin = dialect.getValueForDisplay(binColumn, bytes);
		final String baselineDisplayBlob = dialect.getValueForDisplay(blobColumn, bytes);

		assertEquals(Base64.getEncoder().encodeToString(bytes), baselineCsvBinary);
		assertEquals("414243", baselineDisplayBin);
		assertEquals("414243", baselineDisplayBlob);

		SqlappConfig.setDefault(SqlappConfig.builder().converters(Converters::toIsoDateFormat).build());

		assertEquals(baselineLiteral, dialect.getSqlValueDefinition(tsColumn, ts));
		assertEquals(baselineToken, codec.encode(List.of(tsColumn), row));
		assertEquals(baselineHash, BulkMigrationHash.rows(List.of(row), List.of(tsColumn, binColumn)));
		assertEquals(baselineCsvBinary, binColumn.getFormatter().format(bytes));
		assertEquals(baselineDisplayBin, dialect.getValueForDisplay(binColumn, bytes));
		assertEquals(baselineDisplayBlob, dialect.getValueForDisplay(blobColumn, bytes));
		assertEquals(SqlappConfig.getDefault().getConverters().convertString(ts.toLocalDateTime()),
				dialect.getValueForDisplay(tsColumn, ts));
	}

	@Test
	@SuppressWarnings("unchecked")
	void columnFallbackResolutionIsIndependentOfPriorRowPutOrClone() {
		final Dialect dialect = DialectResolver.getInstance().getDialect("standard", 1, 0);
		final Table table = new Table("events");
		final Column freshColumn = new Column("ts1").setDataType(DataType.TIMESTAMP);
		final Column populatedColumn = new Column("ts2").setDataType(DataType.TIMESTAMP);
		table.getColumns().add(freshColumn);
		table.getColumns().add(populatedColumn);
		table.setDialect(dialect);

		final java.time.LocalDateTime ts = java.time.LocalDateTime.of(2026, 12, 29, 10, 15, 30);

		// Trigger Row.put, getConverter(), and getFormatter() before configuring SqlappConfig
		final Row row = table.newRow();
		row.put(populatedColumn, ts);
		populatedColumn.getConverter();
		populatedColumn.getFormatter();

		final Column clonedPopulated = populatedColumn.clone();
		clonedPopulated.setDialect(dialect);

		final Converters iso = new Converters().toIsoDateFormat().freeze();
		final String expectedIso = iso.convertString(ts);

		assertEquals(expectedIso, freshColumn.getFormatter(iso).format(ts));
		assertEquals(expectedIso, populatedColumn.getFormatter(iso).format(ts));
		assertEquals(expectedIso, clonedPopulated.getFormatter(iso).format(ts));
		assertEquals(freshColumn.getConverter(iso), populatedColumn.getConverter(iso));
		assertEquals(freshColumn.getConverter(iso), clonedPopulated.getConverter(iso));

		// Explicit formatter/converter on a column IS preserved across clone and overrides fallback
		final Column explicit = new Column("ts3").setDataType(DataType.TIMESTAMP);
		explicit.setFormatter(v -> "CUSTOM:" + v);
		final Column clonedExplicit = explicit.clone();
		assertEquals("CUSTOM:" + ts, explicit.getFormatter(iso).format(ts));
		assertEquals("CUSTOM:" + ts, clonedExplicit.getFormatter(iso).format(ts));
	}

	@Test
	@SuppressWarnings("unchecked")
	void arrayColumnsDisplayAndFormatWithoutException() {
		final Dialect dialect = DialectResolver.getInstance().getDialect("standard", 1, 0);
		final Table table = new Table("arrays");
		final Column textArray = new Column("tags").setDataType(DataType.VARCHAR).setArrayDimension(1);
		final Column intArray = new Column("nums").setDataType(DataType.INT).setArrayDimension(1);
		table.getColumns().add(textArray);
		table.getColumns().add(intArray);
		table.setDialect(dialect);

		final String[] strings = new String[] { "a", "b" };
		final Integer[] ints = new Integer[] { 1, 2 };

		assertEquals("[a, b]", dialect.getValueForDisplay(textArray, strings));
		assertEquals("[1, 2]", dialect.getValueForDisplay(intArray, ints));
		assertEquals("[a, b]", textArray.getFormatter().format(strings));
		assertEquals("[1, 2]", intArray.getFormatter().format(ints));
	}
}
