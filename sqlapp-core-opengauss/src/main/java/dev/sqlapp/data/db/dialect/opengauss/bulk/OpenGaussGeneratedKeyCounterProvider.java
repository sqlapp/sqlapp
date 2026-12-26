/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.bulk;

import java.math.BigInteger;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.opengauss.OpenGauss;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussB;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.GeneratedKeyCounterProvider;

/**
 * openGauss {@code serial} columns and schema sequences. openGauss has no
 * {@code pg_sequence} catalog (its kernel derives from PostgreSQL 9.2), so the
 * state is read from the sequence relation itself, which carries
 * {@code last_value}, {@code is_called} and {@code increment_by}. The sequence
 * is resolved through the catalog, never from model text, and restarted with a
 * bound {@code setval}.
 * <p>
 * In a {@code B} database the queries run as the metadata readers' do (see
 * {@link Dialect#withMetadataConnection}), and an {@code AUTO_INCREMENT}
 * column, whose sequence refuses {@code setval}, is restarted with
 * {@code ALTER TABLE ... AUTO_INCREMENT = n}.
 * </p>
 */
public class OpenGaussGeneratedKeyCounterProvider implements GeneratedKeyCounterProvider {
	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof OpenGauss;
	}

	@Override
	public boolean hasGenerator(final Connection connection, final Dialect dialect, final Table table,
			final Column column) throws SQLException {
		return run(connection, dialect, c -> serialSequence(c, dialect, table, column) != null);
	}

	@Override
	public BigInteger currentNext(final Connection connection, final Dialect dialect, final Table table,
			final Column column) throws SQLException {
		return run(connection, dialect, c -> {
			final String sequence = serialSequence(c, dialect, table, column);
			return sequence == null ? null : next(c, sequence);
		});
	}

	@Override
	public List<String> restart(final Connection connection, final Dialect dialect, final Table table,
			final Column column, final BigInteger next) throws SQLException {
		return run(connection, dialect, c -> {
			final String sequence = serialSequence(c, dialect, table, column);
			if (sequence == null) {
				throw new SQLException("No sequence owns " + dialect.createSqlBuilder().name(table, true) + "."
						+ column.getName());
			}
			if (dialect instanceof OpenGaussB && autoIncrement(c, dialect, table, column)) {
				final String sql = "ALTER TABLE " + dialect.createSqlBuilder().name(table, true)
						+ " AUTO_INCREMENT = " + next;
				try (var statement = c.createStatement()) {
					statement.execute(sql);
				}
				return List.of(sql);
			}
			return setval(c, sequence, next);
		});
	}

	@Override
	public boolean supportsSequences(final Dialect dialect) {
		return supports(dialect);
	}

	@Override
	public BigInteger sequenceNext(final Connection connection, final Dialect dialect, final String schema,
			final String name) throws SQLException {
		return run(connection, dialect, c -> {
			final String sequence = sequence(c, schema, name);
			return sequence == null ? null : next(c, sequence);
		});
	}

	@Override
	public List<String> restartSequence(final Connection connection, final Dialect dialect, final String schema,
			final String name, final BigInteger next) throws SQLException {
		return run(connection, dialect, c -> {
			final String sequence = sequence(c, schema, name);
			if (sequence == null) {
				throw new SQLException("Sequence not found: " + (schema == null ? "" : schema + ".") + name);
			}
			return setval(c, sequence, next);
		});
	}

	@FunctionalInterface
	private interface SqlCall<T> {
		T call(Connection connection) throws SQLException;
	}

	/** Runs the queries as the dialect's metadata readers run theirs. */
	private static <T> T run(final Connection connection, final Dialect dialect, final SqlCall<T> call)
			throws SQLException {
		try {
			return dialect.withMetadataConnection(connection, c -> {
				try {
					return call.call(c);
				} catch (final SQLException e) {
					throw new Tunnel(e);
				}
			});
		} catch (final Tunnel e) {
			throw e.getCause();
		}
	}

	private static final class Tunnel extends RuntimeException {
		private static final long serialVersionUID = 1L;

		Tunnel(final SQLException cause) {
			super(cause);
		}

		@Override
		public synchronized SQLException getCause() {
			return (SQLException) super.getCause();
		}
	}

	/** Whether dolphin keeps the column's default as {@code AUTO_INCREMENT}. */
	private static boolean autoIncrement(final Connection connection, final Dialect dialect, final Table table,
			final Column column) throws SQLException {
		try (var statement = connection.prepareStatement("SELECT pg_catalog.pg_get_expr(d.adbin, d.adrelid)"
				+ " FROM pg_catalog.pg_attrdef d JOIN pg_catalog.pg_attribute a"
				+ " ON a.attrelid = d.adrelid AND a.attnum = d.adnum"
				+ " WHERE d.adrelid = CAST(? AS regclass) AND a.attname = ?")) {
			statement.setString(1, dialect.createSqlBuilder().name(table, true).toString());
			statement.setString(2, column.getName());
			try (var rows = statement.executeQuery()) {
				return rows.next() && "AUTO_INCREMENT".equalsIgnoreCase(String.valueOf(rows.getString(1)).trim());
			}
		}
	}

	/**
	 * The next value that {@code nextval} would return. The name is a catalog
	 * quoted, schema-qualified sequence name.
	 */
	private static BigInteger next(final Connection connection, final String sequence) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT last_value, is_called, increment_by FROM " + sequence)) {
			if (!rows.next()) {
				return null;
			}
			final BigInteger last = rows.getBigDecimal(1).toBigIntegerExact();
			return rows.getBoolean(2) ? last.add(rows.getBigDecimal(3).toBigIntegerExact()) : last;
		}
	}

	private static List<String> setval(final Connection connection, final String sequence, final BigInteger next)
			throws SQLException {
		try (var statement = connection.prepareStatement("SELECT setval(CAST(? AS regclass), ?, false)")) {
			statement.setString(1, sequence);
			// setval takes bigint; a numeric argument has no matching overload.
			statement.setLong(2, next.longValueExact());
			statement.executeQuery().close();
		}
		return List.of("SELECT setval('" + sequence.replace("'", "''") + "', " + next + ", false)");
	}

	/** The sequence that owns the column, schema-qualified, or null. */
	private static String serialSequence(final Connection connection, final Dialect dialect, final Table table,
			final Column column) throws SQLException {
		try (var statement = connection.prepareStatement("SELECT pg_get_serial_sequence(?, ?)")) {
			statement.setString(1, dialect.createSqlBuilder().name(table, true).toString());
			statement.setString(2, column.getName());
			try (var rows = statement.executeQuery()) {
				return rows.next() ? rows.getString(1) : null;
			}
		}
	}

	/**
	 * A sequence by its catalog name, schema-qualified and quoted by the catalog,
	 * or null. Without a schema the search path decides, as an unqualified name
	 * does in SQL. {@code to_regclass} is not used: openGauss 5.0 lacks it.
	 */
	private static String sequence(final Connection connection, final String schema, final String name)
			throws SQLException {
		final List<String> schemas = schema == null ? searchPath(connection) : List.of(schema);
		try (var statement = connection.prepareStatement(
				"SELECT quote_ident(n.nspname) || '.' || quote_ident(c.relname) FROM pg_catalog.pg_class c"
						+ " JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace"
						+ " WHERE n.nspname = ? AND c.relname = ? AND c.relkind IN ('S', 'L')")) {
			for (final String candidate : schemas) {
				statement.setString(1, candidate);
				statement.setString(2, name);
				try (var rows = statement.executeQuery()) {
					if (rows.next()) {
						return rows.getString(1);
					}
				}
			}
		}
		return null;
	}

	private static List<String> searchPath(final Connection connection) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT current_schemas(true)")) {
			return rows.next() ? List.of((String[]) rows.getArray(1).getArray()) : List.of();
		}
	}
}
