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

import java.io.InputStream;
import java.io.Reader;
import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Execution-local builder of SQL, parameters and fetch options. Not
 * thread-safe. {@link #query(Class)} freezes the current state into an
 * immutable, reusable {@link SqlQuery}; later builder changes do not affect it.
 */
public final class SqlStatement {

	private final SqlappJdbcClient client;
	private final SqlSource source;
	private final Map<String, Object> parameters = new LinkedHashMap<>();
	private final Map<String, String> columnMappings = new LinkedHashMap<>();
	private final Set<String> excludedProperties = new LinkedHashSet<>();
	private boolean ignoreMissingProperties;
	private Integer fetchSize;
	private Integer queryTimeout;
	private StreamingMode streamingMode = StreamingMode.DEFAULT;

	SqlStatement(final SqlappJdbcClient client, final SqlSource source) {
		this.client = client;
		this.source = source;
	}

	/**
	 * Sets a bind parameter. Null is a supplied value. Collections, maps and arrays
	 * are copied when the query is defined. Input streams and readers are not
	 * replayable: supply them with {@link #paramSupplier(String, Supplier)}.
	 */
	public SqlStatement param(final String name, final Object value) {
		parameters.put(name, requireReplayable(name, value));
		return this;
	}

	/** Refuses a parameter value that only a supplier can provide. */
	static Object requireReplayable(final String name, final Object value) {
		Objects.requireNonNull(name, "name");
		if (value instanceof InputStream || value instanceof Reader) {
			throw new IllegalArgumentException("Parameter '" + name + "' is a " + value.getClass().getSimpleName()
					+ ", which can be consumed only once; use paramSupplier(name, supplier) to create a fresh"
					+ " stream for each execution");
		}
		if (value instanceof Supplier) {
			throw new IllegalArgumentException("Parameter '" + name
					+ "' is a Supplier; use paramSupplier(name, supplier) to evaluate it per call");
		}
		return value;
	}

	/**
	 * Sets named parameters from a Map, record, JavaBean getters or public instance
	 * fields. Values (including null) are read now; getters take precedence over
	 * fields, and later parameter calls replace earlier values. Property names are
	 * used verbatim, without entity annotations or recursive expansion.
	 */
	public SqlStatement param(final Object values) {
		return params(NamedParameters.read(values));
	}

	/** Sets named parameters from an object; see {@link #param(Object)}. */
	public SqlStatement params(final Object values) {
		return param(values);
	}

	/** Sets several bind parameters; see {@link #param(String, Object)}. */
	public SqlStatement params(final Map<String, ?> values) {
		Objects.requireNonNull(values, "values");
		values.forEach(this::param);
		return this;
	}

	/**
	 * Sets a parameter evaluated once per terminal call, for example a fresh input
	 * stream or a time-dependent value.
	 */
	public SqlStatement paramSupplier(final String name, final Supplier<?> supplier) {
		Objects.requireNonNull(name, "name");
		parameters.put(name, new ParameterSupplier(Objects.requireNonNull(supplier, "supplier")));
		return this;
	}

	/**
	 * Driver fetch hint in rows; a hint, not a row limit. {@link SqlQuery#list()}
	 * and {@link SqlQuery#stream()} default to
	 * {@value SqlappJdbcClient#DEFAULT_FETCH_SIZE}; other reads use the driver
	 * default unless set.
	 */
	public SqlStatement fetchSize(final int rows) {
		if (rows <= 0) {
			throw new IllegalArgumentException("fetchSize must be positive: " + rows
					+ ". Driver-specific sentinels are selected with streamingMode(...)");
		}
		this.fetchSize = rows;
		return this;
	}

	/** JDBC statement timeout in seconds, for queries and {@link #update()}. */
	public SqlStatement queryTimeout(final int seconds) {
		if (seconds < 0) {
			throw new IllegalArgumentException("queryTimeout must not be negative: " + seconds);
		}
		this.queryTimeout = seconds;
		return this;
	}

	/** Driver retrieval mode for {@link SqlQuery#stream()}. */
	public SqlStatement streamingMode(final StreamingMode mode) {
		this.streamingMode = Objects.requireNonNull(mode, "mode");
		return this;
	}

	/**
	 * Maps a result column label to a property or record component explicitly.
	 * Explicit mappings take precedence over naming conventions.
	 */
	public SqlStatement mapColumn(final String columnLabel, final String propertyName) {
		columnMappings.put(Objects.requireNonNull(columnLabel, "columnLabel"),
				Objects.requireNonNull(propertyName, "propertyName"));
		return this;
	}

	/**
	 * Excludes a writable property from result mapping, so it needs no column.
	 * Properties with {@link DbTransient} or {@link DbChildren} need none anyway.
	 * Record components cannot be excluded.
	 */
	public SqlStatement excludeProperty(final String propertyName) {
		excludedProperties.add(Objects.requireNonNull(propertyName, "propertyName"));
		return this;
	}

	/**
	 * Allows a bean query to omit writable properties (false by default). Missing
	 * properties are left at their constructor/field initializer values; setters
	 * are not called. Records and scalars do not support this option. SQL NULL for
	 * a primitive and invalid or ambiguous mappings still fail.
	 */
	public SqlStatement ignoreMissingProperties(final boolean ignore) {
		this.ignoreMissingProperties = ignore;
		return this;
	}

	/**
	 * Freezes a reusable query that maps rows to {@code type}: a scalar type
	 * (single column), a record, or a class with a no-argument constructor. Column
	 * names come from the registered mapping of the type or from {@link DbColumn},
	 * then from the naming conventions.
	 */
	public <T> SqlQuery<T> query(final Class<T> type) {
		Objects.requireNonNull(type, "type");
		final ResultTypeMetadata metadata = client.metadata(type);
		if (ignoreMissingProperties && metadata.kind() != ResultTypeMetadata.Kind.BEAN) {
			throw new IllegalStateException("ignoreMissingProperties requires a bean result type;"
					+ " use a projection record or a RowMapper for partial record results");
		}
		return new SqlQuery<>(client, source, null, snapshot(), fetchSize, queryTimeout, streamingMode, metadata, null,
				Map.copyOf(columnMappings), Set.copyOf(excludedProperties), ignoreMissingProperties);
	}

	/**
	 * Queries maps keyed by exact JDBC column labels in column order. Labels must
	 * be unique ignoring case; use SQL aliases for joins. SQL NULL remains null.
	 * Blob/Clob/SQLXML/Array values are materialized before resources close; other
	 * values retain the driver's Java types. Maps are unmodifiable.
	 */
	public SqlQuery<Map<String, Object>> query() {
		requireNoPropertyMapping();
		return new SqlQuery<>(client, source, null, snapshot(), fetchSize, queryTimeout, streamingMode, null, null,
				Map.of(), Set.of(), false);
	}

	/**
	 * Processes the entire result set within the managed connection lifetime. The
	 * callback advances the cursor itself, including for empty results. Fetch size
	 * is a driver hint; this does not guarantee server-side streaming.
	 */
	public <T> T extract(final ResultSetExtractor<T> extractor) {
		Objects.requireNonNull(extractor, "extractor");
		requireNoPropertyMapping();
		if (streamingMode != StreamingMode.DEFAULT) {
			throw new IllegalStateException("streamingMode applies to query(...).stream(), not to extract(...)");
		}
		return query((rs, row) -> null).extract(extractor);
	}

	private void requireNoPropertyMapping() {
		if (!columnMappings.isEmpty() || !excludedProperties.isEmpty() || ignoreMissingProperties) {
			throw new IllegalStateException(
					"mapColumn/excludeProperty/ignoreMissingProperties require a typed bean query");
		}
	}

	/** Freezes a reusable query that maps rows with a custom mapper. */
	public <T> SqlQuery<T> query(final RowMapper<T> mapper) {
		Objects.requireNonNull(mapper, "mapper");
		if (!columnMappings.isEmpty() || !excludedProperties.isEmpty() || ignoreMissingProperties) {
			throw new IllegalStateException(
					"mapColumn/excludeProperty/ignoreMissingProperties do not apply to a custom RowMapper");
		}
		return new SqlQuery<>(client, source, null, snapshot(), fetchSize, queryTimeout, streamingMode, null, mapper,
				Map.of(), Set.of(), false);
	}

	/**
	 * Runs the SQL as an INSERT, UPDATE, DELETE, MERGE or other statement that
	 * returns no rows. On a data source client it commits on success and rolls back
	 * on failure; inside {@link SqlappJdbcClient#inTransaction}, on a borrowed
	 * connection and with Spring it takes part in the current transaction. Any
	 * number of affected rows is a normal result.
	 *
	 * @return affected rows as the driver counts them;
	 *         {@link java.sql.Statement#SUCCESS_NO_INFO} when it does not know
	 * @throws WriteException when the statement or its transaction fails
	 */
	public long update() {
		requireWriteOptions();
		return client.update(source, snapshot(), queryTimeout);
	}

	/**
	 * Executes one update and returns all generated key rows as reported by JDBC.
	 * Without column names, requests RETURN_GENERATED_KEYS; explicit column names
	 * use the JDBC column-name overload. Support and returned keys depend on the
	 * driver. Uses the same transaction rules as {@link #update()}.
	 */
	public SqlUpdateResult updateAndReturnKeys(final String... keyColumns) {
		requireWriteOptions();
		Objects.requireNonNull(keyColumns, "keyColumns");
		final String[] columns = keyColumns.clone();
		final Set<String> seen = new LinkedHashSet<>();
		for (final String column : columns) {
			if (column == null || column.isBlank() || !seen.add(column)) {
				throw new IllegalArgumentException("Generated key column names must be non-blank and unique");
			}
		}
		return client.updateAndReturnKeys(source, snapshot(), queryTimeout, columns);
	}

	/** Executes parameter sets in order, in one transaction, in batches of 500. */
	public long[] batchUpdate(final Collection<? extends Map<String, ?>> rows) {
		return batchUpdate(rows, 500);
	}

	/**
	 * Executes parameter sets in bounded JDBC batches in one transaction. Per-row
	 * parameters override common parameters. Consecutive equal SQL shapes share a
	 * statement; dynamic SQL changes flush the batch. Drivers without batch support
	 * execute sequential updates. Counts retain JDBC SUCCESS_NO_INFO. Empty input
	 * executes nothing and acquires no connection.
	 * 
	 * @throws SqlBatchException for JDBC failures, with reported partial counts
	 */
	public long[] batchUpdate(final Collection<? extends Map<String, ?>> rows, final int batchSize) {
		requireWriteOptions();
		Objects.requireNonNull(rows, "rows");
		if (batchSize <= 0) {
			throw new IllegalArgumentException("batchSize must be positive: " + batchSize);
		}
		final List<Map<String, Object>> inputs = new ArrayList<>(rows.size());
		for (final Map<String, ?> row : rows) {
			Objects.requireNonNull(row, "row");
			final Map<String, Object> values = new LinkedHashMap<>(parameters);
			row.forEach((name, value) -> values.put(name, requireReplayable(name, value)));
			inputs.add(snapshot(values));
		}
		return inputs.isEmpty() ? new long[0] : client.batchUpdate(source, inputs, queryTimeout, batchSize);
	}

	private void requireWriteOptions() {
		if (!columnMappings.isEmpty() || !excludedProperties.isEmpty() || ignoreMissingProperties || fetchSize != null
				|| streamingMode != StreamingMode.DEFAULT) {
			throw new IllegalStateException(
					"mapColumn, excludeProperty, ignoreMissingProperties, fetchSize and streamingMode apply to query(...), not to writes");
		}
	}

	/**
	 * Evaluates the template without executing it. Values are redacted.
	 */
	public PreparedSql prepare() {
		return prepare(false);
	}

	/**
	 * Evaluates the template without executing it.
	 *
	 * @param includeValues true to include bind values as text
	 */
	public PreparedSql prepare(final boolean includeValues) {
		return new SqlQuery<Object>(client, source, null, snapshot(), fetchSize, queryTimeout, streamingMode, null,
				(rs, row) -> null, Map.of(), Set.of(), false).prepare(includeValues);
	}

	private Map<String, Object> snapshot() {
		return snapshot(parameters);
	}

	static Map<String, Object> snapshot(final Map<String, Object> parameters) {
		final Map<String, Object> copy = new LinkedHashMap<>();
		parameters.forEach((name, value) -> copy.put(name, copyValue(value)));
		return Collections.unmodifiableMap(copy);
	}

	static Object copyValue(final Object value) {
		if (value instanceof List<?> list) {
			return Collections.unmodifiableList(new ArrayList<>(list));
		}
		if (value instanceof Set<?> set) {
			return Collections.unmodifiableSet(new LinkedHashSet<>(set));
		}
		if (value instanceof Collection<?> collection) {
			return Collections.unmodifiableList(new ArrayList<>(collection));
		}
		if (value instanceof Map<?, ?> map) {
			return Collections.unmodifiableMap(new LinkedHashMap<>(map));
		}
		if (value != null && value.getClass().isArray()) {
			final int length = Array.getLength(value);
			final Object copy = Array.newInstance(value.getClass().getComponentType(), length);
			System.arraycopy(value, 0, copy, 0, length);
			return copy;
		}
		return value;
	}

	/** Marker for per-call parameter values. */
	record ParameterSupplier(Supplier<?> supplier) {
	}
}
