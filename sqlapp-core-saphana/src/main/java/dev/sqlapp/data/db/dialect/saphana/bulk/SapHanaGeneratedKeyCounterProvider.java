/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.bulk;

import java.math.BigInteger;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.saphana.SapHana;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.GeneratedKeyCounterProvider;

/**
 * SAP HANA raises the sequence of an identity column past inserted keys by itself
 * and has no statement to restart it. Other sequences are restarted.
 */
public class SapHanaGeneratedKeyCounterProvider implements GeneratedKeyCounterProvider {
	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof SapHana;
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

	/** Takes one value, because {@code M_SEQUENCES} has no value before the first use and after a restart. */
	@Override
	public BigInteger sequenceNext(final Connection connection, final Dialect dialect, final String schema,
			final String name) throws SQLException {
		final BigInteger increment;
		try (var statement = connection.prepareStatement("SELECT INCREMENT_BY FROM SYS.SEQUENCES WHERE SCHEMA_NAME = "
				+ (schema == null ? "CURRENT_SCHEMA" : "?") + " AND SEQUENCE_NAME = ?")) {
			int index = 1;
			if (schema != null) {
				statement.setString(index++, schema);
			}
			statement.setString(index, name);
			try (var rows = statement.executeQuery()) {
				if (!rows.next()) {
					return null;
				}
				increment = rows.getBigDecimal(1).toBigIntegerExact();
			}
		}
		try (var statement = connection.createStatement();
				var rows = statement
						.executeQuery(dialect.getSequenceNextValString(sequenceName(dialect, schema, name)))) {
			rows.next();
			return rows.getBigDecimal(1).toBigIntegerExact().add(increment);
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
		return (schema == null ? "" : dialect.quoteIdentifier(schema) + ".") + dialect.quoteIdentifier(name);
	}
}
