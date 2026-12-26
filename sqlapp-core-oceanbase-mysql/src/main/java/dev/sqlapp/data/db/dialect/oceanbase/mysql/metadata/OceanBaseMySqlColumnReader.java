/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.metadata;

import java.sql.Connection;
import java.sql.SQLException;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.metadata.MySqlColumn800Reader;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.util.CommonUtils;

/**
 * OceanBase MySQL-mode column reader.
 * <p>
 * Restores the fractional-second precision of {@code CURRENT_TIMESTAMP}
 * defaults: OceanBase 4.x reports {@code COLUMN_DEFAULT} as
 * {@code CURRENT_TIMESTAMP} for {@code DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6)},
 * while MySQL reports {@code CURRENT_TIMESTAMP(6)}; the precision-less default
 * would be rejected when the column is recreated. {@code ON UPDATE} in
 * {@code EXTRA} already carries the precision.
 * <p>
 * Also clears {@code defaultValue} on generated columns: OceanBase reports the
 * generation expression in {@code COLUMN_DEFAULT} as well as
 * {@code GENERATION_EXPRESSION}, whereas MySQL reports {@code NULL} in
 * {@code COLUMN_DEFAULT}; keeping both would fail DDL generation.
 */
public class OceanBaseMySqlColumnReader extends MySqlColumn800Reader {
	/**
	 * Creates the reader.
	 *
	 * @param dialect OceanBase MySQL-mode dialect
	 */
	protected OceanBaseMySqlColumnReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected Column createColumn(final Connection connection, final ExResultSet rs) throws SQLException {
		final Column column = super.createColumn(connection, rs);
		if (!CommonUtils.isEmpty(column.getFormula())) {
			column.setDefaultValue(null);
		}
		return column;
	}

	@Override
	protected void setDefaultValue(final Connection connection, final ExResultSet rs, final Column column,
			final String def) {
		String value = def;
		if (def != null && "CURRENT_TIMESTAMP".equalsIgnoreCase(def.trim()) && column.getDataType() != null
				&& column.getDataType().isDateTime()) {
			final Integer precision;
			try {
				precision = getInteger(rs, "DATETIME_PRECISION");
			} catch (final SQLException e) {
				throw new IllegalStateException("Cannot read DATETIME_PRECISION of " + column.getName(), e);
			}
			if (precision != null && precision > 0) {
				value = def.trim() + "(" + precision + ")";
			}
		}
		super.setDefaultValue(connection, rs, column, value);
	}
}
