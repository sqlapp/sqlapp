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
import dev.sqlapp.data.db.metadata.TypeColumnReader;
import dev.sqlapp.data.db.metadata.TypeReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Type;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;
import dev.sqlapp.util.DoubleKeyMap;
import dev.sqlapp.util.DateUtils;

/**
 * Oracleのタイプ読み込みクラス
 * 
 * @author satoh
 * 
 */
public class OracleTypeReader extends TypeReader {

	protected OracleTypeReader(Dialect dialect) {
		super(dialect);
	}

	private static final String OBJECT_TYPE = "TYPE";

	@Override
	protected List<Type> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		final List<Type> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				Type obj = createType(rs);
				result.add(obj);
			}
		});
		ParametersContext cnt = new ParametersContext();
		DoubleKeyMap<String, String, List<String>> routines = OracleMetadataUtils.getRoutineSources(connection,
				this.getDialect(), cnt, result, OBJECT_TYPE);
		for (Type obj : result) {
			obj.setDefinition(
					OracleMetadataUtils.getSourceDefinition(obj, routines.get(obj.getSchemaName(), obj.getName())));
		}
		return result;
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("types.sql");
	}

	protected Type createType(ExResultSet rs) throws SQLException {
		String name = getString(rs, "TYPE_NAME");
		Type obj = new Type(name);
		obj.setSchemaName(getString(rs, "OWNER"));
		obj.setCreatedAt(DateUtils.toLocalDateTime(rs.getTimestamp("CREATED")));
		obj.setLastAlteredAt(DateUtils.toLocalDateTime(rs.getTimestamp("LAST_DDL_TIME")));
		if (!"VALID".equalsIgnoreCase(getString(rs, "STATUS"))) {
			obj.setValid(false);
		}
		return obj;
	}

	@Override
	protected TypeColumnReader newColumnFactory() {
		return new OracleTypeColumnReader(this.getDialect());
	}
}
