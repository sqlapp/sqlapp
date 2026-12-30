/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.converter;

import static dev.sqlapp.util.CommonUtils.cast;
import static dev.sqlapp.util.FileUtils.read;

import java.io.Reader;
import java.sql.Clob;
import java.sql.SQLException;
import java.sql.SQLXML;

import dev.sqlapp.util.JsonConverter;

/**
 * Json文字列へのコンバーター
 * 
 * @author SATOH
 *
 */
public class JsonStringConverter extends AbstractConverter<String> {


	private JsonConverter jsonConverter = new JsonConverter();

	public JsonStringConverter() {
	}

	@Override
	public String convertObject(final Object value) {
		if (isSupplier(value)) {
			return convertObject(getSupplierValue(value));
		} else if (value == null) {
			return getDefaultValue();
		} else if (value instanceof String) {
			return (String) value;
		} else if (value instanceof Reader) {
			return readReader(cast(value));
		} else if (value instanceof Clob) {
			final Clob lob = (Clob) value;
			try {
				final long length = lob.length();
				if (length > Integer.MAX_VALUE) {
					throw new ConverterException("Clob is too large for String: " + length + " characters");
				}
				return lob.getSubString(1, (int) length);
			} catch (final SQLException e) {
				throw new ConverterException(e.getMessage(), e);
			}
		} else if (value instanceof SQLXML) {
			final SQLXML sqlxml = (SQLXML) value;
			try {
				try {
					return sqlxml.getString();
				} catch (final SQLException e) {
					throw new ConverterException(e.getMessage(), e);
				}
			} finally {
				try {
					sqlxml.free();
				} catch (final SQLException e) {
				}
			}
		}
		return toJsonString(value);
	}

	private static String readReader(final Reader source) {
		try (Reader reader = source) {
			final java.io.StringWriter writer = new java.io.StringWriter();
			reader.transferTo(writer);
			return writer.toString();
		} catch (final java.io.IOException e) {
			throw new ConverterException(e.getMessage(), e);
		}
	}

	private String toJsonString(Object obj) {
		return jsonConverter.toJsonString(obj);
	}

	@Override
	public String format(final String value) {
		return value;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see java.lang.Object#equals(java.lang.Object)
	 */
	@Override
	public boolean equals(final Object obj) {
		if (obj == this) {
			return true;
		}
		if (!super.equals(obj)) {
			return false;
		}
		if (!(obj instanceof JsonStringConverter)) {
			return false;
		}
		return true;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.converter.Converter#copy(java.lang.Object)
	 */
	@Override
	public String copy(final Object obj) {
		if (obj == null) {
			return null;
		}
		return convertObject(obj);
	}
}