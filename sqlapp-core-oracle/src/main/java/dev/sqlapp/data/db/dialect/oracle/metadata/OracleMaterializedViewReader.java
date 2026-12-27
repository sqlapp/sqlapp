/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-oracle.
 *
 * sqlapp-core-oracle is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-oracle is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-oracle.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.oracle.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.sql.SQLException;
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
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * Oracleのマテビュー作成クラス
 * 
 * @author satoh
 * 
 */
public class OracleMaterializedViewReader extends MaterializedViewReader {

	protected OracleMaterializedViewReader(Dialect dialect) {
		super(dialect);
	}

	/**
	 * テーブル情報を取得します
	 * 
	 * @param connection
	 * @param context
	 */
	@Override
	protected List<Table> doGetAll(final Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		final List<Table> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				MaterializedView table = createTable(rs);
				result.add(table);
			}
		});
		return result;
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("materializedViews.sql");
	}

	protected MaterializedView createTable(ExResultSet rs) throws SQLException {
		MaterializedView table = createTable(getString(rs, "MVIEW_NAME"));
		table.setSchemaName(getString(rs, "OWNER"));
		// Consume the LONG query before accessing columns that follow it in the result.
		table.setStatement(getString(rs, "QUERY"));
		table.setRemarks(getString(rs, "COMMENTS"));
		setSpecifics(rs, "REFRESH_MODE", table);
		setSpecifics(rs, "REFRESH_METHOD", table);
		setSpecifics(rs, "BUILD_MODE", table);
		setSpecifics(rs, "FAST_REFRESHABLE", table);
		setSpecifics(rs, "REWRITE_ENABLED", table);
		setSpecifics(rs, "USE_NO_INDEX", table);
		setSpecifics(rs, "COMPILE_STATE", table);
		String compileState = table.getSpecifics().get("COMPILE_STATE");
		if (compileState != null)
			table.setValid("VALID".equals(compileState));
		return table;
	}

	@Override
	protected void setMetadataDetail(final Connection connection, final Table table) throws SQLException {

	}

	@Override
	protected ColumnReader newColumnReader() {
		return new OracleColumnReader(this.getDialect());
	}

	@Override
	protected IndexReader newIndexReader() {
		if (getDialect() instanceof dev.sqlapp.data.db.dialect.oracle.Oracle11g
				|| getDialect() instanceof dev.sqlapp.data.db.dialect.oracle.Oracle11gR2)
			return new Oracle11gIndexReader(getDialect());
		return new OracleIndexReader(this.getDialect());
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see
	 * dev.sqlapp.data.db.dialect.metadata.TableReader#newExcludeConstraintReader ()
	 */
	@Override
	protected ExcludeConstraintReader newExcludeConstraintReader() {
		return null;
	}

}
