/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.databricks.util;

import dev.sqlapp.data.converter.DefaultConverter;
import dev.sqlapp.data.db.datatype.*;

/**
 * JSON transport is column-aware; native arrays/maps/structs retain their type
 * expression.
 */
public final class DatabricksJsonType extends DbDataType<DatabricksJsonType> {
	private static final long serialVersionUID = 1L;

	public DatabricksJsonType() {
		setDataType(DataType.OTHER);
		initialize("OTHER");
		setConverter(new DefaultConverter());
		setJdbcTypeHandler(new DatabricksJsonHandler());
	}
}
