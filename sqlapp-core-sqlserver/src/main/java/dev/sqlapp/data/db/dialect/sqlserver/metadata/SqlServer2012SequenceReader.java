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
import dev.sqlapp.data.db.metadata.SequenceReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;
import dev.sqlapp.util.DateUtils;

/**
 * SqlServer2012のシーケンス読み込み
 * 
 * @author satoh
 * 
 */
public class SqlServer2012SequenceReader extends SequenceReader {

	protected SqlServer2012SequenceReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Sequence> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		final List<Sequence> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				Sequence sequence = createSequence(rs);
				result.add(sequence);
			}
		});
		return result;
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		if (productVersionInfo != null && productVersionInfo.getMajorVersion() != null
				&& productVersionInfo.getMajorVersion() >= 14) {
			return getSqlNodeCache().getString("sequences2017.sql");
		}
		return getSqlNodeCache().getString("sequences2012.sql");
	}

	protected Sequence createSequence(ExResultSet rs) throws SQLException {
		Sequence obj = new Sequence(getString(rs, SEQUENCE_NAME));
		obj.setDialect(this.getDialect());
		obj.setSchemaName(getString(rs, SCHEMA_NAME));
		obj.setDataTypeName(getString(rs, TYPE_NAME));
		obj.setStartValue(rs.getBigDecimal("start_value"));
		obj.setIncrementBy(rs.getBigDecimal("increment"));
		obj.setMinValue(rs.getBigDecimal("minimum_value"));
		obj.setMaxValue(rs.getBigDecimal("maximum_value"));
		obj.setCycle(rs.getBoolean("is_cycling"));
		// The model holds the next value to issue. last_used_value (2017+) is NULL for
		// an unused sequence; before 2017 current_value cannot tell "unused" from
		// "used once", so it is treated as used and may skip one value.
		java.math.BigDecimal issued = rs.contains("last_used_value") ? rs.getBigDecimal("last_used_value")
				: rs.getBigDecimal("current_value");
		obj.setNextValue(dev.sqlapp.data.db.metadata.SequenceNextValues.after(issued, rs.getBigDecimal("increment"),
				rs.getBigDecimal("minimum_value"), rs.getBigDecimal("maximum_value"), obj.isCycle()));
		if (issued == null) {
			// Nothing issued yet: current_value is the value a new or restarted sequence
			// issues first.
			obj.setNextValue(rs.getBigDecimal("current_value"));
		}
		obj.setPrecision(getInteger(rs, "precision"));
		obj.setScale(getInteger(rs, "scale"));
		// CACHE without a size has a NULL cache_size: the database default.
		obj.setCacheSize(rs.getBoolean("is_cached") ? rs.getBigDecimal("cache_size") : java.math.BigDecimal.ZERO);
		obj.setCreatedAt(DateUtils.toLocalDateTime(rs.getTimestamp("create_date")));
		obj.setLastAlteredAt(DateUtils.toLocalDateTime(rs.getTimestamp("modify_date")));
		return obj;
	}

}
