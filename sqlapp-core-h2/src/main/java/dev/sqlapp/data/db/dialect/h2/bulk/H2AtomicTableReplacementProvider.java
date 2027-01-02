/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.bulk;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.h2.H2_200;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.migration.AtomicTableReplacementProvider;

/**
 * H2 2.x staged replacement with DELETE and INSERT in one transaction. Readers
 * see the old rows until the commit.
 * <p>
 * H2 has no statement that locks a table against inserts. The transaction is
 * therefore READ COMMITTED: a row that another connection commits while the
 * replacement runs is visible to the final verification, which then fails and
 * rolls back. SERIALIZABLE would hide such a row and keep it next to the new ones.
 * Only a row committed between the verification and the commit stays unnoticed.
 * </p>
 */
public final class H2AtomicTableReplacementProvider implements AtomicTableReplacementProvider {
	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof H2_200;
	}

	@Override
	public Integer transactionIsolation() {
		return Connection.TRANSACTION_READ_COMMITTED;
	}

	@Override
	public void validate(final Connection connection) throws SQLException {
		if (!connection.getMetaData().supportsTransactionIsolationLevel(Connection.TRANSACTION_READ_COMMITTED)) {
			throw new SQLException("H2 staged replacement requires READ COMMITTED transactions.");
		}
	}

	@Override
	public void validateTables(final Connection connection, final List<Table> tables) throws SQLException {
		if (tables.isEmpty()) {
			return;
		}
		final Map<List<String>, String> reasons = new HashMap<>();
		try (var statement = connection.prepareStatement(
				"SELECT T.TABLE_SCHEMA, T.TABLE_NAME, T.TABLE_TYPE, T.STORAGE_TYPE, EXISTS (SELECT 1 FROM "
						+ "INFORMATION_SCHEMA.TRIGGERS G WHERE G.EVENT_OBJECT_SCHEMA = T.TABLE_SCHEMA "
						+ "AND G.EVENT_OBJECT_TABLE = T.TABLE_NAME) FROM INFORMATION_SCHEMA.TABLES T WHERE "
						+ tables.stream().map(table -> "(T.TABLE_SCHEMA = ? AND T.TABLE_NAME = ?)")
								.collect(Collectors.joining(" OR ")))) {
			int index = 1;
			for (final Table table : tables) {
				statement.setString(index++, schema(table));
				statement.setString(index++, table.getName());
			}
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					final String reason;
					if (!"BASE TABLE".equals(rows.getString(3))
							|| !Set.of("CACHED", "MEMORY").contains(String.valueOf(rows.getString(4)))) {
						reason = "it is not an ordinary table.";
					} else if (rows.getBoolean(5)) {
						reason = "it has a trigger.";
					} else {
						reason = "";
					}
					reasons.put(List.of(rows.getString(1), rows.getString(2)), reason);
				}
			}
		}
		for (final Table table : tables) {
			final String reason = reasons.getOrDefault(List.of(schema(table), table.getName()),
					"it was not found; names are case-sensitive.");
			if (!reason.isEmpty()) {
				throw new IllegalArgumentException("H2 staged replacement cannot replace " + schema(table) + "."
						+ table.getName() + ": " + reason);
			}
		}
	}

	private static String schema(final Table table) {
		return table.getSchemaName() == null ? "PUBLIC" : table.getSchemaName();
	}

	@Override
	public List<String> lockSql(final Dialect dialect, final List<Table> tables) {
		return List.of();
	}
}
