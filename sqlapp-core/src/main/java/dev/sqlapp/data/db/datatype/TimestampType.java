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
 * TIMESTAMPを表す型
 * 
 * @author satoh
 *
 */
public class TimestampType extends AbstractPrecisionType<TimestampType> {

	/**
	 * コンストラクタ
	 */
	public TimestampType() {
		this(DataType.TIMESTAMP.getTypeName());
	}

	protected TimestampType(final String dataTypeName) {
		this.setDataType(DataType.TIMESTAMP);
		initialize(dataTypeName);
		setLiteral("{ts '", "'}");
		this.setJdbcTypeHandler(new JavaTimeJdbcTypeHandler<>(this.getDataType().getJdbcType(), LocalDateTime.class,
				Converters.standard().getConverter(LocalDateTime.class)));
		this.setCreateFormat(this.getDataType().toString() + "(", ")");
		if (this.getDataType().matchName(dataTypeName)) {
			this.addColumnTypeMatcher("TIMESTAMP", "(\\s+WITHOUT\\s+TIME\\s*ZONE)?");
		}
	}

	/**
	 * Exchanges values with the driver as {@link java.sql.Timestamp}, for drivers
	 * that are not known to support {@link LocalDateTime}. Rows still hold
	 * {@link LocalDateTime}.
	 *
	 * @return this
	 */
	public TimestampType useSqlTimestamp() {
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
	public boolean equals(final Object obj) {
		if (!super.equals(obj)) {
			return false;
		}
		if (!(obj instanceof TimestampType)) {
			return false;
		}
		return true;
	}
}
