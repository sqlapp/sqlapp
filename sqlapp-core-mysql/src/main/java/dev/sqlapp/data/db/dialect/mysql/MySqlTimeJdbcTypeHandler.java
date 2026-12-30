/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql;

import java.sql.JDBCType;
import java.sql.ResultSet;
import java.sql.SQLDataException;
import java.sql.SQLException;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;

import dev.sqlapp.data.converter.Converter;
import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.db.datatype.JavaTimeJdbcTypeHandler;

/**
 * TIME also holds durations from -838:59:59 to 838:59:59. MariaDB Connector/J
 * returns another time of day for them, so the text is read and a value outside
 * one day is refused.
 */
final class MySqlTimeJdbcTypeHandler extends JavaTimeJdbcTypeHandler<LocalTime> {

	MySqlTimeJdbcTypeHandler() {
		super(JDBCType.TIME, LocalTime.class, converter());
	}

	private static Converter<LocalTime> converter() {
		return Converters.standard().getConverter(LocalTime.class);
	}

	@Override
	public Object getObject(final ResultSet rows, final int index) throws SQLException {
		return parse(rows.getString(index));
	}

	@Override
	public Object getObject(final ResultSet rows, final String label) throws SQLException {
		return parse(rows.getString(label));
	}

	private static LocalTime parse(final String text) throws SQLException {
		if (text == null) {
			return null;
		}
		try {
			return LocalTime.parse(text);
		} catch (final DateTimeParseException e) {
			throw new SQLDataException("TIME value is not a time of day (00:00:00 to 23:59:59.999999): " + text,
					"22007", e);
		}
	}
}
