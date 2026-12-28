/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.databricks.metadata;

import java.sql.*;
import java.util.*;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.metadata.ColumnReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.*;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/**
 * Columns are supplemental: identity, generated expressions and defaults need
 * SHOW CREATE.
 */
public class DatabricksColumnReader extends ColumnReader {
	public DatabricksColumnReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Column> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		DatabricksMetadataSupport.normalize(context);
		List<Column> result = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("columns.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				Column column = new Column(getString(rs, COLUMN_NAME));
				column.setDialect(getDialect());
				column.setCatalogName(getString(rs, TABLE_CATALOG));
				column.setSchemaName(getString(rs, TABLE_SCHEMA));
				column.setTableName(getString(rs, TABLE_NAME));
				String nullable = getString(rs, "is_nullable");
				if (!"YES".equals(nullable) && !"NO".equals(nullable))
					throw new SQLException("Invalid Databricks nullability for " + column.getName());
				column.setNullable("YES".equals(nullable));
				String nativeType = getString(rs, "full_data_type");
				if (nativeType == null || nativeType.isBlank())
					throw new SQLException("Missing Databricks column type for " + column.getName());
				if (!getDialect().setDbType(nativeType, null, null, column)) {
					column.setDataType(DataType.OTHER);
					column.setDataTypeName(nativeType);
				}
				if (column.getDataType() == DataType.OTHER)
					column.setConverter(new dev.sqlapp.data.converter.DefaultConverter())
							.setFormatter(new dev.sqlapp.data.converter.DefaultConverter());
				if (dev.sqlapp.data.db.dialect.databricks.util.DatabricksTypes.json(nativeType))
					column.setTypeStructure(
							dev.sqlapp.data.db.dialect.databricks.util.DatabricksTypes.structure(nativeType));
				column.setRemarks(getString(rs, REMARKS));
				result.add(column);
			}
		});
		return result;
	}
}
