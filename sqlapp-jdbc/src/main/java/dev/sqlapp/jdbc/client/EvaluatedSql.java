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

package dev.sqlapp.jdbc.client;

import java.io.Closeable;
import java.io.IOException;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.jdbc.sql.BindParameter;
import dev.sqlapp.jdbc.sql.BindParameterHolder;
import dev.sqlapp.jdbc.sql.JdbcHandlerUtils;
import dev.sqlapp.jdbc.sql.ParameterDirection;
import dev.sqlapp.jdbc.sql.SqlEvaluationOptions;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;
import dev.sqlapp.jdbc.sql.SqlRegistry;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * One evaluation of a template for one terminal call. Owns evaluated bind
 * resources until closed.
 */
final class EvaluatedSql implements AutoCloseable {

	private final String sourceIdentity;
	private final Dialect dialect;
	private final SqlParameterCollection parameters;
	/** Streams and readers that parameter suppliers created for this call. */
	private final List<Closeable> supplied;
	private String sql;

	private EvaluatedSql(final String sourceIdentity, final Dialect dialect, final SqlParameterCollection parameters,
			final List<Closeable> supplied) {
		this.supplied = supplied;
		this.sourceIdentity = sourceIdentity;
		this.dialect = dialect;
		this.parameters = parameters;
		this.sql = parameters.getSql();
	}

	/**
	 * Calls the parameter suppliers and evaluates the template. A resource that a
	 * supplier creates belongs to the result, or is closed here on failure, even
	 * when the template does not use it.
	 */
	static EvaluatedSql evaluate(final SqlNode node, final Map<String, Object> parameters, final String sourceIdentity,
			final Dialect dialect, final SqlRegistry includeRegistry) {
		return evaluate(node, parameters, null, sourceIdentity, dialect, includeRegistry);
	}

	/**
	 * Evaluates the template of a stored procedure call. An output parameter needs
	 * no value. Directions come from the template or from {@code outputs}, which
	 * takes precedence.
	 */
	static EvaluatedSql evaluateCall(final SqlNode node, final Map<String, Object> parameters,
			final Map<String, SqlCall.Output> outputs, final String sourceIdentity, final Dialect dialect,
			final SqlRegistry includeRegistry) {
		return evaluate(node, parameters, outputs, sourceIdentity, dialect, includeRegistry);
	}

	/** @param outputs declared output parameters of a call, or null for no call */
	private static EvaluatedSql evaluate(final SqlNode node, final Map<String, Object> parameters,
			final Map<String, SqlCall.Output> outputs, final String sourceIdentity, final Dialect dialect,
			final SqlRegistry includeRegistry) {
		final List<Closeable> supplied = new ArrayList<>();
		try {
			final Map<String, Object> values = new LinkedHashMap<>();
			parameters.forEach((name, value) -> {
				if (value instanceof final SqlStatement.ParameterSupplier supplier) {
					final Object created = supplier.supplier().get();
					if (created instanceof final Closeable closeable) {
						supplied.add(closeable);
					}
					values.put(name, created);
				} else {
					values.put(name, value);
				}
			});
			return evaluate(node, values, outputs, supplied, sourceIdentity, dialect, includeRegistry);
		} catch (final RuntimeException | Error e) {
			final IOException cleanup = closeAll(supplied);
			if (cleanup != null) {
				e.addSuppressed(cleanup);
			}
			throw e;
		}
	}

	/** SQL that was evaluated elsewhere, without resources to close. */
	static EvaluatedSql of(final SqlParameterCollection parameters, final String sourceIdentity,
			final Dialect dialect) {
		return new EvaluatedSql(sourceIdentity, dialect, parameters, List.of());
	}

	private static EvaluatedSql evaluate(final SqlNode node, final Map<String, Object> values,
			final Map<String, SqlCall.Output> outputs, final List<Closeable> supplied, final String sourceIdentity,
			final Dialect dialect, final SqlRegistry includeRegistry) {
		final TrackingParametersContext context = new TrackingParametersContext();
		context.putAll(values);
		final SqlParameterCollection parameters;
		try {
			parameters = node.eval(context, SqlEvaluationOptions.of(dialect, includeRegistry));
		} catch (final RuntimeException e) {
			// A list that was not supplied fails as an empty one; name the real cause.
			if (outputs != null) {
				context.getMissing().removeAll(outputs.keySet());
			}
			requireSupplied(context, sourceIdentity);
			throw new SqlTemplateException("Cannot evaluate the SQL template: " + e.getMessage(), sourceIdentity, e);
		}
		final EvaluatedSql evaluated = new EvaluatedSql(sourceIdentity, dialect, parameters, supplied);
		if (outputs != null) {
			context.getMissing().removeAll(evaluated.applyOutputs(outputs));
		}
		requireSupplied(context, sourceIdentity);
		return evaluated;
	}

	private static void requireSupplied(final TrackingParametersContext context, final String sourceIdentity) {
		if (!context.getMissing().isEmpty()) {
			final List<String> missing = List.copyOf(context.getMissing());
			throw new SqlTemplateException(
					"Missing SQL parameter(s) " + missing + "; supply them with param(name, value) (null is allowed)",
					sourceIdentity, missing);
		}
	}

	/**
	 * Sets the declared directions and types on the binds and checks every output
	 * parameter. Returns the names that need no input value.
	 */
	private Set<String> applyOutputs(final Map<String, SqlCall.Output> outputs) {
		final Set<String> found = new LinkedHashSet<>();
		final Set<String> withoutInput = new LinkedHashSet<>();
		for (final BindParameter bind : flatBinds()) {
			final SqlCall.Output output = outputs.get(bind.getName());
			if (output != null) {
				bind.setDirection(output.direction());
				bind.setDataType(output.type());
			}
			if (bind.getDirection() == ParameterDirection.Input) {
				continue;
			}
			if (!found.add(bind.getName())) {
				throw new SqlTemplateException(
						"Output parameter '" + bind.getName() + "' is used more than once in the call", sourceIdentity,
						(Throwable) null);
			}
			if (bind.getDataType() == null && (output == null || output.cursor() == null)) {
				throw new SqlTemplateException(
						"Output parameter '" + bind.getName() + "' has no type; declare it with"
								+ " outParam(name, type) or with ;type=... in the template",
						sourceIdentity, (Throwable) null);
			}
			if (bind.getDirection() == ParameterDirection.Output) {
				withoutInput.add(bind.getName());
			}
		}
		final Set<String> unused = new LinkedHashSet<>(outputs.keySet());
		unused.removeAll(found);
		if (!unused.isEmpty()) {
			throw new SqlTemplateException("The call does not use the output parameter(s) " + unused, sourceIdentity,
					(Throwable) null);
		}
		return withoutInput;
	}

	private static IOException closeAll(final List<Closeable> resources) {
		IOException failure = null;
		for (final Closeable resource : resources) {
			try {
				resource.close();
			} catch (final IOException | RuntimeException e) {
				if (failure == null) {
					failure = e instanceof final IOException io ? io : new IOException(e);
				} else {
					failure.addSuppressed(e);
				}
			}
		}
		return failure;
	}

	String sourceIdentity() {
		return sourceIdentity;
	}

	Dialect dialect() {
		return dialect;
	}

	String sql() {
		return sql;
	}

	void replaceSql(final String replacement) {
		this.sql = replacement;
		parameters.setSql(new StringBuilder(replacement));
	}

	/** Logs the SQL that is about to run. */
	void log(final SqlLog log) {
		log.statement(sourceIdentity, sql, () -> describeBinds(true));
	}

	/** The client failure for an exception of this statement, with its SQL. */
	RuntimeException failure(final Exception e) {
		return SqlappJdbcException.withSql(SqlappJdbcClient.translate("JDBC operation failed", e, sourceIdentity), sql);
	}

	List<BindParameter> flatBinds() {
		return flatBinds(parameters);
	}

	private static List<BindParameter> flatBinds(final SqlParameterCollection parameters) {
		final List<BindParameter> result = new ArrayList<>();
		for (final BindParameterHolder holder : parameters.getBindParameters()) {
			holder.stream().forEach(result::add);
		}
		return result;
	}

	List<PreparedBind> describeBinds(final boolean includeValues) {
		return describeBinds(parameters, includeValues);
	}

	static List<PreparedBind> describeBinds(final SqlParameterCollection parameters, final boolean includeValues) {
		final List<PreparedBind> result = new ArrayList<>();
		int ordinal = 1;
		for (final BindParameter bind : flatBinds(parameters)) {
			result.add(new PreparedBind(ordinal++, bind.getName(),
					bind.getDataType() == null ? null : bind.getDataType().name(),
					includeValues ? String.valueOf(bind.getValue()) : PreparedBind.REDACTED));
		}
		return result;
	}

	/**
	 * Prepares a forward-only, read-only statement and binds parameters.
	 */
	PreparedStatement prepareQuery(final Connection connection, final Integer fetchSize, final Integer queryTimeout)
			throws SQLException {
		return bind(connection.prepareStatement(sql, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY),
				fetchSize, queryTimeout);
	}

	/** Prepares a statement that returns no rows and binds parameters. */
	PreparedStatement prepareUpdate(final Connection connection, final Integer queryTimeout) throws SQLException {
		return bind(connection.prepareStatement(sql), null, queryTimeout);
	}

	/** Prepares an update requesting generated keys. */
	PreparedStatement prepareKeys(final Connection connection, final Integer timeout, final String[] columns)
			throws SQLException {
		return bind(columns.length == 0 ? connection.prepareStatement(sql, java.sql.Statement.RETURN_GENERATED_KEYS)
				: connection.prepareStatement(sql, columns), null, timeout);
	}

	/** Binds another input of a batch without releasing its evaluated resources. */
	void bindUpdate(final PreparedStatement statement) throws SQLException {
		statement.clearParameters();
		JdbcHandlerUtils.setBind(statement, dialect, parameters);
	}

	/** Prepares a call, registers its output parameters and binds the others. */
	CallableStatement prepareCall(final Connection connection, final Map<String, SqlCall.Output> outputs,
			final Integer queryTimeout, final Integer fetchSize) throws SQLException {
		final CallableStatement statement = connection.prepareCall(sql);
		try {
			if (fetchSize != null) {
				statement.setFetchSize(fetchSize);
			}
			if (queryTimeout != null) {
				statement.setQueryTimeout(queryTimeout);
			}
			int index = 1;
			for (final BindParameter bind : flatBinds()) {
				if (bind.getDirection() != ParameterDirection.Input) {
					final SqlCall.Output output = outputs.get(bind.getName());
					if (output != null && output.cursor() != null) {
						statement.registerOutParameter(index, Types.REF_CURSOR);
					} else {
						JdbcHandlerUtils.registerOutParameter(statement, bind, index);
					}
				}
				if (bind.getDirection() != ParameterDirection.Output) {
					JdbcHandlerUtils.setParameters(statement, dialect, bind, index);
				}
				index++;
			}
			return statement;
		} catch (SQLException | RuntimeException | Error e) {
			try {
				statement.close();
			} catch (final SQLException suppressed) {
				e.addSuppressed(suppressed);
			}
			throw e;
		}
	}

	private PreparedStatement bind(final PreparedStatement statement, final Integer fetchSize,
			final Integer queryTimeout) throws SQLException {
		try {
			if (fetchSize != null) {
				statement.setFetchSize(fetchSize);
			}
			if (queryTimeout != null) {
				statement.setQueryTimeout(queryTimeout);
			}
			JdbcHandlerUtils.setBind(statement, dialect, parameters);
			return statement;
		} catch (SQLException | RuntimeException | Error e) {
			try {
				statement.close();
			} catch (final SQLException suppressed) {
				e.addSuppressed(suppressed);
			}
			throw e;
		}
	}

	@Override
	public void close() throws IOException {
		final IOException failure = closeAll(supplied);
		if (failure != null) {
			throw failure;
		}
	}
}
