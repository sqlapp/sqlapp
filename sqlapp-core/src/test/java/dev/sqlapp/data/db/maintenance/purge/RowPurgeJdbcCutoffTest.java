/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.maintenance.purge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Proxy;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;

class RowPurgeJdbcCutoffTest {

	@Test
	void bindsTheCutoffAsAJdbcValue() throws Exception {
		List<Object> bound = new ArrayList<>();
		PreparedStatement statement = (PreparedStatement) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { PreparedStatement.class }, (proxy, method, args) -> {
					if (method.getName().startsWith("set")) {
						bound.add(args[1]);
					}
					return null;
				});
		RowPurgeStatement sql = new RowPurgeStatement("x < ? AND y = ? AND z < ?",
				List.of(RowPurgeStatement.Marker.JDBC_CUTOFF, "closed", RowPurgeStatement.Marker.LIMIT));
		RowPurgeMaintenance.bind(statement, sql,
				new RowPurgeCutoff(DataType.DATETIME, LocalDateTime.of(2020, 1, 1, 9, 30, 15)), 5);
		assertEquals(List.of(Timestamp.valueOf("2020-01-01 09:30:15"), "closed", 5), bound);
	}

	@Test
	void bindsTheInstantOfTheCutoffInThePolicyTimeZoneAsATimestamp() throws Exception {
		List<Object> bound = new ArrayList<>();
		PreparedStatement statement = (PreparedStatement) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { PreparedStatement.class }, (proxy, method, args) -> {
					if (method.getName().startsWith("set")) {
						bound.add(args[1]);
					}
					return null;
				});
		RowPurgeStatement sql = new RowPurgeStatement("x < ? AND y < ?",
				List.of(new RowPurgeStatement.TimestampCutoff(java.time.ZoneId.of("Asia/Tokyo")),
						new RowPurgeStatement.TimestampCutoff(ZoneOffset.UTC)));
		RowPurgeMaintenance.bind(statement, sql,
				new RowPurgeCutoff(DataType.TIMESTAMP, LocalDateTime.of(2020, 1, 1, 9, 0, 0, 250_000_000)), 5);
		assertEquals(java.time.Instant.parse("2020-01-01T00:00:00.25Z"), ((Timestamp) bound.get(0)).toInstant());
		assertEquals(java.time.Instant.parse("2020-01-01T09:00:00.25Z"), ((Timestamp) bound.get(1)).toInstant());
		assertEquals(java.time.Instant.parse("2019-12-31T15:00:00Z"),
				new RowPurgeStatement.TimestampCutoff(java.time.ZoneId.of("Asia/Tokyo"))
						.value(new RowPurgeCutoff(DataType.DATE, LocalDate.of(2020, 1, 1))).toInstant());
	}

	@Test
	void convertsDatesAndTimes() {
		assertEquals(Date.valueOf("2020-01-01"), RowPurgeMaintenance.jdbcValue(LocalDate.of(2020, 1, 1)));
		assertEquals(Timestamp.valueOf("2020-01-01 00:00:00.25"),
				RowPurgeMaintenance.jdbcValue(LocalDateTime.of(2020, 1, 1, 0, 0, 0, 250_000_000)));
		assertEquals(Time.valueOf("09:30:00"), RowPurgeMaintenance.jdbcValue(LocalTime.of(9, 30)));
		Object other = Integer.valueOf(3);
		assertSame(other, RowPurgeMaintenance.jdbcValue(other));
		assertEquals(null, RowPurgeMaintenance.jdbcValue(null));
	}

	@Test
	void refusesAValueWithAnOffset() {
		assertThrows(IllegalArgumentException.class, () -> RowPurgeMaintenance
				.jdbcValue(OffsetDateTime.of(2020, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC)));
	}
}
