/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.purge;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.maintenance.purge.CountMode;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlan;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeStatement;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;

/**
 * Row purge on the Db2 host platforms, Db2 for z/OS and Db2 for i, without the
 * catalog queries, which each platform gives.
 * <p>
 * A batch is the searched delete
 * {@code DELETE FROM s.t WHERE <predicate> FETCH FIRST ? ROWS ONLY}: the
 * predicate is on the deleted rows themselves, so no unique key is needed. Both
 * platforms document the fetch clause of a searched delete, with a variable as
 * its row count. The parameter is not cast, because Db2 for z/OS takes only a
 * constant or a variable there. {@code skipLocked} is not supported. The run
 * lock is kept in this JVM.
 * </p>
 */
public abstract class Db2HostRowPurgeSupport implements RowPurgeSupport {

	/** Tables of one catalog query. */
	protected static final int CHUNK = 300;

	private static final int SQLCODE_INTERRUPTED = -952;
	private static final int SQLCODE_COMMUNICATION = -4499;

	/** The dialect, which quotes identifiers. */
	protected final Dialect dialect;

	protected Db2HostRowPurgeSupport(Dialect dialect) {
		this.dialect = dialect;
	}

	@Override
	public RowPurgeStatement deleteStatement(RowPurgePlan plan) {
		RowPurgeStatement predicate = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier);
		List<Object> parameters = new ArrayList<>(predicate.parameters());
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		return new RowPurgeStatement(
				"DELETE FROM " + table(plan) + " WHERE " + predicate.sql() + " FETCH FIRST ? ROWS ONLY", parameters);
	}

	@Override
	public RowPurgeStatement countStatement(RowPurgePlan plan, CountMode mode) {
		RowPurgeStatement predicate = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier);
		if (mode == CountMode.EXACT) {
			return new RowPurgeStatement("SELECT COUNT(*) FROM " + table(plan) + " WHERE " + predicate.sql(),
					predicate.parameters());
		}
		List<Object> parameters = new ArrayList<>(predicate.parameters());
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		return new RowPurgeStatement("SELECT COUNT(*) FROM (SELECT 1 FROM " + table(plan) + " WHERE " + predicate.sql()
				+ " FETCH FIRST ? ROWS ONLY) s", parameters);
	}

	@Override
	public boolean isInJvmRunLock() {
		return true;
	}

	/**
	 * Classifies {@link #platformFailure} of the platform first, then a JDBC timeout
	 * or SQLCODE -952 / SQLSTATE {@code 57014} as a statement timeout, SQLCODE
	 * -4499 or class {@code 08} as the connection and class {@code 23} as a
	 * constraint.
	 */
	@Override
	public FailureKind classify(SQLException e) {
		for (Throwable current = e; current != null; current = current.getCause()) {
			if (current instanceof SQLTimeoutException) {
				return FailureKind.STATEMENT_TIMEOUT;
			}
			if (current instanceof SQLException sql) {
				FailureKind lock = platformFailure(sql);
				if (lock != null) {
					return lock;
				}
				int code = sql.getErrorCode();
				String state = sql.getSQLState();
				if (code == SQLCODE_INTERRUPTED || "57014".equals(state)) {
					return FailureKind.STATEMENT_TIMEOUT;
				}
				if (code == SQLCODE_COMMUNICATION || state != null && state.startsWith("08")) {
					return FailureKind.CONNECTION;
				}
				if (state != null && state.startsWith("23")) {
					return FailureKind.CONSTRAINT;
				}
			}
		}
		return FailureKind.OTHER;
	}

	/**
	 * @return the kind of a failure that only the platform knows, such as a lock
	 *         timeout or a deadlock by its SQLCODE, otherwise {@code null}
	 */
	protected abstract FailureKind platformFailure(SQLException e);

	/** @return the quoted schema and name of the target */
	protected String table(RowPurgePlan plan) {
		return dialect.quoteIdentifier(plan.target().schemaName()) + "."
				+ dialect.quoteIdentifier(plan.target().tableName());
	}

	/**
	 * @param usable names of the indexes of the table that the catalog confirms as
	 *               B-tree indexes on columns
	 * @return the names of the indexes of the table among them
	 */
	protected static Set<String> rangeIndexes(Table table, Set<String> usable) {
		Set<String> result = new HashSet<>();
		for (Index index : table.getIndexes()) {
			if (usable.contains(index.getName())) {
				result.add(index.getName());
			}
		}
		return result;
	}

	/**
	 * @param code delete rule: {@code A} or {@code NO ACTION}, {@code R} or
	 *             {@code RESTRICT}, {@code C} or {@code CASCADE}, {@code N} or
	 *             {@code SET NULL}, {@code SET DEFAULT}
	 * @return the rule, or {@code null} when unknown
	 */
	protected static CascadeRule deleteRule(String code) {
		if (code == null) {
			return null;
		}
		return switch (code.trim().toUpperCase(Locale.ROOT)) {
		case "A", "NO ACTION" -> CascadeRule.None;
		case "R", "RESTRICT" -> CascadeRule.Restrict;
		case "C", "CASCADE" -> CascadeRule.Cascade;
		case "N", "SET NULL" -> CascadeRule.SetNull;
		case "SET DEFAULT" -> CascadeRule.SetDefault;
		default -> null;
		};
	}

	/** @return the value without trailing blanks of a {@code CHAR} column */
	protected static String trim(String value) {
		return value == null ? null : value.stripTrailing();
	}

	protected static String key(String schema, String table) {
		return trim(schema) + "\n" + trim(table);
	}

	/**
	 * {@code (schema = ? AND table = ?) OR ...} in parentheses, as for Db2 LUW,
	 * which rejects a list of row values after {@code IN}.
	 */
	protected static String names(String schema, String table, int count) {
		return Db2RowPurgeSupport.names(schema, table, count);
	}

	/** Handles one row of a catalog query. */
	@FunctionalInterface
	protected interface RowHandler {
		void row(ResultSet rs) throws SQLException;
	}

	/**
	 * Runs a catalog query whose parameters are the schema and name of each table.
	 */
	protected static void query(Connection connection, String sql, List<Table> tables, RowHandler handler)
			throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			int index = 1;
			for (Table table : tables) {
				statement.setString(index++, table.getSchemaName());
				statement.setString(index++, table.getName());
			}
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					handler.row(rs);
				}
			}
		}
	}
}
