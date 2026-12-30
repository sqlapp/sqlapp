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

import java.time.LocalDateTime;

import dev.sqlapp.data.converter.Converters;

/**
 * SMALLDATETIMEを表す型
 * 
 * @author satoh
 * 
 */
public class SmallDateTimeType extends AbstractNoSizeType<SmallDateTimeType> {

	/**
	 * コンストラクタ
	 */
	public SmallDateTimeType() {
		this(DataType.SMALLDATETIME.getTypeName());
	}

	protected SmallDateTimeType(String dataTypeName) {
		this.setDataType(DataType.SMALLDATETIME);
		this.initialize(dataTypeName);
		this.setLiteral("{ts '", "'}");
		this.setJdbcTypeHandler(new JavaTimeJdbcTypeHandler<>(this.getDataType().getJdbcType(), LocalDateTime.class,
				Converters.standard().getConverter(LocalDateTime.class)));
	}

	/**
	 * Exchanges values with the driver as {@link java.sql.Timestamp}, for drivers
	 * that are not known to support {@link LocalDateTime}. Rows still hold
	 * {@link LocalDateTime}.
	 *
	 * @return this
	 */
	public SmallDateTimeType useSqlTimestamp() {
		this.setJdbcTypeHandler(Converters.standard().getConverter(java.sql.Timestamp.class),
				Converters.standard().getConverter(LocalDateTime.class));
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
	public boolean equals(Object obj) {
		if (!super.equals(obj)) {
			return false;
		}
		if (!(obj instanceof SmallDateTimeType)) {
			return false;
		}
		return true;
	}
}
