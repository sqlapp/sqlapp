package dev.sqlapp.data.db.dialect.h2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.DriverManager;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Column;

/** Date and time literals of generated SQL, executed by H2. */
class H2TemporalLiteralTest {

	@Test
	void literalsKeepTheWholeValue() throws Exception {
		final OffsetDateTime offset = OffsetDateTime.parse("2026-01-02T03:04:05.123456-05:30");
		final LocalDateTime dateTime = offset.toLocalDateTime();
		insert("DATE", DataType.DATE, LocalDate.of(2026, 1, 2));
		insert("TIME(6)", DataType.TIME, LocalTime.of(3, 4, 5, 123456000));
		insert("TIMESTAMP", DataType.DATETIME, dateTime);
		insert("TIMESTAMP(0)", DataType.SMALLDATETIME, dateTime.withNano(0));
		insert("TIMESTAMP", DataType.TIMESTAMP, dateTime);
		insert("TIMESTAMP WITH TIME ZONE", DataType.TIMESTAMP_WITH_TIMEZONE, offset);
		insert("TIME(6) WITH TIME ZONE", DataType.TIME_WITH_TIMEZONE, offset.toOffsetTime());
	}

	private static void insert(final String type, final DataType dataType, final Object value) throws Exception {
		try (var connection = DriverManager.getConnection("jdbc:h2:mem:"); var statement = connection.createStatement()) {
			final String literal = DialectResolver.getInstance().getDialect(connection)
					.getSqlValueDefinition(new Column("c").setDataType(dataType), value);
			statement.execute("CREATE TABLE t (c " + type + ")");
			statement.execute("INSERT INTO t VALUES (" + literal + ")");
			try (var rows = statement.executeQuery("SELECT c FROM t WHERE c = " + literal)) {
				assertTrue(rows.next(), literal);
				assertEquals(value, rows.getObject(1, value.getClass()), literal);
			}
		}
	}
}
