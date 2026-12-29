/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-postgres.
 *
 * sqlapp-core-postgres is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-postgres is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-postgres.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.postgres.metadata;

import static dev.sqlapp.util.CommonUtils.list;
import static dev.sqlapp.util.CommonUtils.splitLine;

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
 * Postgresのタイプ読み込みクラス
 * 
 * @author satoh
 * 
 */
public class PostgresTypeReader extends TypeReader {

	protected PostgresTypeReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Type> doGetAll(Connection connection, ParametersContext context,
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
		return result;
	}

	@Override
	protected void setMetadataDetail(Connection connection, ParametersContext context, List<Type> typeList)
			throws SQLException {
		super.setMetadataDetail(connection, context, typeList);
		for (Type type : typeList) {
			if (isCompletelyStructuredComposite(type)) {
				type.getDefinition().clear();
			}
		}
	}

	private static boolean isCompletelyStructuredComposite(final Type type) {
		if (type.getColumns().isEmpty()) {
			return false;
		}
		for (final String line : type.getDefinition()) {
			if (line != null && line.toUpperCase(java.util.Locale.ROOT).contains(" COLLATE ")) {
				return false;
			}
		}
		for (final dev.sqlapp.data.schemas.TypeColumn col : type.getColumns()) {
			if (!dev.sqlapp.util.CommonUtils.isEmpty(col.getCollation())) {
				return false;
			}
			final var res = col.inspectNamedTypeReference();
			if (res.status() == dev.sqlapp.data.schemas.NamedTypeReferenceStatus.INVALID) {
				return false;
			}
			if (!res.isValidBinding() && col.getDataType() == null && dev.sqlapp.util.CommonUtils.isEmpty(col.getDataTypeName())) {
				return false;
			}
		}
		return true;
	}

	@Override
	protected TypeColumnReader newColumnFactory() {
		return new PostgresTypeColumnReader(this.getDialect());
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		if (productVersionInfo != null && productVersionInfo.getMajorVersion() != null
				&& (productVersionInfo.getMajorVersion() > 9 || productVersionInfo.getMajorVersion() == 9
						&& productVersionInfo.getMinorVersion() != null && productVersionInfo.getMinorVersion() >= 1)) {
			return getSqlNodeCache().getString("types91.sql");
		}
		return getSqlNodeCache().getString("types.sql");
	}

	protected Type createType(ExResultSet rs) throws SQLException {
		Type obj = new Type(getString(rs, "type_name"));
		obj.setId(getString(rs, "oid"));
		// obj.setSpecificName(getString(rs, "oid"));
		// obj.setCatalogName(getString(rs, "type_catalog"));
		obj.setSchemaName(getString(rs, "type_schema"));
		obj.setDefinition(splitLine(getString(rs, "definition")));
		obj.setRemarks(getString(rs, REMARKS));
		return obj;
	}

}
