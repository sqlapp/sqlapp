/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-db2.
 *
 * sqlapp-core-db2 is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-db2 is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-db2.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.db2.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.TypeColumnReader;
import dev.sqlapp.data.db.metadata.TypeReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Type;
import dev.sqlapp.data.schemas.Type.MetaType;
import dev.sqlapp.util.DateUtils;

/**
 * Db2のタイプ読み込みクラス
 * 
 * @author satoh
 * 
 */
public class Db2TypeReader extends TypeReader {

	protected Db2TypeReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Type> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlNode(productVersionInfo);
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
	protected TypeColumnReader newColumnFactory() {
		return new Db2TypeColumnReader(this.getDialect());
	}

	protected SqlNode getSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString(
				getDialect() instanceof dev.sqlapp.data.db.dialect.db2.Db2_1110 ? "types1110.sql" : "types.sql");
	}

	protected Type createType(ExResultSet rs) throws SQLException {
		Type obj = new Type(getString(rs, TYPE_NAME));
		// obj.setSpecificName(getString(rs, "oid"));
		// obj.setCatalogName(getString(rs, "type_catalog"));
		obj.setSchemaName(getString(rs, SCHEMA_NAME));
		// obj.addTextLine(splitLine(getString(rs, "definition")));
		String metaType = getString(rs, "METATYPE");
		if ("F".equalsIgnoreCase(metaType)) {
			obj.setMetaType(MetaType.Row);
		} else if ("C".equalsIgnoreCase(metaType)) {
			obj.setMetaType(MetaType.Cursor);
		}
		obj.setRemarks(getString(rs, REMARKS));
		if (getDialect() instanceof dev.sqlapp.data.db.dialect.db2.Db2_1110) {
			obj.setDialect(getDialect());
			obj.getSpecifics().put("METATYPE", metaType);
			if ("C".equals(metaType))
				for (String key : List.of("CURSOR_KIND", "CURSOR_ROW_SCHEMA", "CURSOR_ROW_MODULE", "CURSOR_ROW_NAME")) {
					String value = getString(rs, key);
					if (value != null)
						obj.getSpecifics().put("DB2_" + key, value);
				}
			obj.setCreatedAt(DateUtils.toLocalDateTime(rs.getTimestamp("CREATE_TIME")));
			obj.setLastAlteredAt(DateUtils.toLocalDateTime(rs.getTimestamp("ALTER_TIME")));
		}
		return obj;
	}
}
