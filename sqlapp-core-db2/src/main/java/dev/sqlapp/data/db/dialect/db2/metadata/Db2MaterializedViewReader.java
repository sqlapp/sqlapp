/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.ColumnReader;
import dev.sqlapp.data.db.metadata.ExcludeConstraintReader;
import dev.sqlapp.data.db.metadata.IndexReader;
import dev.sqlapp.data.db.metadata.MaterializedViewReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.MaterializedView;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.util.DateUtils;

/** Db2 LUW MQTs retain the server's full CREATE TABLE definition. */
public class Db2MaterializedViewReader extends MaterializedViewReader {
	protected Db2MaterializedViewReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Table> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		List<Table> result = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("materializedViews.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				result.add(createMaterializedView(rs));
			}
		});
		return result;
	}

	protected MaterializedView createMaterializedView(ExResultSet rs) throws SQLException {
		MaterializedView materializedView = new MaterializedView(getString(rs, TABLE_NAME));
		materializedView.setDialect(getDialect());
		materializedView.setSchemaName(getString(rs, SCHEMA_NAME));
		materializedView.setDefinition(getString(rs, "TEXT"));
		materializedView.setRemarks(getString(rs, REMARKS));
		materializedView.setCreatedAt(DateUtils.toLocalDateTime(rs.getTimestamp("CREATE_TIME")));
		materializedView.setLastAlteredAt(DateUtils.toLocalDateTime(rs.getTimestamp("ALTER_TIME")));
		materializedView.setTableSpaceName(getString(rs, "TBSPACE"));
		materializedView.setIndexTableSpaceName(getString(rs, "INDEX_TBSPACE"));
		materializedView.setLobTableSpaceName(getString(rs, "LONG_TBSPACE"));
		materializedView.getSpecifics().put("REFRESH", getString(rs, "REFRESH"));
		materializedView.getSpecifics().put("QUALIFIER", getString(rs, "QUALIFIER"));
		materializedView.getSpecifics().put("FUNC_PATH", getString(rs, "FUNC_PATH"));
		materializedView.setValid("Y".equals(getString(rs, "VALID")));
		return materializedView;
	}

	@Override
	protected ColumnReader newColumnReader() {
		return getDialect().getCatalogReader().getSchemaReader().getTableReader().getColumnReader();
	}

	@Override
	protected IndexReader newIndexReader() {
		return new Db2IndexReader(getDialect());
	}

	@Override
	protected ExcludeConstraintReader newExcludeConstraintReader() {
		return null;
	}
}
