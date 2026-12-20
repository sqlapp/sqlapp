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

import java.sql.Array;
import java.sql.Blob;
import java.sql.CallableStatement;
import java.sql.Clob;
import java.sql.JDBCType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLXML;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Objects;

import com.sqlapp.data.converter.Converters;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.jdbc.sql.BindParameter;
import com.sqlapp.jdbc.sql.ParameterDirection;

/**
 * Results of one {@link SqlCall}: output parameters, rows and update counts.
 * Results were read or processed before the call returned; no JDBC resource is
 * open. Callback-processed rows are not retained; see
 * {@link #processedResultSets()} and {@link #processedCursors()}.
 */
public final class SqlCallResult {

	private final Map<String, Object> values;
	private final Map<String, List<?>> cursors;
	private final List<List<?>> resultSets;
	private final int undeclaredResultSets;
	private final List<Long> updateCounts;
	private final Converters converters;
	private final String sourceIdentity;

	private SqlCallResult(final Map<String, Object> values, final Map<String, List<?>> cursors,
			final List<List<?>> resultSets, final int undeclaredResultSets, final List<Long> updateCounts,
			final Converters converters, final String sourceIdentity) {
		this.values = Collections.unmodifiableMap(values);
		this.cursors = Collections.unmodifiableMap(new LinkedHashMap<>(cursors));
		this.resultSets = Collections.unmodifiableList(new ArrayList<>(resultSets));
		this.undeclaredResultSets = undeclaredResultSets;
		this.updateCounts = List.copyOf(updateCounts);
		this.converters = converters;
		this.sourceIdentity = sourceIdentity;
	}

	/**
	 * Executes the statement. Output parameters are read last, because several
	 * drivers provide them only after all results were consumed.
	 */
	static SqlCallResult execute(final CallableStatement statement, final List<BindParameter> binds,
			final Map<String, SqlCall.Output> outputs, final List<SqlCall.Rows<?>> declared,
			final Converters converters, final String identity) throws SQLException {
		return execute(statement, binds, outputs, declared, converters, identity, SqlappJdbcClient.DEFAULT_FETCH_SIZE);
	}

	static SqlCallResult execute(final CallableStatement statement, final List<BindParameter> binds,
			final Map<String, SqlCall.Output> outputs, final List<SqlCall.Rows<?>> declared,
			final Converters converters, final String identity, final int fetchSize) throws SQLException {
		final List<List<?>> resultSets = new ArrayList<>();
		final List<Long> updateCounts = new ArrayList<>();
		int undeclared = 0;
		boolean isResultSet = statement.execute();
		while (true) {
			if (isResultSet) {
				if (resultSets.size() < declared.size()) {
					resultSets.add(declared.get(resultSets.size()).read(statement.getResultSet(), converters, identity,
							fetchSize));
				} else {
					try (ResultSet ignored = statement.getResultSet()) {
						undeclared++;
					}
				}
			} else {
				final long count = updateCount(statement);
				if (count == -1) {
					break;
				}
				updateCounts.add(count);
			}
			isResultSet = statement.getMoreResults();
		}
		if (resultSets.size() < declared.size()) {
			throw new ResultMappingException("The call returned " + resultSets.size() + " result set(s), but "
					+ declared.size() + " are declared with resultSet(...)", identity, null);
		}
		final Map<String, Object> values = new LinkedHashMap<>();
		final Map<String, List<?>> cursors = new LinkedHashMap<>();
		int index = 1;
		for (final BindParameter bind : binds) {
			if (bind.getDirection() != ParameterDirection.Input) {
				final SqlCall.Output output = outputs.get(bind.getName());
				if (output != null && output.cursor() != null) {
					if (!(statement.getObject(index) instanceof final ResultSet cursor)) {
						throw new ResultMappingException("Output parameter '" + bind.getName() + "' returned no cursor",
								identity, null);
					}
					cursors.put(bind.getName(), output.cursor().read(cursor, converters, identity, fetchSize));
				} else {
					values.put(bind.getName(), read(statement, index, bind.getDataType()));
				}
			}
			index++;
		}
		return new SqlCallResult(values, cursors, resultSets, undeclared, updateCounts, converters, identity);
	}

	/**
	 * The current update count, or -1. It may be read only once per result, so the
	 * int variant is called only when the driver does not support the long one.
	 */
	private static long updateCount(final CallableStatement statement) throws SQLException {
		try {
			return statement.getLargeUpdateCount();
		} catch (final SQLFeatureNotSupportedException | UnsupportedOperationException | AbstractMethodError e) {
			return statement.getUpdateCount();
		}
	}

	/** Frees the driver resources of a large object, XML value or array. */
	@FunctionalInterface
	private interface Resource extends AutoCloseable {

		void free() throws SQLException;

		@Override
		default void close() throws SQLException {
			try {
				free();
			} catch (final SQLFeatureNotSupportedException | UnsupportedOperationException | AbstractMethodError e) {
				// The driver has nothing to free before the statement is closed.
			}
		}
	}

	/** Reads a value that stays valid after the connection is released. */
	private static Object read(final CallableStatement statement, final int index, final DataType type)
			throws SQLException {
		final Object value = statement.getObject(index);
		if (value == null || statement.wasNull()) {
			return null;
		}
		if (value instanceof final Clob clob) {
			try (Resource resource = clob::free) {
				return clob.getSubString(1, Math.toIntExact(clob.length()));
			}
		}
		if (value instanceof final Blob blob) {
			try (Resource resource = blob::free) {
				return blob.getBytes(1, Math.toIntExact(blob.length()));
			}
		}
		if (value instanceof final SQLXML xml) {
			try (Resource resource = xml::free) {
				return xml.getString();
			}
		}
		if (value instanceof final Array array) {
			try (Resource resource = array::free) {
				return array.getArray();
			}
		}
		if (type.getJdbcType() == JDBCType.TIMESTAMP && !value.getClass().getName().startsWith("java.")) {
			// A vendor class, for example of Oracle, which the converters do not know.
			return statement.getTimestamp(index);
		}
		return value;
	}

	/**
	 * The value of an output parameter, converted like a result column; null for
	 * SQL NULL.
	 *
	 * @throws IllegalArgumentException when the call has no such output parameter
	 * @throws ResultMappingException   when the value cannot be converted, or is
	 *                                  NULL and the type is primitive
	 */
	@SuppressWarnings("unchecked")
	public <T> T get(final String name, final Class<T> type) {
		Objects.requireNonNull(type, "type");
		if (!values.containsKey(name)) {
			throw new IllegalArgumentException("No output parameter '" + name + "'; the call has " + values.keySet()
					+ (cursors.isEmpty() ? "" : " and the cursors " + cursors.keySet()));
		}
		final Object value = values.get(name);
		if (value == null) {
			if (type.isPrimitive()) {
				throw new ResultMappingException("Output parameter '" + name + "' is SQL NULL but the requested type "
						+ type.getName() + " is primitive; use a wrapper type", sourceIdentity, null);
			}
			return null;
		}
		return (T) ResultMappingPlan.convert(converters, value, type, "output parameter '" + name + "'",
				sourceIdentity);
	}

	/**
	 * Output parameters by name, in the order of the call, as the driver returned
	 * them. Large objects are strings and byte arrays. Cursors are not included.
	 */
	public Map<String, Object> outputs() {
		return values;
	}

	/**
	 * The rows of a cursor declared with {@link SqlCall#outCursor}.
	 *
	 * @param rowType type of the rows
	 */
	public <T> List<T> cursor(final String name, final Class<T> rowType) {
		final List<?> rows = cursors.get(name);
		if (!cursors.containsKey(name)) {
			throw new IllegalArgumentException("No cursor '" + name + "'; the call has " + cursors.keySet());
		}
		if (rows == null) {
			throw new IllegalStateException(
					"Cursor '" + name + "' was processed by a callback; its rows were not retained");
		}
		return cast(rows, rowType);
	}

	/** The rows of the first declared result set. */
	public <T> List<T> rows(final Class<T> rowType) {
		return rows(0, rowType);
	}

	/**
	 * The rows of a result set declared with {@link SqlCall#resultSet}.
	 *
	 * @param index   zero-based position of the declaration
	 * @param rowType type of the rows
	 */
	public <T> List<T> rows(final int index, final Class<T> rowType) {
		if (index < 0 || index >= resultSets.size()) {
			throw new IllegalArgumentException(
					"No result set " + index + "; the call declares " + resultSets.size() + " with resultSet(...)");
		}
		if (resultSets.get(index) == null) {
			throw new IllegalStateException(
					"Result set " + index + " was processed by a callback; its rows were not retained");
		}
		return cast(resultSets.get(index), rowType);
	}

	/**
	 * Zero-based result-set declaration indexes whose callbacks completed. A raw
	 * handler may have returned early; this does not imply all rows were consumed.
	 */
	public Set<Integer> processedResultSets() {
		final Set<Integer> processed = new LinkedHashSet<>();
		for (int i = 0; i < resultSets.size(); i++) {
			if (resultSets.get(i) == null) {
				processed.add(i);
			}
		}
		return Collections.unmodifiableSet(processed);
	}

	/** OUT cursor names whose callbacks completed, including early returns. */
	public Set<String> processedCursors() {
		final Set<String> processed = new LinkedHashSet<>();
		cursors.forEach((name, rows) -> {
			if (rows == null) {
				processed.add(name);
			}
		});
		return Collections.unmodifiableSet(processed);
	}

	/** Number of result sets after the declared ones; their rows were not read. */
	public int undeclaredResultSets() {
		return undeclaredResultSets;
	}

	/**
	 * Update counts in the order of execution, as the driver reports them. Drivers
	 * differ: some report none, or one for the call itself. A driver without
	 * {@link java.sql.Statement#getLargeUpdateCount()} reports counts within the
	 * int range only.
	 */
	public List<Long> updateCounts() {
		return updateCounts;
	}

	@SuppressWarnings("unchecked")
	private static <T> List<T> cast(final List<?> rows, final Class<T> rowType) {
		final Class<?> boxed = ResultMappingPlan.box(Objects.requireNonNull(rowType, "rowType"));
		final List<T> result = new ArrayList<>(rows.size());
		for (final Object row : rows) {
			result.add((T) boxed.cast(row));
		}
		return result;
	}
}
