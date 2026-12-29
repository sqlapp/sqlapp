/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss;

import java.sql.ResultSet;
import java.sql.SQLDataException;
import java.sql.SQLException;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.datatype.DefaultJdbcTypeHandler;

/**
 * Reads the binary types of an openGauss {@code B} database:
 * {@code binary}, {@code varbinary} and the {@code blob} types. The server
 * writes them as {@code \x} and hexadecimal digits, as it writes
 * {@code bytea}, but the PostgreSQL JDBC driver decodes only {@code bytea}
 * and returns the bytes of that text for the others, so the text is decoded
 * here.
 */
final class DolphinBinaryJdbcTypeHandler extends DefaultJdbcTypeHandler {
	private static final long serialVersionUID = 1L;

	DolphinBinaryJdbcTypeHandler(final DataType type) {
		super(type);
	}

	@Override
	public Object getObject(final ResultSet rows, final int index) throws SQLException {
		return resolveResultSetConverter().convertObject(decode(rows.getString(index)));
	}

	@Override
	public Object getObject(final ResultSet rows, final String label) throws SQLException {
		return resolveResultSetConverter().convertObject(decode(rows.getString(label)));
	}

	/**
	 * @param text {@code \x} and hexadecimal digits, or null
	 * @return the bytes, or null for SQL NULL
	 * @throws SQLDataException for other text
	 */
	static byte[] decode(final String text) throws SQLDataException {
		if (text == null) {
			return null;
		}
		if (!text.startsWith("\\x") || text.length() % 2 != 0) {
			throw new SQLDataException("Not hexadecimal binary text: " + abbreviate(text), "22018");
		}
		final byte[] bytes = new byte[(text.length() - 2) / 2];
		for (int i = 0; i < bytes.length; i++) {
			final int high = Character.digit(text.charAt(2 + 2 * i), 16);
			final int low = Character.digit(text.charAt(3 + 2 * i), 16);
			if (high < 0 || low < 0) {
				throw new SQLDataException("Not hexadecimal binary text: " + abbreviate(text), "22018");
			}
			bytes[i] = (byte) ((high << 4) | low);
		}
		return bytes;
	}

	private static String abbreviate(final String text) {
		return text.length() <= 40 ? text : text.substring(0, 40) + "...";
	}
}
