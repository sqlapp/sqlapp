/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.bulk;

import java.math.BigInteger;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.vertica.Vertica;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.GeneratedKeyCounterProvider;

/**
 * Restarts Vertica sequences, including the one behind an IDENTITY column. Every
 * session takes its own block of values: {@code CURRENT_VALUE} is the end of the last
 * block, and a session that still has cached values uses them after a restart.
 */
public class VerticaGeneratedKeyCounterProvider implements GeneratedKeyCounterProvider {
	private record Generator(String schema, String name, BigInteger next) {
	}

	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof Vertica;
	}

	@Override
	public boolean hasGenerator(final Connection connection, final Dialect dialect, final Table table,
			final Column column) throws SQLException {
		return identity(connection, table, column) != null;
	}

	@Override
	public BigInteger currentNext(final Connection connection, final Dialect dialect, final Table table,
			final Column column) throws SQLException {
		return next(identity(connection, table, column));
	}

	@Override
	public List<String> restart(final Connection connection, final Dialect dialect, final Table table,
			final Column column, final BigInteger next) throws SQLException {
		return restart(connection, dialect, identity(connection, table, column), next);
	}

	@Override
	public boolean supportsSequences(final Dialect dialect) {
		return true;
	}

	@Override
	public BigInteger sequenceNext(final Connection connection, final Dialect dialect, final String schema,
			final String name) throws SQLException {
		return next(sequence(connection, schema, name));
	}

	@Override
	public List<String> restartSequence(final Connection connection, final Dialect dialect, final String schema,
			final String name, final BigInteger next) throws SQLException {
		return restart(connection, dialect, sequence(connection, schema, name), next);
	}

	private static BigInteger next(final Generator generator) {
		return generator == null ? null : generator.next();
	}

	private static List<String> restart(final Connection connection, final Dialect dialect, final Generator generator,
			final BigInteger next) throws SQLException {
		final String sql = "ALTER SEQUENCE " + dialect.quoteIdentifier(generator.schema()) + "."
				+ dialect.quoteIdentifier(generator.name()) + " RESTART WITH " + next;
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
		return List.of(sql);
	}

	private static Generator identity(final Connection connection, final Table table, final Column column)
			throws SQLException {
		return generator(connection, "JOIN v_catalog.columns c ON c.table_id = s.identity_table_id AND c.is_identity"
				+ " WHERE UPPER(c.table_name) = UPPER(?) AND UPPER(c.column_name) = UPPER(?)", table.getSchemaName(),
				table.getName(), column.getName());
	}

	private static Generator sequence(final Connection connection, final String schema, final String name)
			throws SQLException {
		return generator(connection, "WHERE UPPER(s.sequence_name) = UPPER(?)", schema, name);
	}

	/** Vertica compares names without case, even quoted ones. */
	private static Generator generator(final Connection connection, final String condition, final String schema,
			final String... names) throws SQLException {
		final List<String> parameters = new ArrayList<>(List.of(names));
		parameters.add(schema == null ? currentSchema(connection) : schema);
		final String sql = "SELECT s.sequence_schema, s.sequence_name, s.current_value, s.increment_by"
				+ " FROM v_catalog.sequences s " + condition + " AND UPPER(s.sequence_schema) = UPPER(?)";
		try (var statement = connection.prepareStatement(sql)) {
			for (int i = 0; i < parameters.size(); i++) {
				statement.setString(i + 1, parameters.get(i));
			}
			try (var rows = statement.executeQuery()) {
				return rows.next() ? new Generator(rows.getString(1), rows.getString(2),
						BigInteger.valueOf(rows.getLong(3)).add(BigInteger.valueOf(rows.getLong(4)))) : null;
			}
		}
	}

	/** Vertica accepts this function only in a select list. */
	private static String currentSchema(final Connection connection) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT CURRENT_SCHEMA()")) {
			rows.next();
			return rows.getString(1);
		}
	}
}
