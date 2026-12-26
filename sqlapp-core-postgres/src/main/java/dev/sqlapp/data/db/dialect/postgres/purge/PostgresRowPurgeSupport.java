/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-postgres.
 */
package dev.sqlapp.data.db.dialect.postgres.purge;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
 * Row purge on PostgreSQL 10 and later.
 * <p>
 * A batch selects at most {@code batchSize} matching rows and locks them with
 * {@code FOR UPDATE} ({@code FOR UPDATE SKIP LOCKED} with {@code skipLocked}),
 * and deletes those rows in the same statement while checking the predicate
 * again on them. A regular table without inheritance children uses the
 * {@code ctid} of the locked rows, which is valid only within the statement,
 * and needs no key ({@link #ROW_LOCATOR_STRATEGY}):
 * </p>
 *
 * <pre>
 * DELETE FROM s.t AS d WHERE d.ctid = ANY (ARRAY(SELECT c.ctid FROM s.t AS c
 *   WHERE &lt;predicate on c&gt; LIMIT ? FOR UPDATE OF c)) AND &lt;predicate on d&gt;
 * </pre>
 *
 * A {@code ctid} is not unique across partitions or inheritance children, so a
 * partitioned table and a table with inheritance children use a key instead
 * ({@link #KEY_STRATEGY}):
 *
 * <pre>
 * DELETE FROM s.t AS d WHERE (d.k) IN (SELECT c.k FROM s.t AS c
 *   WHERE &lt;predicate on c&gt; LIMIT ? FOR UPDATE OF c) AND &lt;predicate on d&gt;
 * </pre>
 *
 * The key is the primary key or another enforced, not deferrable unique key of
 * not null columns; such a table without one is {@code NO_UNIQUE_KEY}. In both
 * strategies a row whose expiry or filter values change before it is locked is
 * not deleted. With the {@code ctid}, a row that another transaction updates
 * while the batch waits for it is left for a later batch even when it still
 * matches, because its new version is not visible to the statement. All
 * metadata is read with five catalog queries, whatever the number of tables.
 */
public class PostgresRowPurgeSupport implements RowPurgeSupport {

	/** The batch strategy of partitioned tables and tables with inheritance children. */
	public static final RowPurgeBatchStrategy KEY_STRATEGY = new RowPurgeBatchStrategy("postgres-key-for-update",
			RowPurgeBatchStrategy.Identity.UNIQUE_KEY, true, true);

	/** The batch strategy of the other regular tables, by statement-local {@code ctid}. */
	public static final RowPurgeBatchStrategy ROW_LOCATOR_STRATEGY = new RowPurgeBatchStrategy(
			"postgres-ctid-for-update", RowPurgeBatchStrategy.Identity.STATEMENT_ROW_LOCATOR, true, false);

	private static final String TARGETS = "JOIN ROWS FROM (pg_catalog.unnest(?::text[]), pg_catalog.unnest(?::text[])) AS w(s, t) "
			+ "ON n.nspname = w.s AND c.relname = w.t ";

	private final Dialect dialect;

	public PostgresRowPurgeSupport(Dialect dialect) {
		this.dialect = dialect;
	}

	@Override
	public List<Inspection> inspect(Connection connection, List<Table> tables) throws SQLException {
		if (tables.isEmpty()) {
			return List.of();
		}
		Map<String, Object[]> found = new HashMap<>();
		query(connection,
				"SELECT n.nspname, c.relname, c.oid, c.relkind::text, c.relhassubclass FROM pg_catalog.pg_class c "
						+ "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace " + TARGETS,
				tables, rs -> found.put(key(rs.getString(1), rs.getString(2)),
						new Object[] { rs.getLong(3), rs.getString(4), rs.getBoolean(5) }));
		Map<String, Set<String>> indexes = new HashMap<>();
		query(connection, "SELECT n.nspname, c.relname, i.relname FROM pg_catalog.pg_index x "
				+ "JOIN pg_catalog.pg_class c ON c.oid = x.indrelid "
				+ "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
				+ "JOIN pg_catalog.pg_class i ON i.oid = x.indexrelid JOIN pg_catalog.pg_am a ON a.oid = i.relam "
				+ TARGETS + "WHERE a.amname = 'btree' AND x.indisvalid AND x.indisready AND x.indislive "
				+ "AND x.indpred IS NULL AND x.indexprs IS NULL", tables,
				rs -> indexes.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new HashSet<>())
						.add(rs.getString(3)));
		boolean parents = connection.getMetaData().getDatabaseMajorVersion() >= 11;
		Map<String, List<ForeignKeyConstraint>> incoming = new HashMap<>();
		query(connection, "SELECT n.nspname, c.relname, k.conname, rn.nspname, r.relname, k.confdeltype::text "
				+ "FROM pg_catalog.pg_constraint k JOIN pg_catalog.pg_class c ON c.oid = k.confrelid "
				+ "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
				+ "JOIN pg_catalog.pg_class r ON r.oid = k.conrelid "
				+ "JOIN pg_catalog.pg_namespace rn ON rn.oid = r.relnamespace " + TARGETS + "WHERE k.contype = 'f'"
				// the copies of a foreign key on partitions belong to one key
				+ (parents ? " AND k.conparentid = 0" : ""), tables, rs -> {
					ForeignKeyConstraint fk = new ForeignKeyConstraint(rs.getString(3));
					fk.setSchemaName(rs.getString(4));
					fk.setTableName(rs.getString(5));
					fk.setDeleteRule(deleteRule(rs.getString(6)));
					incoming.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new ArrayList<>()).add(fk);
				});
		Map<String, List<String>> triggers = new HashMap<>();
		query(connection, "SELECT n.nspname, c.relname, 'trigger ' || t.tgname FROM pg_catalog.pg_trigger t "
				+ "JOIN pg_catalog.pg_class c ON c.oid = t.tgrelid "
				+ "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace " + TARGETS
				+ "WHERE NOT t.tgisinternal AND (t.tgtype::int & 8) <> 0 "
				+ "UNION ALL SELECT n.nspname, c.relname, 'rule ' || r.rulename FROM pg_catalog.pg_rewrite r "
				+ "JOIN pg_catalog.pg_class c ON c.oid = r.ev_class "
				+ "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace " + TARGETS + "WHERE r.ev_type = '4'",
				tables, tables,
				rs -> triggers.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new ArrayList<>())
						.add(rs.getString(3)));
		Map<String, Deferrability> deferrability = new HashMap<>();
		query(connection,
				"SELECT n.nspname, c.relname, k.conname, k.condeferrable, k.condeferred "
						+ "FROM pg_catalog.pg_constraint k JOIN pg_catalog.pg_class c ON c.oid = k.conrelid "
						+ "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace " + TARGETS
						+ "WHERE k.contype IN ('p', 'u')",
				tables, rs -> deferrability.put(key(rs.getString(1), rs.getString(2)) + "\n" + rs.getString(3),
						Deferrability.getDeferrability(rs.getBoolean(4), rs.getBoolean(5))));
		List<Inspection> result = new ArrayList<>();
		for (Table table : tables) {
			String key = key(table.getSchemaName(), table.getName());
			Object[] row = found.get(key);
			if (row == null) {
				continue;
			}
			String kind = (String) row[1];
			RowPurgeTableMetadata.Kind tableKind = switch (kind) {
			case "r" -> RowPurgeTableMetadata.Kind.REGULAR;
			case "p" -> RowPurgeTableMetadata.Kind.PARTITIONED;
			default -> RowPurgeTableMetadata.Kind.UNSUPPORTED;
			};
			for (UniqueConstraint constraint : table.getConstraints().getUniqueConstraints()) {
				Deferrability read = deferrability.get(key + "\n" + constraint.getName());
				if (read != null) {
					// unique keys and primary keys of PostgreSQL are always enforced
					constraint.setEnforced(Boolean.TRUE);
					constraint.setDeferrability(read);
				}
			}
			Set<String> usable = indexes.getOrDefault(key, Set.of());
			Set<String> rangeIndexes = new HashSet<>();
			for (Index index : table.getIndexes()) {
				if (usable.contains(index.getName())) {
					rangeIndexes.add(index.getName());
				}
			}
			// relhassubclass may stay true after the children are dropped: the key is then used
			RowPurgeBatchStrategy strategy = switch (tableKind) {
			case REGULAR -> (Boolean) row[2] ? KEY_STRATEGY : ROW_LOCATOR_STRATEGY;
			case PARTITIONED -> KEY_STRATEGY;
			default -> null;
			};
			RowPurgeTableMetadata metadata = new RowPurgeTableMetadata(table, tableKind, strategy, rangeIndexes,
					incoming.getOrDefault(key, List.of()), triggers.getOrDefault(key, List.of()),
					List.<RowPurgePlanIssue>of());
			result.add(
					new Inspection(metadata, new TableIdentity((Long) row[0], table.getSchemaName(), table.getName())));
		}
		return result;
	}

	private static CascadeRule deleteRule(String code) {
		return switch (code) {
		case "a" -> CascadeRule.None;
		case "r" -> CascadeRule.Restrict;
		case "c" -> CascadeRule.Cascade;
		case "n" -> CascadeRule.SetNull;
		case "d" -> CascadeRule.SetDefault;
		default -> null;
		};
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		if (schemaName == null || tableName == null) {
			return null;
		}
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT c.oid FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
						+ "WHERE n.nspname = ? AND c.relname = ? AND c.relkind IN ('r', 'p')")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() ? new TableIdentity(rs.getLong(1), schemaName, tableName) : null;
			}
		}
	}

	@Override
	public RowPurgeStatement deleteStatement(RowPurgePlan plan) {
		if (ROW_LOCATOR_STRATEGY.id().equals(plan.target().batchStrategy())) {
			return rowLocatorDeleteStatement(plan);
		}
		List<String> keys = plan.target().rowIdentityColumns();
		RowPurgeStatement candidates = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier, "c.");
		RowPurgeStatement target = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier, "d.");
		List<Object> parameters = new ArrayList<>(candidates.parameters());
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		parameters.addAll(target.parameters());
		String sql = "DELETE FROM " + table(plan) + " AS d WHERE " + columns(keys, "d.") + " IN (SELECT "
				+ String.join(", ", keys.stream().map(k -> "c." + dialect.quoteIdentifier(k)).toList()) + " FROM "
				+ table(plan) + " AS c WHERE " + candidates.sql() + " LIMIT ? FOR UPDATE OF c"
				+ (plan.policy().execution().skipLocked() ? " SKIP LOCKED" : "") + ") AND " + target.sql();
		return new RowPurgeStatement(sql, parameters);
	}

	private RowPurgeStatement rowLocatorDeleteStatement(RowPurgePlan plan) {
		RowPurgeStatement candidates = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier, "c.");
		RowPurgeStatement target = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier, "d.");
		List<Object> parameters = new ArrayList<>(candidates.parameters());
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		parameters.addAll(target.parameters());
		String sql = "DELETE FROM " + table(plan) + " AS d WHERE d.ctid = ANY (ARRAY(SELECT c.ctid FROM " + table(plan)
				+ " AS c WHERE " + candidates.sql() + " LIMIT ? FOR UPDATE OF c"
				+ (plan.policy().execution().skipLocked() ? " SKIP LOCKED" : "") + ")) AND " + target.sql();
		return new RowPurgeStatement(sql, parameters);
	}

	private String columns(List<String> keys, String alias) {
		List<String> names = keys.stream().map(k -> alias + dialect.quoteIdentifier(k)).toList();
		return names.size() == 1 ? names.getFirst() : "(" + String.join(", ", names) + ")";
	}

	@Override
	public RowPurgeStatement countStatement(RowPurgePlan plan, CountMode mode) {
		RowPurgeStatement predicate = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier);
		if (mode == CountMode.EXACT) {
			return new RowPurgeStatement("SELECT pg_catalog.count(*) FROM " + table(plan) + " WHERE " + predicate.sql(),
					predicate.parameters());
		}
		List<Object> parameters = new ArrayList<>(predicate.parameters());
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		return new RowPurgeStatement("SELECT pg_catalog.count(*) FROM (SELECT 1 FROM " + table(plan) + " WHERE "
				+ predicate.sql() + " LIMIT ?) s", parameters);
	}

	/**
	 * Needs {@code SELECT} and {@code DELETE} on the table, and {@code UPDATE} on a
	 * column of it for the row locks of {@code FOR UPDATE}.
	 */
	@Override
	public String permissionProblem(Connection connection, TableIdentity table) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT pg_catalog.has_table_privilege(?::oid, 'SELECT'), pg_catalog.has_table_privilege(?::oid, 'DELETE'), "
						+ "pg_catalog.has_any_column_privilege(?::oid, 'UPDATE')")) {
			for (int i = 1; i <= 3; i++) {
				statement.setLong(i, table.id());
			}
			try (ResultSet rs = statement.executeQuery()) {
				rs.next();
				List<String> missing = new ArrayList<>();
				if (!rs.getBoolean(1)) {
					missing.add("SELECT");
				}
				if (!rs.getBoolean(2)) {
					missing.add("DELETE");
				}
				if (!rs.getBoolean(3)) {
					missing.add("UPDATE (for FOR UPDATE)");
				}
				return missing.isEmpty() ? null
						: "The user lacks " + String.join(", ", missing) + " on " + table.schemaName() + "."
								+ table.tableName();
			}
		}
	}

	@Override
	public FailureKind classify(SQLException e) {
		String state = e.getSQLState();
		if ("55P03".equals(state)) {
			return FailureKind.LOCK_TIMEOUT;
		}
		if (state != null && state.startsWith("57P")) {
			return FailureKind.CONNECTION;
		}
		return RowPurgeSupport.super.classify(e);
	}

	private String table(RowPurgePlan plan) {
		return dialect.quoteIdentifier(plan.target().schemaName()) + "."
				+ dialect.quoteIdentifier(plan.target().tableName());
	}

	private static String key(String schema, String table) {
		return schema + "\n" + table;
	}

	@FunctionalInterface
	private interface RowHandler {
		void row(ResultSet rs) throws SQLException;
	}

	private static void query(Connection connection, String sql, List<Table> tables, RowHandler handler)
			throws SQLException {
		query(connection, sql, tables, null, handler);
	}

	/** Binds the target arrays once, or twice for a union of two target joins. */
	private static void query(Connection connection, String sql, List<Table> tables, List<Table> again,
			RowHandler handler) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			String[] schemas = tables.stream().map(Table::getSchemaName).toArray(String[]::new);
			String[] names = tables.stream().map(Table::getName).toArray(String[]::new);
			Array schemaArray = connection.createArrayOf("text", schemas);
			Array nameArray = connection.createArrayOf("text", names);
			statement.setArray(1, schemaArray);
			statement.setArray(2, nameArray);
			if (again != null) {
				statement.setArray(3, schemaArray);
				statement.setArray(4, nameArray);
			}
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					handler.row(rs);
				}
			}
		}
	}
}
