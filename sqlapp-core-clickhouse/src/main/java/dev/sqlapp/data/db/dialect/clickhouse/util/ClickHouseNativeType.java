/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.util;

import dev.sqlapp.data.converter.DefaultConverter;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.datatype.DbDataType;

/**
 * Retains driver-native values without integer, temporal or collection
 * narrowing.
 */
public final class ClickHouseNativeType extends DbDataType<ClickHouseNativeType> {
	private static final long serialVersionUID = 1L;

	public ClickHouseNativeType() {
		setDataType(DataType.OTHER);
		initialize("OTHER");
		setConverter(new DefaultConverter());
		setJdbcTypeHandler(new ClickHouseJdbcTypeHandler());
	}
}
