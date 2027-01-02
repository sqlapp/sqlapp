/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.IndexReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/**
 * Set-based skipping-index metadata. These indexes never enforce uniqueness.
 */
public class ClickHouseIndexReader extends IndexReader {

	public ClickHouseIndexReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Index> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		List<Index> indexes = new ArrayList<>();
		ParametersContext query = context.clone();
		query.put("indexSize", hasSize(version) ? "true" : null);
		execute(connection, getSqlNodeCache().getString("indexes.sql"), query, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				Index index = new Index(getString(rs, "index_name"));
				index.setSchemaName(getString(rs, "table_schema"));
				index.setTableName(getString(rs, "table_name"));
				index.setUnique(false);
				index.setStatement(getString(rs, "expr"));
				index.getSpecifics().put("clickhouse.type", getString(rs, "type_full"));
				index.getSpecifics().put("clickhouse.granularity", getString(rs, "granularity"));
				dev.sqlapp.data.schemas.Statistics.DATA_LENGTH.setValue(rs, "data_length", index);
				indexes.add(index);
			}
		});
		return indexes;
	}

	/** The size columns exist from 21.11. */
	static boolean hasSize(ProductVersionInfo version) {
		if (version == null || version.getMajorVersion() == null)
			return false;
		int minor = version.getMinorVersion() == null ? 0 : version.getMinorVersion();
		return version.getMajorVersion() > 21 || version.getMajorVersion() == 21 && minor >= 11;
	}
}
