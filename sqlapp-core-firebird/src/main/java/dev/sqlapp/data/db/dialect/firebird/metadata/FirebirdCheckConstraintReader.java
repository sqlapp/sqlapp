/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-firebird.
 *
 * sqlapp-core-firebird is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-firebird is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-firebird.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.firebird.metadata;

import static dev.sqlapp.util.CommonUtils.isEmpty;
import static dev.sqlapp.util.CommonUtils.list;
import static dev.sqlapp.util.CommonUtils.trim;
import static dev.sqlapp.util.CommonUtils.tripleKeyMap;
import static dev.sqlapp.util.StringUtils.getGroupString;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.CheckConstraintReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.TripleKeyMap;

/**
 * Firebirdのチェック制約作成クラス
 * 
 * @author satoh
 * 
 */
public class FirebirdCheckConstraintReader extends CheckConstraintReader {

	private static final Pattern checkPattern = Pattern.compile("\\s*CHECK\\s*[(](.*)[)]\\s*",
			Pattern.CASE_INSENSITIVE + Pattern.MULTILINE + Pattern.DOTALL);

	public FirebirdCheckConstraintReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<CheckConstraint> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		final TripleKeyMap<String, String, String, List<Column>> colMap = tripleKeyMap();
		final TripleKeyMap<String, String, String, CheckConstraint> tMap = tripleKeyMap();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String catalog_name = null;
				String schema_name = null;
				String name = trim(getString(rs, CONSTRAINT_NAME));
				String source = convertCheckConstraint(trim(getString(rs, "RDB$TRIGGER_SOURCE")));
				String column_name = trim(getString(rs, COLUMN_NAME));
				String tableName = trim(getString(rs, TABLE_NAME));
				CheckConstraint c = tMap.get(catalog_name, schema_name, name);
				List<Column> cols = colMap.get(catalog_name, schema_name, name);
				// short triggetType=rs.getShort("RDB$TRIGGER_TYPE");
				if (c == null) {
					c = new CheckConstraint(name, source);
					c.setTableName(tableName);
					cols = list();
					tMap.put(schema_name, schema_name, name, c);
					colMap.put(schema_name, schema_name, name, cols);
				}
				if (column_name != null) {
					Column column = new Column(column_name);
					column.setTableName(tableName);
					cols.add(column);
				}
			}
		});
		for (CheckConstraint c : tMap.toList()) {
			List<Column> cols = colMap.get(c.getCatalogName(), c.getSchemaName(), c.getName());
			if (cols.size() == 1) {
				CommonUtils.first(cols).setCheckConstraint(c);
			}
		}
		return tMap.toList();
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("checkConstraints.sql");
	}

	/**
	 * Firebirdのチェック条件を一般的な式に変換して設定
	 * 
	 * @param column
	 * @param tableName
	 * @param condition
	 */
	private String convertCheckConstraint(String checkConstraintSource) {
		if (isEmpty(checkConstraintSource)) {
			return checkConstraintSource;
		}
		String val = getGroupString(checkPattern, checkConstraintSource, 1);
		return val;
	}
}
