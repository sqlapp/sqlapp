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
import static dev.sqlapp.util.CommonUtils.notEmpty;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.DomainReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Deferrability;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.data.schemas.DomainCheckConstraint;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;
import dev.sqlapp.util.CommonUtils;

/**
 * Postgresのドメイン作成クラス
 * 
 * @author satoh
 * 
 */
public class PostgresDomainReader extends DomainReader {

	protected PostgresDomainReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Domain> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		final List<Domain> result = list();
		final Map<String, Domain> byId = new LinkedHashMap<>();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				Domain obj = createDomain(rs);
				Domain existing = byId.putIfAbsent(obj.getId(), obj);
				if (existing == null) {
					result.add(obj);
				}
				Domain domain = existing == null ? obj : existing;
				String expression = getString(rs, "consrc");
				if (!CommonUtils.isEmpty(expression)) {
					DomainCheckConstraint check = new DomainCheckConstraint(getString(rs, "constraint_name"), expression).setEnforced(true);
					if (getDialect() instanceof dev.sqlapp.data.db.dialect.postgres.Postgres92) {
						boolean validated = rs.getBoolean("constraint_validated");
						check.setValidated(rs.wasNull() ? null : validated);
					}
					else check.setValidated(true);
					domain.getChecks().add(check);
				}
			}
		});
		return result;
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString(getDialect() instanceof dev.sqlapp.data.db.dialect.postgres.Postgres92 ? "domains92.sql" : "domains.sql");
	}

	protected Domain createDomain(ExResultSet rs) throws SQLException {
		String productDataType = getString(rs, "typname");
		int arrayDimension = rs.getInt("typndims");
		String intervalTypeName = getString(rs, "interval_type_name");
		productDataType = notEmpty(intervalTypeName, productDataType);
		Long maxLength = getLong(rs, "max_length");
		if (maxLength == null && "character".equals(productDataType)) {
			// format_type without a modifier names bpchar character, which is character(1).
			productDataType = "bpchar";
		}
		Long numericPrecision = getLong(rs, "numeric_precision");
		Integer numericScale = getInteger(rs, "numeric_scale");
		Integer datetimeScale = getInteger(rs, "datetime_scale");
		Integer intervalScale = getInteger(rs, "interval_scale");
		Domain obj = new Domain(getString(rs, "domain_name"));
		obj.setNullable(!rs.getBoolean("typnotnull"));
		getDialect().setDbType(productDataType,
				PostgresUtils.typePrecision(maxLength, numericPrecision, datetimeScale, intervalScale), numericScale,
				obj);
		obj.setId(getString(rs, "oid"));
		// obj.setCatalogName(getString(rs, "domain_catalog"));
		obj.setSchemaName(getString(rs, "domain_schema"));
		obj.setRemarks(getString(rs, "remarks"));
		obj.setArrayDimension(arrayDimension);
		obj.setDefaultValue(getString(rs, "typdefault"));
		boolean is_deferrable = rs.getBoolean("is_deferrable");
		boolean initially_deferred = rs.getBoolean("initially_deferred");
		obj.setDeferrability(Deferrability.getDeferrability(is_deferrable, initially_deferred));
		return obj;
	}
}
