package dev.sqlapp.data.db.dialect.hsql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.TimeZone;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.jdbc.sql.JdbcParameterBinder;

/** TIMESTAMP values round-trip as LocalDateTime without DST shift. */
class HsqlTimestampRoundTripTest {

	@Test
	void roundTripsAcrossTimeZonesIncludingDstGapAndNanoseconds() throws SQLException {
		final TimeZone original = TimeZone.getDefault();
		try {
			for (final String zone : new String[] { "UTC", "Asia/Tokyo", "America/New_York" }) {
				TimeZone.setDefault(TimeZone.getTimeZone(zone));
				try (var connection = DriverManager
						.getConnection("jdbc:hsqldb:mem:ts_round_trip_" + zone.replace('/', '_'), "sa", "");
						var statement = connection.createStatement()) {
					final var dialect = DialectResolver.getInstance().getDialect(connection);
					final var handler = dialect.getDbDataTypes().getDbType(DataType.TIMESTAMP).getJdbcTypeHandler();
					statement.execute("CREATE TABLE ts_values (id INT, v TIMESTAMP(9))");
					final LocalDateTime[] values = { LocalDateTime.of(2026, 1, 2, 3, 4, 0),
							LocalDateTime.of(2026, 3, 8, 2, 30, 0),
							LocalDateTime.of(2026, 3, 8, 2, 30, 56, 123_456_789), null };
					for (int i = 0; i < values.length; i++) {
						try (var insert = connection.prepareStatement("INSERT INTO ts_values VALUES (?, ?)")) {
							insert.setInt(1, i);
							JdbcParameterBinder.bind(insert, dialect, DataType.TIMESTAMP, 2, values[i]);
							insert.executeUpdate();
						}
					}
					try (var rows = statement.executeQuery("SELECT id, v FROM ts_values ORDER BY id")) {
						for (int i = 0; i < values.length; i++) {
							rows.next();
							if (values[i] == null) {
								assertNull(handler.getObject(rows, 2), zone);
							} else {
								assertEquals(values[i], rows.getObject(2, LocalDateTime.class), zone);
								assertEquals(values[i], handler.getObject(rows, 2), zone);
							}
						}
					}
				}
			}
		} finally {
			TimeZone.setDefault(original);
		}
	}
}
