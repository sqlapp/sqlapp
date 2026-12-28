/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-virtica.
 *
 * sqlapp-core-virtica is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-virtica is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-virtica.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.vertica.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.SequenceReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Sequence;

/**
 * Virtica SeaquenceReader
 * 
 * @author satoh
 * 
 */
public class VerticaSequenceReader extends SequenceReader {

	protected VerticaSequenceReader(Dialect dialect) {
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
		return getSqlNodeCache().getString("sequences.sql");
	}

	protected Sequence createSequence(ExResultSet rs) throws SQLException {
		Sequence obj = new Sequence(getString(rs, SEQUENCE_NAME));
		obj.setSchemaName(getString(rs, "SEQUENCE_SCHEMA"));
		obj.setDataType(dev.sqlapp.data.db.datatype.DataType.BIGINT);
		obj.setMinValue(rs.getLong("MINIMUM"));
		obj.setMaxValue(rs.getLong("MAXIMUM"));
		obj.setIncrementBy(rs.getLong("INCREMENT_BY"));
		int cacheSize = Math.toIntExact(rs.getLong("SESSION_CACHE_COUNT"));
		if (cacheSize < 0) {
			throw new IllegalStateException("Negative Vertica sequence cache size: " + obj.getName());
		}
		// Vertica stores NO CACHE as 1.
		obj.setCacheSize(cacheSize <= 1 ? 0 : cacheSize);
		// CURRENT_VALUE counts distributed allocations, not the last value issued.
		obj.getSpecifics().put("CURRENT_VALUE", rs.getLong("CURRENT_VALUE"));
		obj.setCycle(rs.getBoolean("ALLOW_CYCLE"));
		obj.setId(rs.getString("SEQUENCE_ID"));
		obj.setRemarks(this.getString(rs, "COMMENT"));
		setSpecifics(rs, "OWNER_NAME", obj);
		return obj;
	}
}
