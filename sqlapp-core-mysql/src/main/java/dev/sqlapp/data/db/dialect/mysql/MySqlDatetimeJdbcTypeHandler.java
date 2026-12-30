package dev.sqlapp.data.db.dialect.mysql;

import java.sql.JDBCType;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.Locale;

import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.db.datatype.JavaTimeJdbcTypeHandler;

/**
 * Binds DATETIME as text so wall-clock fields are not shifted by the JVM or
 * session time zone, and reads LocalDateTime directly.
 */
final class MySqlDatetimeJdbcTypeHandler extends JavaTimeJdbcTypeHandler<LocalDateTime> {
	private static final DateTimeFormatter TEXT = new DateTimeFormatterBuilder().appendPattern("uuuu-MM-dd HH:mm:ss")
			.appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true).toFormatter(Locale.ROOT);

	MySqlDatetimeJdbcTypeHandler() {
		super(JDBCType.TIMESTAMP, LocalDateTime.class, Converters.standard().getConverter(LocalDateTime.class));
	}

	@Override
	public void setObject(final PreparedStatement statement, final int index, final Object value) throws SQLException {
		final LocalDateTime dateTime = value == null ? null : getConverter().convertObject(value);
		if (dateTime == null) {
			super.setObject(statement, index, null);
		} else {
			// DATETIME stores wall-clock fields. A JDBC TIMESTAMP bind can shift them.
			statement.setString(index, TEXT.format(dateTime));
		}
	}
}
