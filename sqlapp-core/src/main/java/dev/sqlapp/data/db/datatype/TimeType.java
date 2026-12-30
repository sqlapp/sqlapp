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

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.converter.LocalTimeConverter;

/**
 * TIMEを表す型
 * 
 * @author satoh
 *
 */
public class TimeType extends AbstractPrecisionType<TimeType> {

	/**
	 * コンストラクタ
	 */
	public TimeType() {
		this(DataType.TIME.getTypeName());
	}

	/**
	 * コンストラクタ
	 */
	public TimeType(final String dataTypeName) {
		this.setDataType(DataType.TIME);
		initialize(dataTypeName);
		setLiteral("{t '", "'}");
		// java.sql.Time holds milliseconds only; LocalTime keeps the whole fraction.
		final LocalTimeConverter converter = LocalTimeConverter.newInstance()
				.setParseFormats(DateTimeFormatter.ISO_OFFSET_DATE_TIME, DateTimeFormatter.ISO_OFFSET_TIME,
						ZonedTemporalFormats.timeParser(), ZonedTemporalFormats.dateTimeParser())
				.setFormat(ZonedTemporalFormats.localTimeText());
		this.setConverter(converter);
		this.setFormatter(converter);
		this.setJdbcTypeHandler(
				new JavaTimeJdbcTypeHandler<>(this.getDataType().getJdbcType(), LocalTime.class, converter));
		this.setCreateFormat(this.getDataType().toString() + "(", ")");
		if (this.getDataType().matchName(dataTypeName)) {
			this.addColumnTypeMatcher("TIME", "(\\s*WITHOUT\\s+TIME\\s*ZONE)?");
		}
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.db.datatype.DbDataType#hashCode()
	 */
	private boolean useSqlTime;

	/**
	 * Exchanges values with the driver as {@link java.sql.Time}, for drivers that
	 * are not known to support {@link LocalTime}. Rows still hold
	 * {@link LocalTime}; digits below milliseconds are lost.
	 *
	 * @return this
	 */
	public TimeType useSqlTime() {
		this.useSqlTime = true;
		this.setJdbcTypeHandler(Converters.standard().getConverter(java.sql.Time.class),
				Converters.standard().getConverter(LocalTime.class));
		return this;
	}

	/**
	 * Whether this type exchanges values with the driver as {@link java.sql.Time},
	 * which limits fractional seconds to milliseconds (3 digits).
	 */
	public boolean isUseSqlTime() {
		return useSqlTime;
	}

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
		if (!(obj instanceof TimeType)) {
			return false;
		}
		return true;
	}
}
