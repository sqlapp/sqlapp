package dev.sqlapp.data.db.dialect.hsql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.TimeZone;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.jdbc.sql.JdbcParameterBinder;

/** DATE values round-trip as LocalDate regardless of the JVM time zone. */
class HsqlDateRoundTripTest {

	@Test
	void roundTripsAcrossTimeZones() throws SQLException {
		final TimeZone original = TimeZone.getDefault();
		try {
			for (final String zone : new String[] { "UTC", "Asia/Tokyo", "America/New_York" }) {
				TimeZone.setDefault(TimeZone.getTimeZone(zone));
				try (var connection = DriverManager
						.getConnection("jdbc:hsqldb:mem:date_round_trip_" + zone.replace('/', '_'), "sa", "");
						var statement = connection.createStatement()) {
					final var dialect = DialectResolver.getInstance().getDialect(connection);
					final var handler = dialect.getDbDataTypes().getDbType(DataType.DATE).getJdbcTypeHandler();
					statement.execute("CREATE TABLE date_values (id INT, v DATE)");
					final LocalDate[] values = { LocalDate.of(1970, 1, 1), LocalDate.of(2024, 2, 29),
							LocalDate.of(2026, 3, 8), null };
					for (int i = 0; i < values.length; i++) {
						try (var insert = connection.prepareStatement("INSERT INTO date_values VALUES (?, ?)")) {
							insert.setInt(1, i);
							JdbcParameterBinder.bind(insert, dialect, DataType.DATE, 2, values[i]);
							insert.executeUpdate();
						}
					}
					try (var rows = statement.executeQuery("SELECT id, v FROM date_values ORDER BY id")) {
						for (int i = 0; i < values.length; i++) {
							rows.next();
							if (values[i] == null) {
								assertNull(handler.getObject(rows, 2), zone);
							} else {
								assertEquals(values[i], rows.getObject(2, LocalDate.class), zone);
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
