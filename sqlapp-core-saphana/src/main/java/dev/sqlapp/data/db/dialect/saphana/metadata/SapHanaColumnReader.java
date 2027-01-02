/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-saphana.
 *
 * sqlapp-core-saphana is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-saphana is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-saphana.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.saphana.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.saphana.SapHanaSpatial;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.metadata.ColumnReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.IdentityGenerationType;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * SAP HANA Column Reader
 * 
 * @author satoh
 * 
 */
public class SapHanaColumnReader extends ColumnReader {

	protected SapHanaColumnReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Column> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		final List<Column> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				Column column = createColumn(rs);
				result.add(column);
			}
		});
		return result;
	}

	protected Column createColumn(ExResultSet rs) throws SQLException {
		long max_length = rs.getLong("LENGTH");
		Integer scale = getInteger(rs, "SCALE");
		String productDataType = getString(rs, "DATA_TYPE_NAME");
		boolean allowDBNull = "TRUE".equalsIgnoreCase(getString(rs, "IS_NULLABLE"));
		Column obj = new Column(getString(rs, COLUMN_NAME));
		obj.setNullable(allowDBNull);
		this.getDialect().setDbType(productDataType, max_length, scale, obj);
		if (obj.getDataType() == DataType.TIMESTAMP)
			obj.setLength((Long) null);
		if (obj.getDataType() == DataType.GEOMETRY) {
			obj.setLength((Long) null);
			obj.setScale((Integer) null);
			if (SapHanaSpatial.ST_POINT.equalsIgnoreCase(productDataType)) {
				obj.getSpecifics().put(SapHanaSpatial.TYPE, SapHanaSpatial.ST_POINT);
			}
			final Integer srid = getInteger(rs, "SPATIAL_SRS_ID");
			if (srid != null && srid.intValue() != 0) {
				obj.getSpecifics().put(SapHanaSpatial.SRID, srid.toString());
			}
		}
		obj.setTableName(getString(rs, TABLE_NAME));
		obj.setSchemaName(getString(rs, SCHEMA_NAME));
		obj.setDefaultValue(getString(rs, "DEFAULT_VALUE"));
		String generationType = getString(rs, "GENERATION_TYPE");
		if ("ALWAYS AS IDENTITY".equalsIgnoreCase(generationType)) {
			obj.setIdentity(true);
			obj.setIdentityGenerationType(IdentityGenerationType.Always);
		} else if ("BY DEFAULT AS IDENTITY".equalsIgnoreCase(generationType)) {
			obj.setIdentity(true);
			obj.setIdentityGenerationType(IdentityGenerationType.ByDefault);
		} else if ("ALWAYS AS".equalsIgnoreCase(generationType)) {
			obj.setFormula(getString(rs, "GENERATED_ALWAYS_AS"));
			obj.setFormulaPersisted(true);
		}
		obj.setRemarks(getString(rs, "COMMENTS"));
		// Optional catalog fields: older HANA versions have no masks or NSE load units.
		obj.setMaskingFunction(getString(rs, "MASK_EXPRESSION"));
		setSpecifics(rs, "LOAD_UNIT", obj);
		return obj;
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("columns.sql");
	}
}
