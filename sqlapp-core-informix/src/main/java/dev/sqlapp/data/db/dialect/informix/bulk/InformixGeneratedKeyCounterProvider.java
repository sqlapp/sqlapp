/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.bulk;

import java.math.BigInteger;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.informix.Informix;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.GeneratedKeyCounterProvider;

/**
 * Informix raises SERIAL, SERIAL8 and BIGSERIAL counters past inserted keys by
 * itself. The only statement that raises them further, {@code ALTER TABLE ...
 * MODIFY}, drops the primary key and the foreign keys that refer to it, so it is
 * not used. Sequences are restarted.
 */
public class InformixGeneratedKeyCounterProvider implements GeneratedKeyCounterProvider {
	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof Informix;
	}

	@Override
	public boolean followsInsertedKeys() {
		return true;
	}

	@Override
	public boolean hasGenerator(final Connection connection, final Dialect dialect, final Table table,
			final Column column) {
		return true;
	}

	@Override
	public BigInteger currentNext(final Connection connection, final Dialect dialect, final Table table,
			final Column column) {
		return null;
	}

	@Override
	public List<String> restart(final Connection connection, final Dialect dialect, final Table table,
			final Column column, final BigInteger next) {
		return List.of();
	}

	@Override
	public boolean supportsSequences(final Dialect dialect) {
		return true;
	}

	/**
	 * Takes one value. The catalog has no usable position: it shows the last value of
	 * the cached block, and a restart only after the next value.
	 */
	@Override
	public BigInteger sequenceNext(final Connection connection, final Dialect dialect, final String schema,
			final String name) throws SQLException {
		final long increment;
		try (var statement = connection.prepareStatement("SELECT s.inc_val FROM syssequences s, systables t"
				+ " WHERE s.tabid = t.tabid AND t.tabname = ?"
				+ (schema == null ? "" : " AND t.owner = ?"))) {
			statement.setString(1, name);
			if (schema != null) {
				statement.setString(2, schema);
			}
			try (var rows = statement.executeQuery()) {
				if (!rows.next()) {
					return null;
				}
				increment = rows.getLong(1);
			}
		}
		try (var statement = connection.createStatement();
				var rows = statement
						.executeQuery(dialect.getSequenceNextValString(sequenceName(dialect, schema, name)))) {
			rows.next();
			return BigInteger.valueOf(rows.getLong(1)).add(BigInteger.valueOf(increment));
		}
	}

	@Override
	public List<String> restartSequence(final Connection connection, final Dialect dialect, final String schema,
			final String name, final BigInteger next) throws SQLException {
		final String sql = "ALTER SEQUENCE " + sequenceName(dialect, schema, name) + " RESTART WITH " + next;
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
		return List.of(sql);
	}

	private static String sequenceName(final Dialect dialect, final String schema, final String name) {
		final var builder = dialect.createSqlBuilder();
		if (schema != null) {
			builder.name(schema)._add(".");
		}
		return builder.name(name).toString().trim();
	}
}
