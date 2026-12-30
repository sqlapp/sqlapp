package dev.sqlapp.data.db.dialect.hsql;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.LocalTime;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.jdbc.sql.JdbcParameterBinder;

/** TIME values keep fractional seconds when they are written and read. */
class HsqlTimeRoundTripTest {

	@Test
	void keepsMicroseconds() throws SQLException {
		final LocalTime value = LocalTime.of(12, 34, 56, 123_456_000);
		try (var connection = DriverManager.getConnection("jdbc:hsqldb:mem:time_round_trip", "sa", "");
				var statement = connection.createStatement()) {
			final var dialect = DialectResolver.getInstance().getDialect(connection);
			statement.execute("CREATE TABLE time_values (v TIME(6))");
			try (var insert = connection.prepareStatement("INSERT INTO time_values VALUES (?)")) {
				JdbcParameterBinder.bind(insert, dialect, DataType.TIME, 1, value);
				insert.executeUpdate();
			}
			try (var rows = statement.executeQuery("SELECT v FROM time_values")) {
				rows.next();
				assertEquals(value, rows.getObject(1, LocalTime.class));
				assertEquals(value, dialect.getDbDataTypes().getDbType(DataType.TIME).getJdbcTypeHandler()
						.getObject(rows, 1));
			}
		}
	}
}
