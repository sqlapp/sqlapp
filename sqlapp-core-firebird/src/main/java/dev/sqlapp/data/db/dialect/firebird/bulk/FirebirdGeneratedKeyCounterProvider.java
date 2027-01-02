/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.bulk;

import java.math.BigInteger;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.firebird.Firebird30;
import dev.sqlapp.data.db.dialect.firebird.Firebird40;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.GeneratedKeyCounterProvider;

/** Identity columns and sequences of Firebird 3.0 and later. */
public class FirebirdGeneratedKeyCounterProvider implements GeneratedKeyCounterProvider {
	private record Generator(String name, BigInteger increment) {
	}

	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof Firebird30;
	}

	@Override
	public boolean hasGenerator(final Connection connection, final Dialect dialect, final Table table,
			final Column column) throws SQLException {
		return identity(connection, table, column) != null;
	}

	@Override
	public BigInteger currentNext(final Connection connection, final Dialect dialect, final Table table,
			final Column column) throws SQLException {
		return next(connection, dialect, identity(connection, table, column));
	}

	@Override
	public List<String> restart(final Connection connection, final Dialect dialect, final Table table,
			final Column column, final BigInteger next) throws SQLException {
		return execute(connection,
				"ALTER TABLE " + dialect.quoteIdentifier(table.getName()) + " ALTER COLUMN "
						+ dialect.quoteIdentifier(column.getName()) + " RESTART WITH "
						+ restartValue(dialect, identity(connection, table, column), next));
	}

	@Override
	public boolean supportsSequences(final Dialect dialect) {
		return true;
	}

	@Override
	public BigInteger sequenceNext(final Connection connection, final Dialect dialect, final String schema,
			final String name) throws SQLException {
		return next(connection, dialect, sequence(connection, name));
	}

	@Override
	public List<String> restartSequence(final Connection connection, final Dialect dialect, final String schema,
			final String name, final BigInteger next) throws SQLException {
		return execute(connection, "ALTER SEQUENCE " + dialect.quoteIdentifier(name) + " RESTART WITH "
				+ restartValue(dialect, sequence(connection, name), next));
	}

	/** Firebird 3.0 hands out the value after the restart value, 4.0 the restart value itself. */
	private static BigInteger restartValue(final Dialect dialect, final Generator generator, final BigInteger next) {
		return dialect instanceof Firebird40 ? next : next.subtract(generator.increment());
	}

	/** {@code GEN_ID(g, 0)} is the current value without taking one. */
	private static BigInteger next(final Connection connection, final Dialect dialect, final Generator generator)
			throws SQLException {
		if (generator == null) {
			return null;
		}
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"SELECT GEN_ID(" + dialect.quoteIdentifier(generator.name()) + ", 0) FROM RDB$DATABASE")) {
			rows.next();
			return BigInteger.valueOf(rows.getLong(1)).add(generator.increment());
		}
	}

	private static Generator identity(final Connection connection, final Table table, final Column column)
			throws SQLException {
		return generator(connection,
				"SELECT TRIM(g.RDB$GENERATOR_NAME), g.RDB$GENERATOR_INCREMENT FROM RDB$RELATION_FIELDS f"
						+ " JOIN RDB$GENERATORS g ON g.RDB$GENERATOR_NAME = f.RDB$GENERATOR_NAME"
						+ " WHERE f.RDB$IDENTITY_TYPE IS NOT NULL AND f.RDB$RELATION_NAME = ? AND f.RDB$FIELD_NAME = ?",
				table.getName(), column.getName());
	}

	private static Generator sequence(final Connection connection, final String name) throws SQLException {
		return generator(connection, "SELECT TRIM(RDB$GENERATOR_NAME), RDB$GENERATOR_INCREMENT FROM RDB$GENERATORS"
				+ " WHERE RDB$GENERATOR_NAME = ?", name);
	}

	private static Generator generator(final Connection connection, final String sql, final String... names)
			throws SQLException {
		try (var statement = connection.prepareStatement(sql)) {
			for (int i = 0; i < names.length; i++) {
				statement.setString(i + 1, names[i]);
			}
			try (var rows = statement.executeQuery()) {
				return rows.next() ? new Generator(rows.getString(1), BigInteger.valueOf(rows.getLong(2))) : null;
			}
		}
	}

	private static List<String> execute(final Connection connection, final String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
		return List.of(sql);
	}
}
