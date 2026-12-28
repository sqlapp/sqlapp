/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-hsql.
 *
 * sqlapp-core-hsql is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hsql is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hsql.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.hsql.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.CheckConstraintReader;
import dev.sqlapp.data.db.metadata.ColumnReader;
import dev.sqlapp.data.db.metadata.ExcludeConstraintReader;
import dev.sqlapp.data.db.metadata.ForeignKeyConstraintReader;
import dev.sqlapp.data.db.metadata.IndexReader;
import dev.sqlapp.data.db.metadata.TableReader;
import dev.sqlapp.data.db.metadata.UniqueConstraintReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.db.dialect.hsql.HsqlTextTableSources;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * HSQLのテーブル読み込み
 * 
 * @author satoh
 * 
 */
public class HsqlTableReader extends TableReader {

	protected HsqlTableReader(Dialect dialect) {
		super(dialect);
	}

	/**
	 * テーブル情報を取得します
	 * 
	 * @param connection
	 * @param context
	 */
	protected List<Table> doGetAll(final Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlNode(productVersionInfo);
		final List<Table> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				Table table = createTable(rs);
				if (productVersionInfo.getMajorVersion() >= 2 && HsqlTextTableSources.isText(table)) {
					if (getString(rs, "TEXT_TABLE_NAME") == null) {
						throw new IllegalArgumentException(
								"HSQLDB TEXT table source metadata requires administrator access: " + table.getName());
					}
					HsqlTextTableSources.record(table, getString(rs, "TEXT_SOURCE"), getBoolean(rs, "TEXT_DESC"));
				}
				result.add(table);
			}
		});
		return result;
	}

	protected Table createTable(ExResultSet rs) throws SQLException {
		Table table = createTable(getString(rs, TABLE_NAME));
		table.setDialect(getDialect());
		table.setCatalogName(getString(rs, "table_cat"));
		table.setSchemaName(getString(rs, "table_schem"));
		table.setRemarks(getString(rs, "remarks"));
		// table.setCreated(rs.getTimestamp("CREATE_TIME"));
		// table.setLastAltered(rs.getTimestamp("UPDATE_TIME"));
		table.setTableType(getString(rs, "hsqldb_type"));
		if ("GLOBAL TEMPORARY".equalsIgnoreCase(getString(rs, "table_type")))
			table.setTableType(Table.TableType.Temporary);
		if ("TEXT".equalsIgnoreCase(getString(rs, "hsqldb_type"))) {
			table.setTableType((Table.TableType) null);
			table.getSpecifics().put(HsqlTextTableSources.TABLE_TYPE_KEY, "TEXT");
		}
		table.setReadOnly(rs.getBoolean("read_only"));
		setSpecifics(rs, "commit_action", table);
		return table;
	}

	protected SqlNode getSqlNode(ProductVersionInfo productVersionInfo) {
		if (productVersionInfo.getMajorVersion() >= 2)
			return getSqlNodeCache().getString("tables2.sql");
		return getSqlNodeCache().getString("tables.sql");
	}

	@Override
	protected ColumnReader newColumnReader() {
		return new HsqlColumnReader(this.getDialect());
	}

	@Override
	protected IndexReader newIndexReader() {
		return new HsqlIndexReader(this.getDialect());
	}

	@Override
	protected UniqueConstraintReader newUniqueConstraintReader() {
		return new HsqlUniqueConstraintReader(this.getDialect());
	}

	@Override
	protected CheckConstraintReader newCheckConstraintReader() {
		return new HsqlCheckConstraintReader(this.getDialect());
	}

	@Override
	protected ForeignKeyConstraintReader newForeignKeyConstraintReader() {
		return new HsqlForeignKeyConstraintReader(this.getDialect());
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
