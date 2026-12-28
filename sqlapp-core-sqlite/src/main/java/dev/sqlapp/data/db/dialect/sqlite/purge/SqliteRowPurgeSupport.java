/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlite.purge;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.purge.CountMode;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeBatchStrategy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlan;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeStatement;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableMetadata;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.Deferrability;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;

/**
 * Row purge on SQLite 3.37 and later, checked with the SQLite JDBC driver
 * 3.53. A batch deletes the rows that a subquery with {@code LIMIT ?} finds,
 * and checks the predicate again on each deleted row:
 * <ul>
 * <li>a table with a {@code rowid}:
 * {@code DELETE FROM s.t WHERE rowid IN (SELECT rowid FROM s.t WHERE <predicate> LIMIT ?) AND <predicate>};
 * no key is needed;</li>
 * <li>a {@code WITHOUT ROWID} table: the same by its primary key.</li>
 * </ul>
 * SQLite has no date type. The expiry column may hold ISO-8601 text, as sqlapp
 * and {@code CURRENT_TIMESTAMP} write it ({@code YYYY-MM-DD} or
 * {@code YYYY-MM-DD HH:MM:SS[.SSS]}), compared with the cutoff as
 * {@code date(?)} or {@code datetime(?)}, which rounds it down to the second (a
 * column with a time zone is compared as {@code datetime(column)}, which no
 * index serves); or integers, Unix seconds or epoch milliseconds, as the SQLite
 * JDBC driver writes by default, compared with the cutoff in the time zone of
 * the policy. A Julian day stored as a real number is never deleted. Views and virtual tables are not supported, nor are partial and
 * expression indexes counted for the expiry column. {@code skipLocked} is not
 * supported: SQLite locks the whole database for a write. The run lock is in
 * this JVM only. The metadata of the tables of each schema is read with four
 * catalog queries.
 */
public class SqliteRowPurgeSupport implements RowPurgeSupport {

	/** The batch strategy of a table with a {@code rowid}. */
	public static final RowPurgeBatchStrategy ROWID_STRATEGY = new RowPurgeBatchStrategy("sqlite-rowid-in",
			RowPurgeBatchStrategy.Identity.STATEMENT_ROW_LOCATOR, false, false);

	/** The batch strategy of a {@code WITHOUT ROWID} table. */
	public static final RowPurgeBatchStrategy KEY_STRATEGY = new RowPurgeBatchStrategy("sqlite-key-in",
			RowPurgeBatchStrategy.Identity.UNIQUE_KEY, false, false);

	/**
	 * Integers at or above this magnitude are epoch milliseconds, not seconds, as
	 * in {@code SqliteJdbcTypeHandlers}.
	 */
	static final long MILLISECOND_THRESHOLD = 100_000_000_000L;

	private static final int SQLITE_BUSY = 5;

	private static final int SQLITE_LOCKED = 6;

	private static final int SQLITE_INTERRUPT = 9;

	private static final int SQLITE_CONSTRAINT = 19;

	/** A {@code DELETE} in the head of a trigger, before its body. */
	private static final Pattern DELETE_TRIGGER = Pattern.compile("(?is)\\bDELETE\\s+ON\\b");

	private final Dialect dialect;

	public SqliteRowPurgeSupport(Dialect dialect) {
		this.dialect = dialect;
	}

	@Override
	public List<Inspection> inspect(Connection connection, List<Table> tables) throws SQLException {
		Map<String, List<Table>> bySchema = new LinkedHashMap<>();
		for (Table table : tables) {
			bySchema.computeIfAbsent(schema(table.getSchemaName()), k -> new ArrayList<>()).add(table);
		}
		List<Inspection> result = new ArrayList<>();
		for (Map.Entry<String, List<Table>> entry : bySchema.entrySet()) {
			inspect(connection, entry.getKey(), entry.getValue(), result);
		}
		return result;
	}

	private void inspect(Connection connection, String schema, List<Table> tables, List<Inspection> result)
			throws SQLException {
		List<String> names = tables.stream().map(t -> lower(t.getName())).distinct().toList();
		String in = in(names.size());
		String master = dialect.quoteIdentifier(schema) + ".sqlite_master";
		Map<String, String> types = new HashMap<>();
		Set<String> withoutRowid = new HashSet<>();
		Map<String, Set<String>> indexes = new HashMap<>();
		Map<String, List<ForeignKeyConstraint>> incoming = new HashMap<>();
		Map<String, List<String>> triggers = new HashMap<>();
		query(connection, "SELECT name, type, wr FROM pragma_table_list WHERE schema = ?1 AND lower(name) IN " + in,
				schema, names, rs -> {
					types.put(lower(rs.getString(1)), rs.getString(2));
					if (rs.getInt(3) == 1) {
						withoutRowid.add(lower(rs.getString(1)));
					}
				});
		query(connection, "SELECT m.name, l.name FROM " + master + " m JOIN pragma_index_list(m.name, ?1) l "
				+ "WHERE m.type = 'table' AND l.partial = 0 AND NOT EXISTS (SELECT 1 FROM "
				+ "pragma_index_xinfo(l.name, ?1) x WHERE x.key = 1 AND x.cid = -2) AND lower(m.name) IN " + in,
				schema, names,
				rs -> indexes.computeIfAbsent(lower(rs.getString(1)), k -> new HashSet<>()).add(rs.getString(2)));
		query(connection, "SELECT DISTINCT m.name, k.id, k.\"table\", k.on_delete FROM " + master
				+ " m JOIN pragma_foreign_key_list(m.name, ?1) k WHERE m.type = 'table' AND lower(k.\"table\") IN "
				+ in, schema, names, rs -> {
					ForeignKeyConstraint fk = new ForeignKeyConstraint(rs.getString(1) + "_fk_" + rs.getInt(2));
					fk.setSchemaName(schema);
					fk.setTableName(rs.getString(1));
					fk.setDeleteRule(CascadeRule.parse(rs.getString(4)));
					incoming.computeIfAbsent(lower(rs.getString(3)), k -> new ArrayList<>()).add(fk);
				});
		query(connection, "SELECT tbl_name, name, sql FROM " + master
				+ " WHERE type = 'trigger' AND ?1 IS NOT NULL AND lower(tbl_name) IN " + in, schema, names, rs -> {
					if (firesOnDelete(rs.getString(3))) {
						triggers.computeIfAbsent(lower(rs.getString(1)), k -> new ArrayList<>()).add(rs.getString(2));
					}
				});
		for (Table table : tables) {
			String key = lower(table.getName());
			String type = types.get(key);
			if (type == null) {
				continue;
			}
			List<RowPurgePlanIssue> issues = new ArrayList<>();
			boolean regular = "table".equals(type);
			if (!regular) {
				issues.add(new RowPurgePlanIssue(RowPurgePlanIssue.Severity.ERROR, RowPurgePlanIssue.Code.UNSUPPORTED,
						"Row purge does not delete from a SQLite object of type " + type));
			}
			// primary keys and unique constraints of SQLite are checked by each statement
			for (UniqueConstraint constraint : table.getConstraints().getUniqueConstraints()) {
				constraint.setEnforced(Boolean.TRUE).setValidated(Boolean.TRUE);
				constraint.setDeferrability(Deferrability.NotDeferrable);
			}
			Set<String> found = indexes.getOrDefault(key, Set.of());
			Set<String> rangeIndexes = new HashSet<>();
			for (Index index : table.getIndexes()) {
				if (found.contains(index.getName())) {
					rangeIndexes.add(index.getName());
				}
			}
			RowPurgeBatchStrategy strategy = !regular ? null
					: withoutRowid.contains(key) ? KEY_STRATEGY : ROWID_STRATEGY;
			RowPurgeTableMetadata metadata = new RowPurgeTableMetadata(table,
					regular ? RowPurgeTableMetadata.Kind.REGULAR : RowPurgeTableMetadata.Kind.UNSUPPORTED, strategy,
					rangeIndexes, incoming.getOrDefault(key, List.of()), triggers.getOrDefault(key, List.of()),
					issues);
			result.add(new Inspection(metadata, new TableIdentity(0, schema, table.getName(),
					SqliteMaintenanceSessionSupport.uid(schema, table.getName()))));
		}
	}

	/** @return whether the head of the trigger, before {@code BEGIN}, names {@code DELETE ON} */
	static boolean firesOnDelete(String sql) {
		if (sql == null) {
			return false;
		}
		int begin = sql.toUpperCase(Locale.ROOT).indexOf("BEGIN");
		return DELETE_TRIGGER.matcher(begin < 0 ? sql : sql.substring(0, begin)).find();
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		return SqliteMaintenanceSessionSupport.table(connection, schemaName, tableName);
	}

	@Override
	public RowPurgeStatement deleteStatement(RowPurgePlan plan) {
		RowPurgeStatement predicate = predicate(plan);
		String table = table(plan);
		List<String> key = plan.target().rowIdentityColumns();
		String identity;
		if (key.isEmpty()) {
			identity = "rowid";
		} else {
			List<String> quoted = key.stream().map(dialect::quoteIdentifier).toList();
			identity = quoted.size() == 1 ? quoted.getFirst() : "(" + String.join(", ", quoted) + ")";
		}
		String select = key.isEmpty() ? "rowid"
				: String.join(", ", key.stream().map(dialect::quoteIdentifier).toList());
		List<Object> parameters = new ArrayList<>(predicate.parameters());
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		parameters.addAll(predicate.parameters());
		return new RowPurgeStatement("DELETE FROM " + table + " WHERE " + identity + " IN (SELECT " + select
				+ " FROM " + table + " WHERE " + predicate.sql() + " LIMIT ?) AND " + predicate.sql(), parameters);
	}

	@Override
	public RowPurgeStatement countStatement(RowPurgePlan plan, CountMode mode) {
		RowPurgeStatement predicate = predicate(plan);
		if (mode == CountMode.EXACT) {
			return new RowPurgeStatement("SELECT COUNT(*) FROM " + table(plan) + " WHERE " + predicate.sql(),
					predicate.parameters());
		}
		List<Object> parameters = new ArrayList<>(predicate.parameters());
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		return new RowPurgeStatement(
				"SELECT COUNT(*) FROM (SELECT 1 FROM " + table(plan) + " WHERE " + predicate.sql() + " LIMIT ?)",
				parameters);
	}

	/**
	 * The shared predicate, with the expiry column compared in each storage form
	 * that sqlapp reads:
	 * <ul>
	 * <li>ISO-8601 text, against the cutoff as {@code date(?)} for a date,
	 * {@code datetime(?)} for a timestamp, and both sides through
	 * {@code datetime} for a timestamp with a time zone. SQLite orders every
	 * number before every text, so {@code column >= ''} selects the text
	 * values.</li>
	 * <li>An integer: Unix seconds below 10<sup>11</sup> in magnitude, otherwise
	 * epoch milliseconds, as the SQLite JDBC driver writes by default, against
	 * the cutoff taken in the time zone of the policy.</li>
	 * </ul>
	 * A real number, a Julian day, never matches, so such a row is kept.
	 */
	RowPurgeStatement predicate(RowPurgePlan plan) {
		RowPurgeStatement shared = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier);
		String column = dialect.quoteIdentifier(plan.target().expiryColumn());
		String head = column + " < ?";
		if (!shared.sql().startsWith(head) || shared.parameters().getFirst() != RowPurgeStatement.Marker.CUTOFF) {
			throw new IllegalStateException("The predicate does not start with the expiry column: " + shared.sql());
		}
		DataType type = plan.target().expiryType();
		String text = type == DataType.DATE ? column + " < date(?)"
				: type == DataType.TIMESTAMP_WITH_TIMEZONE ? "datetime(" + column + ") < datetime(?)"
						: column + " < datetime(?)";
		// each term is a range of the column, so that an index serves them all (MULTI-INDEX OR)
		String integer = " AND typeof(" + column + ") = 'integer')";
		String compare = "((" + column + " >= '' AND " + text + ") OR (" + column + " > -" + MILLISECOND_THRESHOLD
				+ " AND " + column + " < ?" + integer + " OR (" + column + " >= " + MILLISECOND_THRESHOLD + " AND "
				+ column + " < ?" + integer + " OR (" + column + " <= -" + MILLISECOND_THRESHOLD + " AND " + column
				+ " < ?" + integer + ")";
		RowPurgeStatement.EpochCutoff millis = new RowPurgeStatement.EpochCutoff(plan.policy().timeZone(), 1000);
		List<Object> parameters = new ArrayList<>();
		parameters.add(RowPurgeStatement.Marker.CUTOFF);
		parameters.add(new RowPurgeStatement.EpochCutoff(plan.policy().timeZone(), 1));
		parameters.add(millis);
		parameters.add(millis);
		parameters.addAll(shared.parameters().subList(1, shared.parameters().size()));
		return new RowPurgeStatement(compare + shared.sql().substring(head.length()), parameters);
	}

	@Override
	public boolean isInJvmRunLock() {
		return true;
	}

	/**
	 * By the primary result code: {@code SQLITE_BUSY} and {@code SQLITE_LOCKED}
	 * are a lock timeout, also when the JDBC query timeout ended the wait,
	 * {@code SQLITE_INTERRUPT} a statement timeout and {@code SQLITE_CONSTRAINT}
	 * a constraint.
	 */
	@Override
	public FailureKind classify(SQLException e) {
		int code = e.getErrorCode() & 0xff;
		if (code == SQLITE_BUSY || code == SQLITE_LOCKED) {
			return FailureKind.LOCK_TIMEOUT;
		}
		if (code == SQLITE_INTERRUPT) {
			return FailureKind.STATEMENT_TIMEOUT;
		}
		if (code == SQLITE_CONSTRAINT) {
			return FailureKind.CONSTRAINT;
		}
		return RowPurgeSupport.super.classify(e);
	}

	private String table(RowPurgePlan plan) {
		return dialect.quoteIdentifier(schema(plan.target().schemaName())) + "."
				+ dialect.quoteIdentifier(plan.target().tableName());
	}

	private static String schema(String schema) {
		return schema == null ? "main" : schema;
	}

	private static String lower(String name) {
		return name.toLowerCase(Locale.ROOT);
	}

	private static String in(int count) {
		StringBuilder builder = new StringBuilder("(");
		for (int i = 0; i < count; i++) {
			builder.append(i == 0 ? "?" : ", ?");
		}
		return builder.append(')').toString();
	}

	@FunctionalInterface
	private interface RowHandler {
		void row(ResultSet rs) throws SQLException;
	}

	/**
	 * Runs a query whose {@code ?1} is the schema and whose further parameters
	 * are the table names; a query that does not need the schema still names
	 * {@code ?1}.
	 */
	private static void query(Connection connection, String sql, String schema, List<String> names,
			RowHandler handler) throws SQLException {
		// SQLite numbers a plain ? after ?1 as 2, 3 and so on
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			statement.setString(1, schema);
			int index = 2;
			for (String name : names) {
				statement.setString(index++, name);
			}
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					handler.row(rs);
				}
			}
		}
	}
}
