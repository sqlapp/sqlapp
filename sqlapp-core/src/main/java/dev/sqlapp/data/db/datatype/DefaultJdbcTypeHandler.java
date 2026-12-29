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

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import dev.sqlapp.config.SqlappConfig;
import dev.sqlapp.data.converter.ConvertObject;
import dev.sqlapp.data.converter.Converter;
import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.converter.DefaultConverter;
import dev.sqlapp.data.converter.JdbcConvertObject;

public class DefaultJdbcTypeHandler implements JdbcTypeHandler {
	private static final DefaultConverter DEFAULT_CONVERTER = new DefaultConverter();

	private record ConfiguredConverterCache(Converters source, Converter<?> converter) {
	}

	/**
	 * 取得するオブジェクトのjava.sql.Types
	 */
	protected java.sql.JDBCType jdbcType = java.sql.JDBCType.VARCHAR;

	@SuppressWarnings("rawtypes")
	private ConvertObject statementConverter = DEFAULT_CONVERTER;
	@SuppressWarnings("rawtypes")
	private ConvertObject resultSetconverter = DEFAULT_CONVERTER;
	private Class<?> configuredTargetClass = null;
	private volatile ConfiguredConverterCache configuredConverterCache = null;

	/**
	 * コンストラクタ
	 * 
	 * @param types Typesオブジェクト
	 */
	public DefaultJdbcTypeHandler(DataType types) {
		jdbcType = types.getJdbcType();
		if (types.getMetaTtype() == MetaType.INTERVAL) {
			final Converter<?> converter = intervalConverter(types);
			this.statementConverter = converter;
			this.resultSetconverter = converter;
		} else if (types.getDefaultClass() != null) {
			this.configuredTargetClass = types.getDefaultClass();
			this.statementConverter = null;
			this.resultSetconverter = null;
		}
	}

	/**
	 * Interval values travel as SQL interval text: the standard payload of the
	 * qualifier (YEAR TO MONTH binds "+1-02"). INTERVAL and the non-standard YEAR
	 * TO DAY have no standard payload and use canonical sqlapp text.
	 */
	private static Converter<?> intervalConverter(final DataType type) {
		try {
			new StandardIntervalCodec(type, 18, 9);
			return new dev.sqlapp.data.converter.StandardIntervalConverter(type);
		} catch (final IllegalArgumentException e) {
			return new dev.sqlapp.data.converter.IntervalColumnConverter(type);
		}
	}

	/**
	 * コンストラクタ
	 * 
	 * @param jdbcType jdbc上の型
	 */
	public DefaultJdbcTypeHandler(java.sql.JDBCType jdbcType) {
		this.jdbcType = jdbcType;
	}

	/**
	 * コンストラクタ
	 * 
	 * @param jdbcType  jdbc上の型
	 * @param converter PrepareedStatementとResultSet用のコンバータ
	 */
	public DefaultJdbcTypeHandler(java.sql.JDBCType jdbcType, ConvertObject<?> converter) {
		this.jdbcType = jdbcType;
		this.statementConverter = converter;
		this.resultSetconverter = converter;
	}

	/**
	 * コンストラクタ
	 * 
	 * @param jdbcType           jdbc上の型
	 * @param statementConverter PrepareedStatement用のコンバータ
	 * @param resultSetconverter ResultSet用のコンバータ
	 */
	public DefaultJdbcTypeHandler(java.sql.JDBCType jdbcType, ConvertObject<?> statementConverter,
			Converter<?> resultSetconverter) {
		this.jdbcType = jdbcType;
		this.statementConverter = statementConverter;
		this.resultSetconverter = resultSetconverter;
	}

	private ConvertObject<?> getConfiguredConverter() {
		if (configuredTargetClass == null) {
			return DEFAULT_CONVERTER;
		}
		final Converters current = SqlappConfig.getDefault().getConverters();
		final ConfiguredConverterCache cached = configuredConverterCache;
		if (cached != null && cached.source() == current) {
			return cached.converter();
		}
		final Converter<?> resolved = current.getConverter(configuredTargetClass);
		configuredConverterCache = new ConfiguredConverterCache(current, resolved);
		return resolved;
	}

	protected ConvertObject<?> resolveStatementConverter() {
		return statementConverter != null ? statementConverter : getConfiguredConverter();
	}

	protected ConvertObject<?> resolveResultSetConverter() {
		return resultSetconverter != null ? resultSetconverter : getConfiguredConverter();
	}

	/**
	 * ResultSetからの値の取得
	 * 
	 * @param rs
	 * @param columnIndex
	 * @throws SQLException
	 */
	@Override
	public Object getObject(ResultSet rs, int columnIndex) throws SQLException {
		return resolveResultSetConverter().convertObject(rs.getObject(columnIndex));
	}

	/**
	 * ResultSetからの値の取得
	 * 
	 * @param rs
	 * @param columnLabel
	 * @throws SQLException
	 */
	@Override
	public Object getObject(ResultSet rs, String columnLabel) throws SQLException {
		return resolveResultSetConverter().convertObject(rs.getObject(columnLabel));
	}

	/**
	 * PreparedStatementへの値の設定
	 * 
	 * @param stmt
	 * @param parameterIndex
	 * @param x
	 * @throws SQLException
	 */
	@Override
	public void setObject(PreparedStatement stmt, int parameterIndex, Object x) throws SQLException {
		if (x == null) {
			stmt.setNull(parameterIndex, jdbcType.getVendorTypeNumber());
		} else {
			final ConvertObject<?> converter = resolveStatementConverter();
			if (converter instanceof JdbcConvertObject) {
				stmt.setObject(parameterIndex,
						((JdbcConvertObject<?>) converter).convertObject(x, stmt.getConnection()),
						jdbcType.getVendorTypeNumber());
			} else {
				stmt.setObject(parameterIndex, converter.convertObject(x), jdbcType.getVendorTypeNumber());
			}
		}
	}

	/**
	 * Converter applied to a value before it is bound to a statement. Other
	 * transports, such as a native bulk appender, use it to convert values the same
	 * way as a bound parameter.
	 *
	 * @return the statement converter
	 */
	public ConvertObject<?> getStatementConverter() {
		return resolveStatementConverter();
	}

	/**
	 * @param statementConverter the statementConverter to set
	 */
	public DefaultJdbcTypeHandler setStatementConverter(Converter<?> statementConverter) {
		this.statementConverter = statementConverter;
		return this;
	}

	/**
	 * @param resultSetconverter the resultSetconverter to set
	 */
	public DefaultJdbcTypeHandler setResultSetconverter(Converter<?> resultSetconverter) {
		this.resultSetconverter = resultSetconverter;
		return this;
	}

	/**
	 * @param jdbcType the jdbcType to set
	 */
	public DefaultJdbcTypeHandler setJdbcType(java.sql.JDBCType jdbcType) {
		this.jdbcType = jdbcType;
		return this;
	}

}
