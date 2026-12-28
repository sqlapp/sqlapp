/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss;

import java.sql.ResultSet;
import java.sql.SQLDataException;
import java.sql.SQLException;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.datatype.DefaultJdbcTypeHandler;

/**
 * Reads {@code boolean} values in an openGauss {@code B} database. dolphin
 * writes them as {@code 1} and {@code 0}, which the PostgreSQL JDBC driver
 * reads as {@code false} for a {@code bool} column, so the text is read
 * instead.
 */
final class DolphinBooleanJdbcTypeHandler extends DefaultJdbcTypeHandler {
	private static final long serialVersionUID = 1L;

	DolphinBooleanJdbcTypeHandler() {
		super(DataType.BOOLEAN);
	}

	@Override
	public Object getObject(final ResultSet rows, final int index) throws SQLException {
		return parse(rows.getString(index));
	}

	@Override
	public Object getObject(final ResultSet rows, final String label) throws SQLException {
		return parse(rows.getString(label));
	}

	/**
	 * @param text the text of a boolean value, or null
	 * @return the value, or null for SQL NULL
	 * @throws SQLDataException for text that is not a boolean value
	 */
	static Boolean parse(final String text) throws SQLDataException {
		if (text == null) {
			return null;
		}
		switch (text.trim().toLowerCase(java.util.Locale.ROOT)) {
		case "1", "t", "true", "y", "yes", "on":
			return Boolean.TRUE;
		case "0", "f", "false", "n", "no", "off":
			return Boolean.FALSE;
		default:
			throw new SQLDataException("Not a boolean value: " + text, "22018");
		}
	}
}
