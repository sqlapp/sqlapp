/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.bulk.migration;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.ServiceLoader;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Table;

/**
 * Dialect-owned transaction/locking boundary for staged, DELETE-based
 * replacement.
 */
public interface AtomicTableReplacementProvider {
	boolean supports(Dialect dialect);

	void validate(Connection connection) throws SQLException;

	/**
	 * Check existing relations for behavior that would escape the replacement
	 * scope.
	 */
	void validateTables(Connection connection, List<Table> tables) throws SQLException;

	List<String> lockSql(Dialect dialect, List<Table> tables);

	/**
	 * Locks the tables at the start of the replacement transaction, before its
	 * first statement. By default this executes {@link #lockSql}, which is also
	 * what a review shows.
	 */
	default void lock(final Connection connection, final Dialect dialect, final List<Table> tables)
			throws SQLException {
		try (var statement = connection.createStatement()) {
			for (final String sql : lockSql(dialect, tables)) {
				statement.execute(sql);
			}
		}
	}

	/**
	 * Whether the JDBC metadata can be read inside the replacement transaction. When
	 * it cannot, the locked tables are checked through a second connection, so the
	 * locks must prevent changes of the table definitions.
	 */
	default boolean readsMetadataInTransaction() {
		return true;
	}

	/**
	 * The start of a DELETE whose condition refers to the target table by an alias.
	 * Most databases take the alias after the table name, and Oracle rejects
	 * {@code AS}.
	 *
	 * @param table qualified and quoted name of the target table
	 */
	default String deleteFrom(final String table, final String alias) {
		return "DELETE FROM " + table + " " + alias;
	}

	/**
	 * What qualifies the columns of the target table in the condition of
	 * {@link #deleteFrom}: the alias, or the table name where a DELETE takes none.
	 */
	default String deleteQualifier(final String table, final String alias) {
		return alias;
	}

	/**
	 * The JDBC isolation level of the replacement transaction, or {@code null} for the
	 * one of stable reads. A provider can choose a weaker level when its table locks
	 * already keep every other writer out.
	 */
	default Integer transactionIsolation() {
		return null;
	}

	/**
	 * Whether a transaction can delete rows that a foreign key references after
	 * deleting the referencing rows. When not, tables referenced by a foreign key
	 * cannot be replaced, and a job must create them without foreign keys.
	 */
	default boolean deletesReferencedRows() {
		return true;
	}

	static AtomicTableReplacementProvider resolve(Dialect dialect) {
		var providers = ServiceLoader.load(AtomicTableReplacementProvider.class).stream()
				.map(ServiceLoader.Provider::get).filter(provider -> provider.supports(dialect)).toList();
		if (providers.size() != 1)
			throw new IllegalArgumentException(
					"Staged atomic replacement requires exactly one supported transaction provider for "
							+ dialect.getProductName());
		return providers.getFirst();
	}
}
