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
import dev.sqlapp.data.db.metadata.MviewReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Mview;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.util.DateUtils;

/** Db2 LUW MQTs retain the server's full CREATE TABLE definition. */
public class Db2MviewReader extends MviewReader {
	protected Db2MviewReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Table> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		List<Table> result = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("mviews.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				result.add(createMview(rs));
			}
		});
		return result;
	}

	protected Mview createMview(ExResultSet rs) throws SQLException {
		Mview mview = new Mview(getString(rs, TABLE_NAME));
		mview.setDialect(getDialect());
		mview.setSchemaName(getString(rs, SCHEMA_NAME));
		mview.setDefinition(getString(rs, "TEXT"));
		mview.setRemarks(getString(rs, REMARKS));
		mview.setCreatedAt(DateUtils.toLocalDateTime(rs.getTimestamp("CREATE_TIME")));
		mview.setLastAlteredAt(DateUtils.toLocalDateTime(rs.getTimestamp("ALTER_TIME")));
		mview.setTableSpaceName(getString(rs, "TBSPACE"));
		mview.setIndexTableSpaceName(getString(rs, "INDEX_TBSPACE"));
		mview.setLobTableSpaceName(getString(rs, "LONG_TBSPACE"));
		mview.getSpecifics().put("REFRESH", getString(rs, "REFRESH"));
		mview.getSpecifics().put("QUALIFIER", getString(rs, "QUALIFIER"));
		mview.getSpecifics().put("FUNC_PATH", getString(rs, "FUNC_PATH"));
		mview.setValid("Y".equals(getString(rs, "VALID")));
		return mview;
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
