/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.util;

import java.math.BigDecimal;
import java.sql.JDBCType;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.sqlapp.data.converter.IntervalColumnConverter;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.datatype.DefaultJdbcTypeHandler;
import dev.sqlapp.data.interval.IntervalValue;
import dev.sqlapp.data.schemas.Column;

/**
 * Sends values as text and converts them on the server. BigQuery does not
 * coerce a {@code STRING} parameter to these types, and the JDBC driver binds
 * every {@link BigDecimal} as {@code NUMERIC}, which cannot hold all
 * {@code BIGNUMERIC} values.
 */
public final class BigQueryTextTypeHandler extends DefaultJdbcTypeHandler {

	private static final IntervalColumnConverter INTERVAL_CONVERTER = new IntervalColumnConverter(DataType.INTERVAL);

	/** {@code [-]Y-M [-]D [-]H:M:S[.F]}; each part has its own sign. */
	private static final Pattern INTERVAL_TEXT = Pattern
			.compile("([+-]?)(\\d+)-(\\d+) ([+-]?\\d+) ([+-]?)(\\d+):(\\d+):(\\d+)(?:\\.(\\d{1,9}))?");

	private final DataType dataType;

	public BigQueryTextTypeHandler(final DataType dataType) {
		super(dataType);
		this.dataType = dataType;
	}

	@Override
	public String writeExpression(final String expression, final Column column) {
		return switch (dataType) {
		case DECIMAL -> "CAST(" + expression + " AS BIGNUMERIC)";
		case INTERVAL -> "CAST(" + expression + " AS INTERVAL)";
		case JSON -> "PARSE_JSON(" + expression + ")";
		case GEOGRAPHY -> "ST_GEOGFROMTEXT(" + expression + ")";
		default -> expression;
		};
	}

	@Override
	public Object getObject(final ResultSet rs, final int columnIndex) throws SQLException {
		return dataType == DataType.INTERVAL ? parseInterval(rs.getObject(columnIndex))
				: super.getObject(rs, columnIndex);
	}

	@Override
	public Object getObject(final ResultSet rs, final String columnLabel) throws SQLException {
		return dataType == DataType.INTERVAL ? parseInterval(rs.getObject(columnLabel))
				: super.getObject(rs, columnLabel);
	}

	@Override
	public void setObject(final PreparedStatement stmt, final int parameterIndex, final Object value)
			throws SQLException {
		if (value == null) {
			stmt.setNull(parameterIndex, JDBCType.VARCHAR.getVendorTypeNumber());
		} else {
			stmt.setString(parameterIndex, encode(value));
		}
	}

	/** Text that {@link #writeExpression} converts back to the column type. */
	public String encode(final Object value) {
		return switch (dataType) {
		case DECIMAL -> value instanceof BigDecimal decimal ? decimal.toPlainString() : value.toString().trim();
		case INTERVAL -> formatInterval(parseInterval(value));
		// The text form of a geography may carry an EWKT prefix, which GoogleSQL rejects.
		case GEOGRAPHY -> value.toString().replaceFirst("(?i)^SRID=\\d+;", "");
		default -> value.toString();
		};
	}

	private static IntervalValue parseInterval(final Object value) {
		final Matcher matcher = value instanceof String text ? INTERVAL_TEXT.matcher(text.trim()) : null;
		if (matcher == null || !matcher.matches()) {
			return INTERVAL_CONVERTER.convertObject(value);
		}
		final long months = Math.addExact(Math.multiplyExact(Long.parseLong(matcher.group(2)), 12),
				Long.parseLong(matcher.group(3)));
		final String fraction = matcher.group(9) == null ? "" : matcher.group(9);
		final Duration time = Duration.ofHours(Long.parseLong(matcher.group(6)))
				.plusMinutes(Long.parseLong(matcher.group(7))).plusSeconds(Long.parseLong(matcher.group(8)))
				.plusNanos(Long.parseLong((fraction + "000000000").substring(0, 9)));
		return new IntervalValue("-".equals(matcher.group(1)) ? -months : months, Long.parseLong(matcher.group(4)),
				"-".equals(matcher.group(5)) ? time.negated() : time);
	}

	/** Canonical GoogleSQL form {@code [-]Y-M [-]D [-]H:M:S[.F]}. */
	private static String formatInterval(final IntervalValue value) {
		final long months = value.months();
		final Duration time = value.timePart();
		final Duration absolute = time.abs();
		final StringBuilder text = new StringBuilder();
		text.append(months < 0 ? "-" : "").append(Math.abs(months) / 12).append('-').append(Math.abs(months) % 12)
				.append(' ').append(value.days()).append(' ').append(time.isNegative() ? "-" : "")
				.append(absolute.toHours()).append(':').append(absolute.toMinutesPart()).append(':')
				.append(absolute.toSecondsPart());
		if (absolute.toNanosPart() != 0) {
			text.append('.').append(String.format("%09d", absolute.toNanosPart()).replaceFirst("0+$", ""));
		}
		return text.toString();
	}
}
