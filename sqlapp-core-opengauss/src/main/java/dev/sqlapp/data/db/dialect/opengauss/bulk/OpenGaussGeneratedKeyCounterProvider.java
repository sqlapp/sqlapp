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
 * is resolved through the catalog by name, never from quoted model text, and
 * restarted with {@code setval} on its oid. So no query depends on how the
 * session quotes identifiers: a {@code B} database may have
 * {@code ansi_quotes} in {@code dolphin.sql_mode}, the default of dolphin 4.0
 * on openGauss 6.0, and then reads a backquoted name in a {@code regclass}
 * text as part of the name.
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
			final Sequence sequence = serialSequence(c, dialect, table, column);
			return sequence == null ? null : next(c, sequence);
		});
	}

	@Override
	public List<String> restart(final Connection connection, final Dialect dialect, final Table table,
			final Column column, final BigInteger next) throws SQLException {
		return run(connection, dialect, c -> {
			final Sequence sequence = serialSequence(c, dialect, table, column);
			if (sequence == null) {
				throw new SQLException("No sequence owns " + dialect.createSqlBuilder().name(table, true) + "."
						+ column.getName());
			}
			if (dialect instanceof OpenGaussB && autoIncrement(c, table, column)) {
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
			final Sequence sequence = sequence(c, schema, name);
			return sequence == null ? null : next(c, sequence);
		});
	}

	@Override
	public List<String> restartSequence(final Connection connection, final Dialect dialect, final String schema,
			final String name, final BigInteger next) throws SQLException {
		return run(connection, dialect, c -> {
			final Sequence sequence = sequence(c, schema, name);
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

	/** A sequence: its catalog names, and its name quoted by the catalog for SQL text. */
	private record Sequence(String schema, String name, String quoted) {
	}

	/**
	 * The table name as the catalog keeps it: as given, or in lower case where
	 * dolphin lower-cases names ({@code dolphin.lower_case_table_names}, which
	 * is on by default in dolphin 4.0).
	 */
	private static final String TABLE_OID = "(SELECT t.oid FROM pg_catalog.pg_class t"
			+ " JOIN pg_catalog.pg_namespace tn ON tn.oid = t.relnamespace"
			+ " WHERE tn.nspname = COALESCE(CAST(? AS text), pg_catalog.current_schema())"
			+ " AND t.relname IN (CAST(? AS text), pg_catalog.lower(?)) ORDER BY t.relname = ? DESC LIMIT 1)";

	private static int bindTable(final java.sql.PreparedStatement statement, final int start, final Table table)
			throws SQLException {
		statement.setString(start, table.getSchemaName());
		statement.setString(start + 1, table.getName());
		statement.setString(start + 2, table.getName());
		statement.setString(start + 3, table.getName());
		return start + 4;
	}

	/** Whether dolphin keeps the column's default as {@code AUTO_INCREMENT}. */
	private static boolean autoIncrement(final Connection connection, final Table table, final Column column)
			throws SQLException {
		try (var statement = connection.prepareStatement("SELECT pg_catalog.pg_get_expr(d.adbin, d.adrelid)"
				+ " FROM pg_catalog.pg_attrdef d JOIN pg_catalog.pg_attribute a"
				+ " ON a.attrelid = d.adrelid AND a.attnum = d.adnum"
				+ " WHERE d.adrelid = " + TABLE_OID + " AND a.attname IN (CAST(? AS text), pg_catalog.lower(?))"
				+ " ORDER BY a.attname = ? DESC LIMIT 1")) {
			final int next = bindTable(statement, 1, table);
			statement.setString(next, column.getName());
			statement.setString(next + 1, column.getName());
			statement.setString(next + 2, column.getName());
			try (var rows = statement.executeQuery()) {
				return rows.next() && "AUTO_INCREMENT".equalsIgnoreCase(String.valueOf(rows.getString(1)).trim());
			}
		}
	}

	/** The next value that {@code nextval} would return. */
	private static BigInteger next(final Connection connection, final Sequence sequence) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement
						.executeQuery("SELECT last_value, is_called, increment_by FROM " + sequence.quoted())) {
			if (!rows.next()) {
				return null;
			}
			final BigInteger last = rows.getBigDecimal(1).toBigIntegerExact();
			return rows.getBoolean(2) ? last.add(rows.getBigDecimal(3).toBigIntegerExact()) : last;
		}
	}

	private static List<String> setval(final Connection connection, final Sequence sequence, final BigInteger next)
			throws SQLException {
		try (var statement = connection.prepareStatement("SELECT pg_catalog.setval(c.oid, ?, false)"
				+ " FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace"
				+ " WHERE n.nspname = ? AND c.relname = ?")) {
			// setval takes bigint; a numeric argument has no matching overload.
			statement.setLong(1, next.longValueExact());
			statement.setString(2, sequence.schema());
			statement.setString(3, sequence.name());
			try (var rows = statement.executeQuery()) {
				if (!rows.next()) {
					throw new SQLException("Sequence not found: " + sequence.quoted());
				}
			}
		}
		return List.of("SELECT setval('" + sequence.quoted().replace("'", "''") + "', " + next + ", false)");
	}

	private static final String SEQUENCE_COLUMNS = "SELECT sn.nspname, s.relname,"
			+ " quote_ident(sn.nspname) || '.' || quote_ident(s.relname) FROM pg_catalog.pg_class s"
			+ " JOIN pg_catalog.pg_namespace sn ON sn.oid = s.relnamespace";

	/** The sequence that owns the column, as {@code pg_get_serial_sequence} finds it, or null. */
	private static Sequence serialSequence(final Connection connection, final Dialect dialect, final Table table,
			final Column column) throws SQLException {
		try (var statement = connection.prepareStatement(SEQUENCE_COLUMNS
				+ " JOIN pg_catalog.pg_depend d ON d.objid = s.oid"
				+ " AND d.classid = 'pg_catalog.pg_class'::pg_catalog.regclass"
				+ " AND d.refclassid = 'pg_catalog.pg_class'::pg_catalog.regclass AND d.deptype IN ('a', 'i')"
				+ " JOIN pg_catalog.pg_attribute a ON a.attrelid = d.refobjid AND a.attnum = d.refobjsubid"
				+ " WHERE s.relkind IN ('S', 'L') AND d.refobjid = " + TABLE_OID
				+ " AND a.attname IN (CAST(? AS text), pg_catalog.lower(?)) ORDER BY a.attname = ? DESC LIMIT 1")) {
			final int next = bindTable(statement, 1, table);
			statement.setString(next, column.getName());
			statement.setString(next + 1, column.getName());
			statement.setString(next + 2, column.getName());
			try (var rows = statement.executeQuery()) {
				return rows.next() ? new Sequence(rows.getString(1), rows.getString(2), rows.getString(3)) : null;
			}
		}
	}

	/**
	 * A sequence by its catalog name, or null. Without a schema the search path
	 * decides, as an unqualified name does in SQL. {@code to_regclass} is not
	 * used: openGauss 5.0 lacks it.
	 */
	private static Sequence sequence(final Connection connection, final String schema, final String name)
			throws SQLException {
		final List<String> schemas = schema == null ? searchPath(connection) : List.of(schema);
		try (var statement = connection.prepareStatement(
				SEQUENCE_COLUMNS + " WHERE sn.nspname = ? AND s.relname = ? AND s.relkind IN ('S', 'L')")) {
			for (final String candidate : schemas) {
				statement.setString(1, candidate);
				statement.setString(2, name);
				try (var rows = statement.executeQuery()) {
					if (rows.next()) {
						return new Sequence(rows.getString(1), rows.getString(2), rows.getString(3));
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
