/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.bulk;

import java.math.BigInteger;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySQL;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.GeneratedKeyCounterProvider;

/**
 * OceanBase MySQL-mode key counter provider.
 * <p>
 * {@code AUTO_INCREMENT} columns advance past explicitly inserted keys on
 * their own, as in MySQL. Sequences are inspected via
 * {@code oceanbase.DBA_SEQUENCES} and restarted with
 * {@code ALTER SEQUENCE ... RESTART START WITH}.
 */
public class OceanBaseMySqlGeneratedKeyCounterProvider implements GeneratedKeyCounterProvider {
	private static final BigInteger BIGINT_MIN = BigInteger.valueOf(Long.MIN_VALUE);
	private static final BigInteger BIGINT_MAX = BigInteger.valueOf(Long.MAX_VALUE);

	/** Creates the provider. */
	public OceanBaseMySqlGeneratedKeyCounterProvider() {
	}

	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof OceanBaseMySQL;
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
		return dialect instanceof OceanBaseMySQL;
	}

	@Override
	public BigInteger sequenceNext(final Connection connection, final Dialect dialect, final String schema,
			final String name) throws SQLException {
		try (var statement = connection.prepareStatement("SELECT LAST_NUMBER FROM oceanbase.DBA_SEQUENCES"
				+ " WHERE SEQUENCE_OWNER = COALESCE(?, DATABASE()) AND SEQUENCE_NAME = ?")) {
			statement.setString(1, schema);
			statement.setString(2, name);
			try (var rows = statement.executeQuery()) {
				return rows.next() && rows.getBigDecimal(1) != null ? rows.getBigDecimal(1).toBigIntegerExact() : null;
			}
		}
	}

	@Override
	public List<String> restartSequence(final Connection connection, final Dialect dialect, final String schema,
			final String name, final BigInteger next) throws SQLException {
		if (next == null || next.compareTo(BIGINT_MIN) < 0 || next.compareTo(BIGINT_MAX) > 0) {
			throw new IllegalArgumentException("OceanBase sequence " + name
					+ " nextValue must fit BIGINT; OceanBase would silently clamp it: " + next);
		}
		final String qualified = (schema == null ? "" : dialect.quoteIdentifier(schema) + ".")
				+ dialect.quoteIdentifier(name);
		final String sql = "ALTER SEQUENCE " + qualified + " RESTART START WITH " + next;
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
		return List.of(sql);
	}
}
