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

import static dev.sqlapp.util.CommonUtils.last;

import java.sql.Connection;

/**
 * 複数のコンバータを合成するコンバータ
 * 
 * @author satoh
 *
 */
public class PipeConverter extends AbstractConverter<Object> {
	private Converter<?>[] converters = null;

	public PipeConverter(final Converter<?>... converters) {
		this.converters = converters == null ? new Converter<?>[0] : converters.clone();
	}

	@Override
	protected void freezeDelegates() {
		for (final Converter<?> converter : converters) {
			Converters.freezeConverter(converter);
		}
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.converter.Converter#convertObject(java.lang.Object)
	 */
	@Override
	public Object convertObject(final Object value) {
		Object ret = value;
		for (final Converter<?> converter : converters) {
			ret = converter.convertObject(ret);
		}
		return ret;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see
	 * dev.sqlapp.data.converter.AbstractConverter#convertObject(java.lang.Object,
	 * java.sql.Connection)
	 */
	@Override
	public Object convertObject(final Object value, final Connection conn) {
		Object ret = value;
		for (final Converter<?> converter : converters) {
			ret = converter.convertObject(ret, conn);
		}
		return ret;
	}

	@SuppressWarnings("unchecked")
	@Override
	public String format(final Object value) {
		final Converter<?> converter = last(converters);
		if (converter == null) {
			return value == null ? null : value.toString();
		}
		return ((Converter<Object>) converter).format(value);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.converter.Converter#copy(java.lang.Object)
	 */
	@Override
	public Object copy(final Object obj) {
		if (obj == null) {
			return null;
		}
		final Converter<?> converter = last(converters);
		if (converter == null) {
			return obj;
		}
		return converter.copy(convertObject(obj));
	}

	@Override
	public boolean equals(final Object obj) {
		if (obj == this) {
			return true;
		}
		if (!super.equals(obj)) {
			return false;
		}
		if (!(obj instanceof PipeConverter other)) {
			return false;
		}
		return java.util.Arrays.equals(this.converters, other.converters);
	}

	@Override
	public int hashCode() {
		return java.util.Arrays.hashCode(this.converters);
	}
}
