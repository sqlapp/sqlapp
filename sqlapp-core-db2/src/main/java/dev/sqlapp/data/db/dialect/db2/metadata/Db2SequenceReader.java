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

import java.math.BigDecimal;
import java.sql.Connection;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.SequenceReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.util.DateUtils;

/**
 * DB2のシーケンスファクトリ
 * 
 * @author satoh
 * 
 */
public class Db2SequenceReader extends SequenceReader {

	protected Db2SequenceReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Sequence> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlNode(productVersionInfo);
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

	protected SqlNode getSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache()
				.getString(getDialect() instanceof dev.sqlapp.data.db.dialect.db2.Db2_1110 ? "sequences1110.sql"
						: "sequences.sql");
	}

	protected Sequence createSequence(ExResultSet rs) throws SQLException {
		String cycle = getString(rs, "CYCLE");// Y,N
		String order = getString(rs, "ORDER");// Y,N
		BigDecimal cacheSize = rs.getBigDecimal("CACHE");
		Sequence sequence = new Sequence(getString(rs, SEQUENCE_NAME));
		sequence.setSchemaName(getString(rs, SCHEMA_NAME));
		sequence.setStartValue(rs.getBigDecimal("START"));
		sequence.setMinValue(rs.getBigDecimal("MINVALUE"));
		sequence.setMaxValue(rs.getBigDecimal("MAXVALUE"));
		sequence.setIncrementBy(rs.getBigDecimal("INCREMENT"));
		// The catalog stores NO CACHE as 1.
		sequence.setCacheSize(
				cacheSize != null && cacheSize.compareTo(BigDecimal.ONE) <= 0 ? BigDecimal.ZERO : cacheSize);
		// The next cache allocation boundary: never below the next value to issue.
		sequence.setLastValue(rs.getBigDecimal("NEXTCACHEFIRSTVALUE"));
		sequence.setCreatedAt(DateUtils.toLocalDateTime(rs.getTimestamp("CREATE_TIME")));
		sequence.setLastAlteredAt(DateUtils.toLocalDateTime(rs.getTimestamp("ALTER_TIME")));
		sequence.setRemarks(getString(rs, REMARKS));
		int precision = rs.getInt("PRECISION");
		switch (precision) {
		case 5:
			sequence.setDataType(DataType.SMALLINT);
			break;
		case 10:
			sequence.setDataType(DataType.INT);
			break;
		case 19:
			sequence.setDataType(DataType.BIGINT);
			break;
		default:
			sequence.setDataType(DataType.DECIMAL);
			sequence.setPrecision(precision);
		}
		if ("Y".equalsIgnoreCase(cycle)) {
			sequence.setCycle(true);
		} else {
			sequence.setCycle(false);
		}
		if ("Y".equalsIgnoreCase(order)) {
			sequence.setOrder(true);
		} else {
			sequence.setOrder(false);
		}
		if (getDialect() instanceof dev.sqlapp.data.db.dialect.db2.Db2_1110) {
			String schema = getString(rs, "SEQUENCE_TYPE_SCHEMA"), type = getString(rs, "SEQUENCE_TYPE_NAME");
			if (schema == null || type == null)
				throw new SQLException("Db2 sequence data type could not be resolved: " + sequence.getName());
			sequence.getSpecifics().put("SEQUENCE_TYPE_SCHEMA", schema);
			sequence.getSpecifics().put("SEQUENCE_TYPE_NAME", type);
			if (!"SYSIBM".equals(schema)) {
				sequence.setDataType(DataType.OTHER).setDataTypeName(
						dev.sqlapp.data.db.dialect.db2.util.Db2CreationContext.qualified(schema, type));
			} else {
				sequence.setDataType(switch (type) {
				case "SMALLINT" -> DataType.SMALLINT;
				case "INTEGER" -> DataType.INT;
				case "BIGINT" -> DataType.BIGINT;
				case "DECIMAL", "NUMERIC" -> DataType.DECIMAL;
				default -> throw new SQLException("Unsupported Db2 sequence type: " + type);
				});
				if (sequence.getDataType() == DataType.DECIMAL)
					sequence.setPrecision(precision).setScale(0);
			}
		}
		return sequence;
	}
}
