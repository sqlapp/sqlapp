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
import java.util.function.Consumer;
import java.util.function.Supplier;

import com.sqlapp.data.converter.Converters;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.jdbc.sql.ParameterDirection;

/**
 * Execution-local builder of a stored procedure or function call; see
 * {@link SqlappJdbcClient#call(String)}. Not thread-safe.
 * <p>
 * Every parameter of the call is a bind comment of the template. Input values
 * are set as for {@link SqlStatement}; output parameters are declared with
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
	private Integer fetchSize;

	SqlCall(final SqlappJdbcClient client, final SqlSource source) {
		this.client = client;
		this.source = source;
	}

	/** A declared output parameter; the type is null for a cursor. */
	record Output(ParameterDirection direction, DataType type, Rows<?> cursor) {
	}

	/** How the rows of a result set or cursor are mapped. */
	record Rows<T>(ResultTypeMetadata metadata, RowMapper<T> mapper, Consumer<? super T> consumer,
			ResultSetConsumer handler) {

		/**
		 * Reads or processes the result and closes it. Null marks callback processing.
		 */
		List<T> read(final ResultSet resultSet, final Converters converters, final String identity, final int fetchSize)
				throws SQLException {
			try (resultSet) {
				resultSet.setFetchSize(fetchSize);
				if (handler != null) {
					handler.accept(resultSet);
					return null;
				}
				final RowMapper<T> rowMapper = mapper != null ? mapper
						: ResultMappingPlan.create(metadata, resultSet.getMetaData(), Map.of(), Set.of(), converters,
								identity);
				if (consumer != null) {
					int rowNumber = 0;
					while (resultSet.next()) {
						consumer.accept(rowMapper.mapRow(resultSet, rowNumber++));
					}
					return null;
				}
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

	/**
	 * Sets named parameters from a Map, record, JavaBean getters or public instance
	 * fields. Values (including null) are read now; getters take precedence over
	 * fields, and later parameter calls replace earlier values. Property names are
	 * used verbatim, without entity annotations or recursive expansion.
	 */
	public SqlCall param(final Object values) {
		return params(NamedParameters.read(values));
	}

	/** Sets named parameters from an object; see {@link #param(Object)}. */
	public SqlCall params(final Object values) {
		return param(values);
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
	 * Declares the next result set that the call returns, in the order of
	 * execution. Read its rows with {@link SqlCallResult#rows(int, Class)}. The
	 * call fails when it returns fewer result sets than declared.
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

	/**
	 * Processes rows of the next result set synchronously, without retaining them.
	 * Mapping is the same as for {@link #resultSet(Class)}. The callback must not
	 * use the call's connection for another statement. An exception fails the call.
	 */
	public <T> SqlCall resultSet(final Class<T> rowType, final Consumer<? super T> consumer) {
		resultSets.add(consuming(rows(rowType), consumer));
		return this;
	}

	/**
	 * Processes the next result set with a custom mapper and a per-row callback.
	 */
	public <T> SqlCall resultSet(final RowMapper<T> mapper, final Consumer<? super T> consumer) {
		resultSets.add(consuming(rows(mapper), consumer));
		return this;
	}

	/**
	 * Processes the next result set directly, without retaining rows. The handler
	 * advances the cursor itself and may return early. Called also for no rows.
	 */
	public SqlCall resultSet(final ResultSetConsumer handler) {
		resultSets.add(handling(handler));
		return this;
	}

	/** Processes an OUT cursor row by row without retaining its rows. */
	public <T> SqlCall outCursor(final String name, final Class<T> rowType, final Consumer<? super T> consumer) {
		return output(name, new Output(ParameterDirection.Output, null, consuming(rows(rowType), consumer)));
	}

	/** Processes an OUT cursor using a custom mapper and a per-row callback. */
	public <T> SqlCall outCursor(final String name, final RowMapper<T> mapper, final Consumer<? super T> consumer) {
		return output(name, new Output(ParameterDirection.Output, null, consuming(rows(mapper), consumer)));
	}

	/** Processes an OUT cursor directly; the handler advances the cursor itself. */
	public SqlCall outCursor(final String name, final ResultSetConsumer handler) {
		return output(name, new Output(ParameterDirection.Output, null, handling(handler)));
	}

	/**
	 * Positive driver fetch-size hint. When set, applies to the statement before
	 * execution and to each returned result set/cursor. Does not guarantee
	 * server-side streaming; drivers may buffer complete results.
	 */
	public SqlCall fetchSize(final int rows) {
		if (rows <= 0) {
			throw new IllegalArgumentException("fetchSize must be positive: " + rows);
		}
		this.fetchSize = rows;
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
	 * Runs the call and reads or processes its results before returning. A call can
	 * write, so its transaction is that of {@link SqlStatement#update()}: on a data
	 * source client it commits on success and rolls back on failure, otherwise it
	 * takes part in the current transaction.
	 *
	 * @throws WriteException         when the call or its transaction fails
	 * @throws SqlTemplateException   when a parameter is missing or an output
	 *                                parameter is not used exactly once
	 * @throws ResultMappingException when a declared result set or cursor is
	 *                                missing or cannot be mapped
	 */
	public SqlCallResult execute() {
		return client.call(source, SqlStatement.snapshot(parameters), new LinkedHashMap<>(outputs),
				List.copyOf(resultSets), queryTimeout, fetchSize);
	}

	private <T> Rows<T> rows(final Class<T> rowType) {
		return new Rows<>(client.metadata(Objects.requireNonNull(rowType, "rowType")), null, null, null);
	}

	private static <T> Rows<T> rows(final RowMapper<T> mapper) {
		return new Rows<>(null, Objects.requireNonNull(mapper, "mapper"), null, null);
	}

	private static <T> Rows<T> consuming(final Rows<T> rows, final Consumer<? super T> consumer) {
		return new Rows<>(rows.metadata(), rows.mapper(), Objects.requireNonNull(consumer, "consumer"), null);
	}

	private static Rows<Object> handling(final ResultSetConsumer handler) {
		return new Rows<>(null, null, null, Objects.requireNonNull(handler, "handler"));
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
