/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.util;

import java.sql.JDBCType;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.datatype.DefaultJdbcTypeHandler;

/**
 * Binds {@code DATETIME} (a civil time) and {@code TIMESTAMP} (an instant) as
 * the parameter type that BigQuery requires for each. The JDBC driver derives
 * the parameter type from the Java class and BigQuery does not convert between
 * the two.
 */
public final class BigQueryDateTimeTypeHandler extends DefaultJdbcTypeHandler {

	private final boolean instant;

	public BigQueryDateTimeTypeHandler(final DataType dataType) {
		super(dataType);
		this.instant = dataType == DataType.TIMESTAMP;
	}

	@Override
	public void setObject(final PreparedStatement stmt, final int parameterIndex, final Object value)
			throws SQLException {
		if (value == null) {
			// JDBC has one type for both; a null TIMESTAMP is rejected for a DATETIME column,
			// a null STRING is accepted for both.
			stmt.setNull(parameterIndex, JDBCType.VARCHAR.getVendorTypeNumber());
		} else if (instant) {
			stmt.setTimestamp(parameterIndex, Timestamp.from(toInstant(value)));
		} else {
			stmt.setObject(parameterIndex, toLocalDateTime(value));
		}
	}

	/** A value without a zone is a time in the default zone of the JVM, as on read. */
	public Instant toInstant(final Object value) {
		if (value instanceof Instant v) {
			return v;
		}
		if (value instanceof Timestamp v) {
			return v.toInstant();
		}
		if (value instanceof OffsetDateTime v) {
			return v.toInstant();
		}
		if (value instanceof ZonedDateTime v) {
			return v.toInstant();
		}
		return toLocalDateTime(value).atZone(ZoneId.systemDefault()).toInstant();
	}

	public LocalDateTime toLocalDateTime(final Object value) {
		return value instanceof LocalDateTime v ? v
				: (LocalDateTime) resolveStatementConverter().convertObject(value);
	}
}
