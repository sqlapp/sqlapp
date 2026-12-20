/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.client;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.sql.SqlType;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Row;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.data.schemas.UniqueConstraint;
import com.sqlapp.jdbc.sql.JdbcHandlerUtils;
import com.sqlapp.jdbc.sql.SqlParameterCollection;
import com.sqlapp.jdbc.sql.node.SqlNode;
import com.sqlapp.util.iterator.IteratorCloseUtils;

/** UPDATE or native UPSERT of imported rows as JDBC batches. */
final class ImportBatch {

	private final Dialect dialect;
	private final SqlNode node;
	private final List<SqlParameterCollection> pending = new ArrayList<>();
	private PreparedStatement statement;
	private String sql;
	private long affected;
	private boolean affectedUnknown;

	ImportBatch(final Dialect dialect, final ImportColumns columns, final ImportOperation operation) {
		this.dialect = dialect;
		this.node = node(dialect, columns, operation);
	}

	/** The statement for one record; a column for new rows only is not updated. */
	static SqlNode node(final Dialect dialect, final ImportColumns columns, final ImportOperation operation) {
		final Table table = columns.table();
		final UniqueConstraint match = columns.matchConstraint();
		final Set<String> names = new HashSet<>(columns.matchKey());
		names.addAll(columns.updates());
		if (operation == ImportOperation.MERGE) {
			names.addAll(columns.insertOnly());
		}
		final Table projection = EntityWriter.projection(table, names);
		final Column[] keys = columns.matchKey().stream().map(name -> projection.getColumns().get(name))
				.toArray(Column[]::new);
		final boolean primary = match != null && match.isPrimaryKey();
		final String name = match == null ? null : match.getName();
		if (primary) {
			projection.setPrimaryKey(name, keys);
		} else {
			projection.getConstraints().addUniqueConstraint(name, keys);
		}
		final var registry = EntityWriter.registry(dialect, table, primary, null);
		final Set<String> insertOnly = new HashSet<>(columns.insertOnly());
		registry.getTableOptions().setUpdateableColumn((Column column) -> !insertOnly.contains(column.getName()));
		final SqlType type = operation == ImportOperation.UPDATE ? SqlType.UPDATE : SqlType.MERGE;
		final List<SqlNode> nodes;
		try {
			nodes = registry.createSqlNodes(projection, type);
		} catch (final RuntimeException e) {
			throw new ImportException(dialect + " cannot generate " + type + " for " + columns.binding().tableIdentity()
					+ ": " + e.getMessage(), ImportException.Reason.UNSUPPORTED, null, e);
		}
		if (nodes.size() != 1) {
			throw ImportColumns.unsupported(dialect + " needs " + nodes.size() + " statements for " + type + " of "
					+ columns.binding().tableIdentity());
		}
		return nodes.get(0);
	}

	/** Returns the affected rows the driver reported, or null when unknown. */
	Long execute(final Connection connection, final Table rows) throws SQLException {
		final Iterator<Row> iterator = rows.getRows().iterator();
		Throwable failure = null;
		try {
			while (iterator.hasNext()) {
				add(connection, node.eval(iterator.next()));
			}
			flush();
			return affectedUnknown ? null : affected;
		} catch (SQLException | RuntimeException | Error e) {
			failure = e;
			throw e;
		} finally {
			close(failure, iterator);
		}
	}

	private void add(final Connection connection, final SqlParameterCollection parameters) throws SQLException {
		try {
			if (!parameters.getSql().equals(sql)) {
				flush();
				closeStatement();
				statement = connection.prepareStatement(parameters.getSql());
				sql = parameters.getSql();
			}
			JdbcHandlerUtils.setBind(statement, dialect, parameters);
			statement.addBatch();
		} finally {
			// Closed with its batch, also after a failure.
			pending.add(parameters);
		}
		if (pending.size() >= WriteOptions.DEFAULT_BATCH_SIZE) {
			flush();
		}
	}

	private void flush() throws SQLException {
		if (pending.isEmpty()) {
			return;
		}
		for (final int count : statement.executeBatch()) {
			if (count == Statement.EXECUTE_FAILED) {
				throw new SQLException("A statement of a JDBC batch failed");
			}
			if (count < 0) {
				affectedUnknown = true;
			} else {
				affected += count;
			}
		}
		closeParameters();
	}

	private void closeParameters() throws SQLException {
		final List<SqlParameterCollection> closing = new ArrayList<>(pending);
		pending.clear();
		SQLException failure = null;
		for (final SqlParameterCollection parameters : closing) {
			try {
				parameters.close();
			} catch (final java.io.IOException e) {
				failure = new SQLException("Cannot close bind resources", e);
			}
		}
		if (failure != null) {
			throw failure;
		}
	}

	private void closeStatement() throws SQLException {
		if (statement != null) {
			final PreparedStatement current = statement;
			statement = null;
			sql = null;
			current.close();
		}
	}

	private void close(final Throwable failure, final Iterator<Row> iterator) throws SQLException {
		SQLException closing = null;
		try {
			closeParameters();
		} catch (final SQLException e) {
			closing = e;
		}
		try {
			closeStatement();
		} catch (final SQLException e) {
			closing = e;
		}
		if (closing != null && failure != null) {
			failure.addSuppressed(closing);
		}
		IteratorCloseUtils.close(failure, iterator);
		if (closing != null && failure == null) {
			throw closing;
		}
	}
}
