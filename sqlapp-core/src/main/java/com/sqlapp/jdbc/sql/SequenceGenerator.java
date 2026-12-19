/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.sql;

import java.io.Closeable;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collections;
import java.util.List;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.DialectResolver;
import com.sqlapp.data.db.sql.SqlFactoryRegistry;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Sequence;
import com.sqlapp.jdbc.sql.node.SqlNode;
import com.sqlapp.util.CommonUtils;
import com.sqlapp.util.FileUtils;

public class SequenceGenerator implements Closeable {

	private final Connection connection;
	private final Dialect dialect;
	private final Sequence sequence;
	/** SEQUENCE_NEXT_VALUES of the sequence, or null to generate it on first use */
	private final SqlNode nextValues;
	private boolean initialized = false;
	private SqlParameterCollection sqlParameters;
	private PreparedStatement statement = null;

	public SequenceGenerator(Connection connection, Sequence sequence) {
		this(connection, DialectResolver.getInstance().getDialect(connection), sequence);
	}

	public SequenceGenerator(Connection connection, Dialect dialect, Sequence sequence) {
		this(connection, dialect, sequence, null);
	}

	/**
	 * @param nextValues a {@link SqlType#SEQUENCE_NEXT_VALUES} node that the dialect
	 *                   generated for this sequence, so that a caller that keeps it
	 *                   does not generate it for every connection; null to generate
	 *                   it on first use
	 */
	public SequenceGenerator(Connection connection, Dialect dialect, Sequence sequence, SqlNode nextValues) {
		this.connection = connection;
		this.dialect = dialect;
		this.sequence = sequence;
		this.nextValues = nextValues;
	}

	private void initialize() throws SQLException {
		if (initialized) {
			return;
		}
		sqlParameters = (nextValues != null ? nextValues : createNextValues()).eval(1);
		statement = sqlParameters.createStatement(connection);
		initialized = true;
	}

	private SqlNode createNextValues() {
		SqlFactoryRegistry registory = dialect.createSqlFactoryRegistry();
		List<SqlNode> list = registory.createSqlNodes(sequence, SqlType.SEQUENCE_NEXT_VALUES);
		if (list.isEmpty()) {
			throw new UnsupportedOperationException(dialect.getClass().getName() + " does not support sequence.");
		}
		return list.get(0);
	}

	public List<Object> get(int size) throws SQLException {
		if (size == 0) {
			return Collections.emptyList();
		}
		initialize();
		final List<Object> list = CommonUtils.list(size);
		final int batchSize = dialect.getSequenceQueryBatchSize();
		for (int remaining = size; remaining > 0;) {
			final int count = Math.min(batchSize, remaining);
			statement.setInt(1, count);
			try (ResultSet resultSet = statement.executeQuery()) {
				while (resultSet.next()) {
					list.add(resultSet.getObject(1));
				}
			}
			remaining -= count;
		}
		return dialect.expandSequenceValues(sequence, list, size);
	}

	@Override
	public void close() {
		FileUtils.close(statement);
		sqlParameters = null;
		statement = null;
		this.initialized = false;
	}

}
