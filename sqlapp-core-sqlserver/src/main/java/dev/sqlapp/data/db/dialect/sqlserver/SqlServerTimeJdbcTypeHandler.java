/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver;

import java.sql.JDBCType;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.db.datatype.JavaTimeJdbcTypeHandler;

/**
 * Binds TIME as text. With its default sendTimeAsDatetime=true the driver sends
 * a time as DATETIME, which rounds it to 1/300 second.
 */
final class SqlServerTimeJdbcTypeHandler extends JavaTimeJdbcTypeHandler<LocalTime> {
	private static final DateTimeFormatter TEXT = DateTimeFormatter.ofPattern("HH:mm:ss.SSSSSSS", Locale.ROOT);
	private static final long UNIT = 100L;
	private static final long LAST = LocalTime.MAX.toNanoOfDay() / UNIT * UNIT;

	SqlServerTimeJdbcTypeHandler() {
		super(JDBCType.TIME, LocalTime.class, Converters.standard().getConverter(LocalTime.class));
	}

	@Override
	public void setObject(final PreparedStatement statement, final int index, final Object value) throws SQLException {
		final LocalTime time = value == null ? null : getConverter().convertObject(value);
		if (time == null) {
			super.setObject(statement, index, null);
		} else {
			// TIME holds at most seven digits, and the server refuses text with more.
			final long rounded = (time.toNanoOfDay() + UNIT / 2) / UNIT * UNIT;
			statement.setString(index, TEXT.format(LocalTime.ofNanoOfDay(Math.min(rounded, LAST))));
		}
	}
}
