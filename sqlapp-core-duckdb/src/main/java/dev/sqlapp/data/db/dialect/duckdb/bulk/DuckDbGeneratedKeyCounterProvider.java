/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.duckdb.bulk;

import java.math.BigInteger;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.defaultvalue.DefaultExpression;
import dev.sqlapp.data.db.dialect.duckdb.DuckDb;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.GeneratedKeyCounterProvider;

/**
 * Sequences of DuckDB, and columns whose DEFAULT is {@code nextval('seq')};
 * DuckDB has no identity columns. DuckDB 2.0+ moves a sequence with
 * {@code setval}. Earlier versions can neither set nor restart one, so the values
 * up to the next one are taken with {@code nextval}.
 */
public class DuckDbGeneratedKeyCounterProvider implements GeneratedKeyCounterProvider {

	/** More values than this are not taken one by one; 100 million take seconds. */
	static final long MAX_SKIPPED_VALUES = 1_000_000_000L;

	private record State(BigInteger next, BigInteger increment, BigInteger min, BigInteger max) {
	}

	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof DuckDb;
	}

	@Override
	public boolean hasGenerator(final Connection connection, final Dialect dialect, final Table table,
			final Column column) throws SQLException {
		return sequence(connection, dialect, table, column) != null;
	}

	@Override
	public BigInteger currentNext(final Connection connection, final Dialect dialect, final Table table,
			final Column column) throws SQLException {
		final var sequence = sequence(connection, dialect, table, column);
		return sequence == null ? null : sequenceNext(connection, dialect, sequence.schema(), sequence.name());
	}

	@Override
	public List<String> restart(final Connection connection, final Dialect dialect, final Table table,
			final Column column, final BigInteger next) throws SQLException {
		final var sequence = sequence(connection, dialect, table, column);
		return restartSequence(connection, dialect, sequence.schema(), sequence.name(), next);
	}

	@Override
	public boolean supportsSequences(final Dialect dialect) {
		return supports(dialect);
	}

	@Override
	public BigInteger sequenceNext(final Connection connection, final Dialect dialect, final String schema,
			final String name) throws SQLException {
		final State state = state(connection, schema, name);
		return state == null ? null : state.next();
	}

	@Override
	public List<String> restartSequence(final Connection connection, final Dialect dialect, final String schema,
			final String name, final BigInteger next) throws SQLException {
		final State state = state(connection, schema, name);
		if (state == null) {
			throw new SQLException("DuckDB sequence not found: " + name);
		}
		if (next.compareTo(state.min()) < 0 || next.compareTo(state.max()) > 0) {
			throw new SQLException("The next value " + next + " is outside the limits " + state.min() + " to "
					+ state.max() + " of the DuckDB sequence " + name);
		}
		final String literal = "'"
				+ ((schema == null ? "" : dialect.quote(schema) + ".") + dialect.quote(name)).replace("'", "''") + "'";
		final String sql = ((DuckDb) dialect).supportsSetval() ? setval(literal, state, next)
				: skip(literal, name, state, next);
		try (var statement = connection.createStatement()) {
			statement.executeQuery(sql).close();
		}
		return List.of(sql);
	}

	/**
	 * After {@code setval(..., false)} the catalog has no last value, so a later
	 * read would report the start value. The last value is set instead where the
	 * limits allow it.
	 */
	private static String setval(final String literal, final State state, final BigInteger next) {
		final BigInteger last = next.subtract(state.increment());
		return last.compareTo(state.min()) < 0 || last.compareTo(state.max()) > 0
				? "SELECT setval(" + literal + ", " + next + ", false)"
				: "SELECT setval(" + literal + ", " + last + ")";
	}

	private static String skip(final String literal, final String name, final State state, final BigInteger next)
			throws SQLException {
		final BigInteger[] steps = next.subtract(state.next()).divideAndRemainder(state.increment());
		final BigInteger count = steps[1].signum() == 0 ? steps[0] : steps[0].add(BigInteger.ONE);
		if (count.signum() <= 0) {
			throw new SQLException("DuckDB before 2.0 cannot move the sequence " + name + " back to " + next);
		}
		if (count.compareTo(BigInteger.valueOf(MAX_SKIPPED_VALUES)) > 0) {
			throw new SQLException("Moving the sequence " + name + " to " + next + " takes " + count
					+ " values, and DuckDB before 2.0 has no setval. Recreate the sequence with START " + next
					+ " or use DuckDB 2.0.");
		}
		return "SELECT count(nextval(" + literal + ")) FROM range(" + count + ")";
	}

	private static State state(final Connection connection, final String schema, final String name)
			throws SQLException {
		try (var statement = connection.prepareStatement(
				"SELECT last_value, start_value, increment_by, min_value, max_value FROM duckdb_sequences()"
						+ " WHERE database_name = current_database()"
						+ " AND schema_name = COALESCE(CAST(? AS VARCHAR), current_schema()) AND sequence_name = ?")) {
			statement.setString(1, schema);
			statement.setString(2, name);
			try (var rows = statement.executeQuery()) {
				if (!rows.next()) {
					return null;
				}
				final BigInteger increment = BigInteger.valueOf(rows.getLong(3));
				final long last = rows.getLong(1);
				final BigInteger next = rows.wasNull() ? BigInteger.valueOf(rows.getLong(2))
						: BigInteger.valueOf(last).add(increment);
				return new State(next, increment, BigInteger.valueOf(rows.getLong(4)),
						BigInteger.valueOf(rows.getLong(5)));
			}
		}
	}

	/** The sequence in the DEFAULT of the column, or null. */
	private static DefaultExpression.SequenceNextValue sequence(final Connection connection, final Dialect dialect,
			final Table table, final Column column) throws SQLException {
		try (var statement = connection
				.prepareStatement("SELECT column_default FROM duckdb_columns() WHERE database_name = current_database()"
						+ " AND schema_name = COALESCE(CAST(? AS VARCHAR), current_schema())"
						+ " AND table_name = ? AND column_name = ?")) {
			statement.setString(1, table.getSchemaName());
			statement.setString(2, table.getName());
			statement.setString(3, column.getName());
			try (var rows = statement.executeQuery()) {
				final String expression = rows.next() ? rows.getString(1) : null;
				return expression != null && dialect.getDefaultExpressionSupport().parse(expression,
						column) instanceof DefaultExpression.SequenceNextValue sequence ? sequence : null;
			}
		}
	}
}
