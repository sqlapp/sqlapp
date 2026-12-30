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

package dev.sqlapp.data.db.datatype;

import java.time.LocalDate;

import dev.sqlapp.data.converter.Converters;

/**
 * DATEを表す型
 * 
 * @author satoh
 *
 */
public class DateType extends AbstractNoSizeType<DateType> {

	/**
	 * コンストラクタ
	 */
	public DateType() {
		this(DataType.DATE.getTypeName());
	}

	/**
	 * コンストラクタ
	 */
	public DateType(final String dataTypeName) {
		this.setDataType(DataType.DATE);
		initialize(dataTypeName);
		setLiteral("{d '", "'}");
		this.setJdbcTypeHandler(new JavaTimeJdbcTypeHandler<>(this.getDataType().getJdbcType(), LocalDate.class,
				Converters.standard().getConverter(LocalDate.class)));
	}

	/**
	 * Exchanges values with the driver as {@link java.sql.Date}, for drivers that
	 * are not known to support {@link LocalDate}. Rows still hold {@link LocalDate}.
	 *
	 * @return this
	 */
	public DateType useSqlDate() {
		this.setJdbcTypeHandler(Converters.standard().getConverter(java.sql.Date.class),
				Converters.standard().getConverter(LocalDate.class));
		return this;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.db.datatype.DbDataType#hashCode()
	 */
	@Override
	public int hashCode() {
		return super.hashCode();
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.db.datatype.DbDataType#equals(java.lang.Object)
	 */
	@Override
	public boolean equals(final Object obj) {
		if (!super.equals(obj)) {
			return false;
		}
		if (!(obj instanceof DateType)) {
			return false;
		}
		return true;
	}
}
