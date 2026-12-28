/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.util.Base64;
import java.util.Set;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;

/**
 * Paired scalar codecs. No presentation conversion or entity getter
 * participates.
 */
final class ExportValues {
	private final Column column;
	private final ImportValues validator;

	ExportValues(final Column column) {
		requireSupported(column);
		this.column = column;
		this.validator = new ImportValues(column, null, false);
	}

	private static final Set<DataType> SUPPORTED = Set.of(DataType.VARCHAR, DataType.NVARCHAR, DataType.BOOLEAN,
			DataType.TINYINT, DataType.SMALLINT, DataType.INT, DataType.BIGINT, DataType.DECIMAL, DataType.NUMERIC,
			DataType.DATE, DataType.TIME, DataType.TIMESTAMP, DataType.TIME_WITH_TIMEZONE,
			DataType.TIMESTAMP_WITH_TIMEZONE, DataType.BINARY, DataType.VARBINARY);

	static void requireSupported(final Column column) {
		if (column.getDataType() == null || column.getArrayDimension() > 0
				|| !SUPPORTED.contains(column.getDataType())) {
			throw new IllegalArgumentException("CSV_V1 does not support column " + column.getName());
		}
	}

	String read(final ResultSet rs, final int index, final long row) throws SQLException {
		try {
			final String text = switch (column.getDataType()) {
			case VARCHAR, NVARCHAR -> characters(rs, index);
			case BINARY, VARBINARY -> binary(rs, index);
			case BOOLEAN -> {
				final Boolean value = rs.getObject(index, Boolean.class);
				yield value == null ? null : value.toString();
			}
			case TINYINT, SMALLINT, INT, BIGINT, DECIMAL, NUMERIC -> {
				final BigDecimal value = rs.getBigDecimal(index);
				if (value != null && (long) value.precision()
						+ Math.abs((long) value.scale()) > DelimitedReader.MAX_FIELD_LENGTH - 2) {
					throw new IllegalArgumentException();
				}
				yield value == null ? null : switch (column.getDataType()) {
				case TINYINT, SMALLINT, INT, BIGINT -> value.toBigIntegerExact().toString();
				default -> value.toPlainString();
				};
			}
			case DATE -> string(rs.getObject(index, LocalDate.class));
			case TIME -> {
				final LocalTime value = rs.getObject(index, LocalTime.class);
				if (value != null && value.getNano() != 0) {
					throw new IllegalArgumentException();
				}
				yield string(value);
			}
			case TIMESTAMP -> string(rs.getObject(index, LocalDateTime.class));
			case TIME_WITH_TIMEZONE -> string(rs.getObject(index, OffsetTime.class));
			case TIMESTAMP_WITH_TIMEZONE -> string(rs.getObject(index, OffsetDateTime.class));
			default -> throw new IllegalArgumentException();
			};
			checkField(text);
			// Apply the actual paired Import validator, including size, precision and
			// temporal representability.
			validator.validate(text);
			return text;
		} catch (final IOException | ImportValues.InvalidException | RuntimeException e) {
			// Do not retain a cause that might contain the cell's text.
			throw new SqlappJdbcException("CSV_V1 cannot represent row " + row + ", column " + column.getName());
		}
	}

	private static String string(final Object value) {
		return value == null ? null : value.toString();
	}

	static void checkField(final String value) {
		if (value == null) {
			return;
		}
		long size = value.length() + 2L;
		for (int i = 0; i < value.length(); i++) {
			if (value.charAt(i) == '"') {
				size++;
			}
		}
		if (size > DelimitedReader.MAX_FIELD_LENGTH) {
			throw new IllegalArgumentException("CSV field exceeds the paired parser limit");
		}
	}

	private static String characters(final ResultSet rs, final int index) throws SQLException, IOException {
		try (var reader = rs.getCharacterStream(index)) {
			if (reader == null) {
				return null;
			}
			final StringBuilder text = new StringBuilder();
			final char[] buffer = new char[8192];
			for (int count; (count = reader.read(buffer)) != -1;) {
				if ((long) text.length() + count > DelimitedReader.MAX_FIELD_LENGTH - 2) {
					throw new IllegalArgumentException();
				}
				text.append(buffer, 0, count);
			}
			return text.toString();
		}
	}

	private static String binary(final ResultSet rs, final int index) throws SQLException, IOException {
		try (var input = rs.getBinaryStream(index)) {
			if (input == null) {
				return null;
			}
			final var bytes = new ByteArrayOutputStream();
			final byte[] buffer = new byte[8192];
			for (int count; (count = input.read(buffer)) != -1;) {
				if ((long) bytes.size() + count > (DelimitedReader.MAX_FIELD_LENGTH - 2L) / 4 * 3) {
					throw new IllegalArgumentException();
				}
				bytes.write(buffer, 0, count);
			}
			return Base64.getEncoder().encodeToString(bytes.toByteArray());
		}
	}
}
