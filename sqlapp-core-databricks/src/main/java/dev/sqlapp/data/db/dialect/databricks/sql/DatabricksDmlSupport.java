/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.databricks.sql;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Table;

final class DatabricksDmlSupport {
	private DatabricksDmlSupport() {
	}

	static void validate(Table table, Dialect dialect) {
		if (table.getColumns().isEmpty())
			throw new IllegalArgumentException("Databricks INSERT requires columns");
		for (var column : table.getColumns()) {
			if (column.getArrayDimension() > 0)
				throw new UnsupportedOperationException(
						"No automatic Databricks INSERT mapping for " + column.getName());
			if (column.getDataType() == DataType.OTHER) {
				dev.sqlapp.data.db.dialect.databricks.util.DatabricksTypes.validate(column.getDataTypeName(), dialect);
			}
			if (dialect.getDbDataType(column) == null)
				throw new IllegalArgumentException("No Databricks type mapping for " + column.getDataType());
		}
	}
}
