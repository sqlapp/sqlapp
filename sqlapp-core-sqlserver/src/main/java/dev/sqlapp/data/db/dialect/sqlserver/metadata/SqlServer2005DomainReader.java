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
import dev.sqlapp.data.db.metadata.DomainReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * SQLServer2005のドメイン読み込みクラス
 * 
 * @author satoh
 * 
 */
public class SqlServer2005DomainReader extends DomainReader {
	private String aliasName;

	/** A literal alias name; schema and catalog are configured separately. */
	@Override
	public void setObjectName(String name) { aliasName = name; }

	@Override
	public String getObjectName() { return aliasName; }

	protected SqlServer2005DomainReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Domain> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<Domain> result = list();
		SqlNode node = getSqlSqlNode(productVersionInfo);
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				Domain obj = createDomain(rs);
				result.add(obj);
			}
		});
		return result;
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("domains2005.sql");
	}

	protected Domain createDomain(ExResultSet rs) throws SQLException {
		String name = getString(rs, DOMAIN_NAME);
		Domain obj = new Domain(name);
		String productDataType = getString(rs, "base_type_name");
		Long byteLength = getLong(rs, "max_length");
		Long max_length = SqlServerUtils.getMaxLength(productDataType, byteLength);
		Long prec = this.getLong(rs, "precision");
		Integer scale = getInteger(rs, "scale");
		if ("decimal".equalsIgnoreCase(productDataType) || "numeric".equalsIgnoreCase(productDataType)
				|| "float".equalsIgnoreCase(productDataType))
			max_length = prec;
		if ("time".equalsIgnoreCase(productDataType) || "datetime2".equalsIgnoreCase(productDataType)
				|| "datetimeoffset".equalsIgnoreCase(productDataType)) {
			max_length = scale == null ? null : scale.longValue();
			prec = null;
			scale = null;
		}
		obj.setNullable(rs.getBoolean("is_nullable"));
		getDialect().setDbType(productDataType, max_length != null ? max_length : prec, scale, obj);
		obj.setCatalogName(getString(rs, CATALOG_NAME));
		obj.setSchemaName(getString(rs, SCHEMA_NAME));
		obj.setCollation(getString(rs, COLLATION_NAME));
		obj.setOctetLength(byteLength);
		obj.getSpecifics().put("base_type_name", productDataType);
		setSpecifics(rs, "rule_name", obj);
		setSpecifics(rs, "default_name", obj);
		setSpecifics(rs, "has_bound_default", obj);
		setSpecifics(rs, "has_bound_rule", obj);
		return obj;
	}

}
