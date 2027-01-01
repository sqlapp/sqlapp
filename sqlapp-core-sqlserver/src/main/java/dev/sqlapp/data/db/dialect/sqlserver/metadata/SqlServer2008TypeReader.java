/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-sqlserver.
 *
 * sqlapp-core-sqlserver is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-sqlserver is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-sqlserver.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.sqlserver.metadata;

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

/**
 * SqlServer2008のテーブル値型の読み込み
 * 
 * @author satoh
 * 
 */
public class SqlServer2008TypeReader extends TypeReader {
	private String typeName;

	/** Raw name, including literal dots; pass schema/catalog through their setters. */
	@Override public void setObjectName(String name) { typeName = name; }
	@Override public String getObjectName() { return typeName; }

	protected SqlServer2008TypeReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Type> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<Type> result = list();
		SqlNode node = getSqlSqlNode(productVersionInfo);
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				Type obj = createDbType(rs);
				result.add(obj);
			}
		});
		return result;
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("types2008.sql");
	}

	protected Type createDbType(ExResultSet rs) throws SQLException {
		String name = getString(rs, TYPE_NAME);
		Type obj = new Type(name);
		obj.setCatalogName(getString(rs, CATALOG_NAME));
		obj.setSchemaName(getString(rs, SCHEMA_NAME));
		obj.setCollation(getString(rs, COLLATION_NAME));
		obj.setId(getString(rs, "user_type_id"));
		obj.getSpecifics().put("type", "TABLE_TYPE");
		setSpecifics(rs, "is_memory_optimized", obj);
		setSpecifics(rs, "has_indexes", obj);
		setSpecifics(rs, "has_checks", obj);
		setSpecifics(rs, "has_computed_columns", obj);
		setSpecifics(rs, "assembly_name", obj);
		setSpecifics(rs, "assembly_class", obj);
		return obj;
	}

	@Override
	protected TypeColumnReader newColumnFactory() {
		return new SqlServer2008TypeColumnReader(this.getDialect());
	}

}
