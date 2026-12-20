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

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

import com.sqlapp.data.converter.Converters;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.jdbc.sql.ParameterDirection;

/**
 * Execution-local builder of a stored procedure or function call; see
 * {@link SqlappJdbcClient#call(String)}. Not thread-safe.
 * <p>
 * Every parameter of the call is a bind comment of the template. Input values are
 * set as for {@link SqlStatement}; output parameters are declared with
 * {@link #outParam}, {@link #inOutParam} or {@link #outCursor}, or in the
 * template, for example
 * <code>&#47;*id;type=BIGINT;direction=Output*&#47;0</code>.
 * </p>
 */
public final class SqlCall {

	private final SqlappJdbcClient client;
	private final SqlSource source;
	private final Map<String, Object> parameters = new LinkedHashMap<>();
	private final Map<String, Output> outputs = new LinkedHashMap<>();
	private final List<Rows<?>> resultSets = new ArrayList<>();
	private Integer queryTimeout;

	SqlCall(final SqlappJdbcClient client, final SqlSource source) {
		this.client = client;
		this.source = source;
	}

	/** A declared output parameter; the type is null for a cursor. */
	record Output(ParameterDirection direction, DataType type, Rows<?> cursor) {
	}

	/** How the rows of a result set or cursor are mapped. */
	record Rows<T>(ResultTypeMetadata metadata, RowMapper<T> mapper) {

		/** Reads every row and closes the result set. */
		List<T> read(final ResultSet resultSet, final Converters converters, final String identity)
				throws SQLException {
			try (resultSet) {
				resultSet.setFetchSize(SqlappJdbcClient.DEFAULT_FETCH_SIZE);
				final RowMapper<T> rowMapper = mapper != null ? mapper
						: ResultMappingPlan.create(metadata, resultSet.getMetaData(), Map.of(), Set.of(), converters,
								identity);
				final List<T> rows = new ArrayList<>();
				while (resultSet.next()) {
					rows.add(rowMapper.mapRow(resultSet, rows.size()));
				}
				return rows;
			}
		}
	}

	/** Sets an input parameter; see {@link SqlStatement#param(String, Object)}. */
	public SqlCall param(final String name, final Object value) {
		final Object checked = SqlStatement.requireReplayable(name, value);
		requireNoOutput(name);
		parameters.put(name, checked);
		return this;
	}

	/** Sets several input parameters. */
	public SqlCall params(final Map<String, ?> values) {
		Objects.requireNonNull(values, "values");
		values.forEach(this::param);
		return this;
	}

	/**
	 * Sets an input parameter evaluated once per call; see
	 * {@link SqlStatement#paramSupplier(String, Supplier)}.
	 */
	public SqlCall paramSupplier(final String name, final Supplier<?> supplier) {
		Objects.requireNonNull(name, "name");
		requireNoOutput(name);
		parameters.put(name, new SqlStatement.ParameterSupplier(Objects.requireNonNull(supplier, "supplier")));
		return this;
	}

	/**
	 * Declares an output parameter, also for the return value of a function. Some
	 * drivers, such as pgjdbc, require exactly the type that the routine declares.
	 */
	public SqlCall outParam(final String name, final DataType type) {
		Objects.requireNonNull(type, "type");
		return output(name, new Output(ParameterDirection.Output, type, null));
	}

	/** Declares a parameter that is both input and output; null is a value. */
	public SqlCall inOutParam(final String name, final Object value, final DataType type) {
		Objects.requireNonNull(type, "type");
		final Object checked = SqlStatement.requireReplayable(name, value);
		output(name, new Output(ParameterDirection.Inout, type, null));
		parameters.put(name, checked);
		return this;
	}

	/**
	 * Declares an output parameter that is a cursor, such as {@code SYS_REFCURSOR}
	 * of Oracle or {@code refcursor} of PostgreSQL. Its rows are mapped to the type
	 * like those of {@link SqlStatement#query(Class)}; read them with
	 * {@link SqlCallResult#cursor(String, Class)}.
	 */
	public <T> SqlCall outCursor(final String name, final Class<T> rowType) {
		return output(name, new Output(ParameterDirection.Output, null, rows(rowType)));
	}

	/** {@link #outCursor(String, Class)} with a custom row mapper. */
	public <T> SqlCall outCursor(final String name, final RowMapper<T> mapper) {
		return output(name, new Output(ParameterDirection.Output, null, rows(mapper)));
	}

	/**
	 * Declares the next result set that the call returns, in the order of execution.
	 * Read its rows with {@link SqlCallResult#rows(int, Class)}. The call fails when
	 * it returns fewer result sets than declared.
	 */
	public <T> SqlCall resultSet(final Class<T> rowType) {
		resultSets.add(rows(rowType));
		return this;
	}

	/** {@link #resultSet(Class)} with a custom row mapper. */
	public <T> SqlCall resultSet(final RowMapper<T> mapper) {
		resultSets.add(rows(mapper));
		return this;
	}

	/** JDBC statement timeout in seconds. */
	public SqlCall queryTimeout(final int seconds) {
		if (seconds < 0) {
			throw new IllegalArgumentException("queryTimeout must not be negative: " + seconds);
		}
		this.queryTimeout = seconds;
		return this;
	}

	/**
	 * Runs the call and reads all its results before returning. A call can write, so
	 * its transaction is that of {@link SqlStatement#update()}: on a data source
	 * client it commits on success and rolls back on failure, otherwise it takes part
	 * in the current transaction.
	 *
	 * @throws WriteException         when the call or its transaction fails
	 * @throws SqlTemplateException   when a parameter is missing or an output
	 *                                parameter is not used exactly once
	 * @throws ResultMappingException when a declared result set or cursor is missing
	 *                                or cannot be mapped
	 */
	public SqlCallResult execute() {
		return client.call(source, SqlStatement.snapshot(parameters), new LinkedHashMap<>(outputs),
				List.copyOf(resultSets), queryTimeout);
	}

	private <T> Rows<T> rows(final Class<T> rowType) {
		return new Rows<>(client.metadata(Objects.requireNonNull(rowType, "rowType")), null);
	}

	private static <T> Rows<T> rows(final RowMapper<T> mapper) {
		return new Rows<>(null, Objects.requireNonNull(mapper, "mapper"));
	}

	private SqlCall output(final String name, final Output output) {
		Objects.requireNonNull(name, "name");
		requireNoOutput(name);
		if (parameters.containsKey(name)) {
			throw new IllegalArgumentException("Parameter '" + name
					+ "' already has an input value; use inOutParam(name, value, type) for an INOUT parameter");
		}
		outputs.put(name, output);
		return this;
	}

	private void requireNoOutput(final String name) {
		if (outputs.containsKey(name)) {
			throw new IllegalArgumentException("Parameter '" + name + "' is already declared as an output parameter;"
					+ " use inOutParam(name, value, type) for an INOUT parameter");
		}
	}
}
