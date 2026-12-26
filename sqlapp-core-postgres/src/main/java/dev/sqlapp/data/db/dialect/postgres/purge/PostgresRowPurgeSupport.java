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
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;

/**
 * Row purge on PostgreSQL 10 and later.
 * <p>
 * A batch selects at most {@code batchSize} matching rows and locks them with
 * {@code FOR UPDATE} ({@code FOR UPDATE SKIP LOCKED} with {@code skipLocked}),
 * and deletes those rows in the same statement by their location, which is
 * valid only within the statement, while checking the predicate again on them.
 * No key is needed. A regular table without inheritance children uses the
 * {@code ctid} ({@link #ROW_LOCATOR_STRATEGY}):
 * </p>
 *
 * <pre>
 * DELETE FROM s.t AS d WHERE d.ctid = ANY (ARRAY(SELECT c.ctid FROM s.t AS c
 *   WHERE &lt;predicate on c&gt; LIMIT ? FOR UPDATE OF c)) AND &lt;predicate on d&gt;
 * </pre>
 *
 * A {@code ctid} is not unique across partitions or inheritance children, so a
 * partitioned table and a table with inheritance children use the pair of
 * {@code tableoid} and {@code ctid} ({@link #TABLE_ROW_LOCATOR_STRATEGY}). The
 * {@code ctid} array keeps the TID scan of each partition, and the pair, as
 * text because {@code tid} has no hash support before PostgreSQL 14, keeps a
 * row of another partition at the same {@code ctid}:
 *
 * <pre>
 * WITH b (o, l) AS (SELECT c.tableoid, c.ctid FROM s.t AS c
 *   WHERE &lt;predicate on c&gt; LIMIT ? FOR UPDATE OF c)
 * DELETE FROM s.t AS d WHERE d.ctid = ANY (ARRAY(SELECT l FROM b))
 *   AND (d.tableoid::text || ',' || d.ctid::text) IN (SELECT o::text || ',' || l::text FROM b)
 *   AND &lt;predicate on d&gt;
 * </pre>
 *
 * A row whose expiry or filter values change before it is locked is not
 * deleted. A row that another transaction updates while the batch waits for it
 * is left for a later batch even when it still matches, because its new
 * version is not visible to the statement. All metadata is read with four
 * catalog queries, whatever the number of tables.
 */
public class PostgresRowPurgeSupport implements RowPurgeSupport {

	/** The batch strategy of regular tables without inheritance children, by {@code ctid}. */
	public static final RowPurgeBatchStrategy ROW_LOCATOR_STRATEGY = new RowPurgeBatchStrategy(
			"postgres-ctid-for-update", RowPurgeBatchStrategy.Identity.STATEMENT_ROW_LOCATOR, true, false);

	/**
	 * The batch strategy of partitioned tables and tables with inheritance
	 * children, by {@code tableoid} and {@code ctid}.
	 */
	public static final RowPurgeBatchStrategy TABLE_ROW_LOCATOR_STRATEGY = new RowPurgeBatchStrategy(
			"postgres-tableoid-ctid-for-update", RowPurgeBatchStrategy.Identity.STATEMENT_ROW_LOCATOR, true, true);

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
		String targets = targets();
		Map<String, Object[]> found = new HashMap<>();
		query(connection,
				"SELECT n.nspname, c.relname, c.oid, " + relkindColumn() + ", c.relhassubclass FROM pg_catalog.pg_class c "
						+ "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace " + targets,
				tables, rs -> found.put(key(rs.getString(1), rs.getString(2)),
						new Object[] { rs.getLong(3), rs.getString(4), bool(rs, 5) }));
		Map<String, Set<String>> indexes = new HashMap<>();
		query(connection, "SELECT n.nspname, c.relname, i.relname FROM pg_catalog.pg_index x "
				+ "JOIN pg_catalog.pg_class c ON c.oid = x.indrelid "
				+ "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
				+ "JOIN pg_catalog.pg_class i ON i.oid = x.indexrelid JOIN pg_catalog.pg_am a ON a.oid = i.relam "
				+ targets + "WHERE " + rangeIndexCondition() + " AND x.indpred IS NULL AND x.indexprs IS NULL", tables,
				rs -> indexes.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new HashSet<>())
						.add(rs.getString(3)));
		boolean parents = connection.getMetaData().getDatabaseMajorVersion() >= 11;
		Map<String, List<ForeignKeyConstraint>> incoming = new HashMap<>();
		query(connection, "SELECT n.nspname, c.relname, k.conname, rn.nspname, r.relname, k.confdeltype::text "
				+ "FROM pg_catalog.pg_constraint k JOIN pg_catalog.pg_class c ON c.oid = k.confrelid "
				+ "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
				+ "JOIN pg_catalog.pg_class r ON r.oid = k.conrelid "
				+ "JOIN pg_catalog.pg_namespace rn ON rn.oid = r.relnamespace " + targets + "WHERE k.contype = 'f'"
				// the copies of a foreign key on partitions belong to one key
				+ (parents ? " AND k.conparentid = 0" : ""), tables, rs -> {
					ForeignKeyConstraint fk = new ForeignKeyConstraint(rs.getString(3));
					fk.setSchemaName(rs.getString(4));
					fk.setTableName(rs.getString(5));
					fk.setDeleteRule(deleteRule(rs.getString(6)));
					incoming.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new ArrayList<>()).add(fk);
				});
		Map<String, List<String>> triggers = new HashMap<>();
		// no || : it is OR in a MySQL-compatible (B) database of openGauss
		query(connection, "SELECT n.nspname, c.relname, 'trigger', t.tgname FROM pg_catalog.pg_trigger t "
				+ "JOIN pg_catalog.pg_class c ON c.oid = t.tgrelid "
				+ "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace " + targets
				+ "WHERE NOT t.tgisinternal AND (t.tgtype::int & 8) <> 0 "
				+ "UNION ALL SELECT n.nspname, c.relname, 'rule', r.rulename FROM pg_catalog.pg_rewrite r "
				+ "JOIN pg_catalog.pg_class c ON c.oid = r.ev_class "
				+ "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace " + targets + "WHERE r.ev_type = '4'",
				tables, tables,
				rs -> triggers.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new ArrayList<>())
						.add(rs.getString(3) + " " + rs.getString(4)));
		List<Inspection> result = new ArrayList<>();
		for (Table table : tables) {
			String key = key(table.getSchemaName(), table.getName());
			Object[] row = found.get(key);
			if (row == null) {
				continue;
			}
			List<RowPurgePlanIssue> tableIssues = new ArrayList<>();
			RowPurgeTableMetadata.Kind tableKind = kind((String) row[1], (Boolean) row[2], tableIssues);
			Set<String> usable = indexes.getOrDefault(key, Set.of());
			Set<String> rangeIndexes = new HashSet<>();
			for (Index index : table.getIndexes()) {
				if (usable.contains(index.getName())) {
					rangeIndexes.add(index.getName());
				}
			}
			RowPurgeBatchStrategy strategy = strategy(tableKind, (Boolean) row[2]);
			RowPurgeTableMetadata metadata = new RowPurgeTableMetadata(table, tableKind, strategy, rangeIndexes,
					incoming.getOrDefault(key, List.of()), triggers.getOrDefault(key, List.of()),
					List.copyOf(tableIssues));
			result.add(
					new Inspection(metadata, new TableIdentity((Long) row[0], table.getSchemaName(), table.getName())));
		}
		return result;
	}

	/**
	 * The join of the catalog queries with the requested tables: two text array
	 * parameters, of schema and table names, matched to {@code n.nspname} and
	 * {@code c.relname}, followed by a space.
	 *
	 * @return an SQL join
	 */
	protected String targets() {
		return TARGETS;
	}

	/**
	 * The column of the first catalog query that {@link #kind} reads, an
	 * expression on {@code pg_class c}.
	 *
	 * @return an SQL expression of type text
	 */
	protected String relkindColumn() {
		return "c.relkind::text";
	}

	/**
	 * The condition on the index {@code x} ({@code pg_index}) and its access
	 * method {@code a} that makes an index usable for a range of the expiry
	 * column: a valid, ready and live B-tree. Partial and expression indexes are
	 * always left out.
	 *
	 * @return an SQL condition
	 */
	protected String rangeIndexCondition() {
		return "a.amname = 'btree' AND x.indisvalid AND x.indisready AND x.indislive";
	}

	/**
	 * The kind of a table from its {@code relkind}.
	 *
	 * @param relkind     {@code pg_class.relkind}, or the value of
	 *                    {@link #relkindColumn()}
	 * @param hasSubclass {@code pg_class.relhassubclass}: the table has, or had,
	 *                    partitions or inheritance children
	 * @param issues      the issues of the table, to add to
	 * @return the kind
	 */
	protected RowPurgeTableMetadata.Kind kind(String relkind, boolean hasSubclass, List<RowPurgePlanIssue> issues) {
		return switch (relkind) {
		case "r" -> RowPurgeTableMetadata.Kind.REGULAR;
		case "p" -> RowPurgeTableMetadata.Kind.PARTITIONED;
		default -> RowPurgeTableMetadata.Kind.UNSUPPORTED;
		};
	}

	/**
	 * The batch strategy of a table. {@code relhassubclass} may stay true after
	 * the children are dropped: the pair with {@code tableoid} is then used.
	 *
	 * @param kind        the kind of {@link #kind}
	 * @param hasSubclass {@code pg_class.relhassubclass}
	 * @return the strategy, or {@code null} when none applies
	 */
	protected RowPurgeBatchStrategy strategy(RowPurgeTableMetadata.Kind kind, boolean hasSubclass) {
		return switch (kind) {
		case REGULAR -> hasSubclass ? TABLE_ROW_LOCATOR_STRATEGY : ROW_LOCATOR_STRATEGY;
		case PARTITIONED -> TABLE_ROW_LOCATOR_STRATEGY;
		default -> null;
		};
	}

	/** @return the dialect of the statements */
	protected Dialect dialect() {
		return dialect;
	}

	/**
	 * @param plan the plan
	 * @return the quoted schema and table name of the target
	 */
	protected String table(RowPurgePlan plan) {
		return dialect.quoteIdentifier(plan.target().schemaName()) + "."
				+ dialect.quoteIdentifier(plan.target().tableName());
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
		RowPurgeStatement candidates = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier, "c.");
		RowPurgeStatement target = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier, "d.");
		List<Object> parameters = new ArrayList<>(candidates.parameters());
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		parameters.addAll(target.parameters());
		String lock = " LIMIT ? FOR UPDATE OF c" + (plan.policy().execution().skipLocked() ? " SKIP LOCKED" : "");
		String sql;
		if (ROW_LOCATOR_STRATEGY.id().equals(plan.target().batchStrategy())) {
			sql = "DELETE FROM " + table(plan) + " AS d WHERE d.ctid = ANY (ARRAY(SELECT c.ctid FROM " + table(plan)
					+ " AS c WHERE " + candidates.sql() + lock + ")) AND " + target.sql();
		} else {
			sql = "WITH b (o, l) AS (SELECT c.tableoid, c.ctid FROM " + table(plan) + " AS c WHERE " + candidates.sql()
					+ lock + ") DELETE FROM " + table(plan) + " AS d WHERE d.ctid = ANY (ARRAY(SELECT l FROM b)) "
					+ "AND pg_catalog.concat(d.tableoid::text, ',', d.ctid::text) IN "
					+ "(SELECT pg_catalog.concat(o::text, ',', l::text) FROM b) AND "
					+ target.sql();
		}
		return new RowPurgeStatement(sql, parameters);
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
				if (!bool(rs, 1)) {
					missing.add("SELECT");
				}
				if (!bool(rs, 2)) {
					missing.add("DELETE");
				}
				if (!bool(rs, 3)) {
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

	/**
	 * Reads a boolean as its text: {@code t} or {@code true}, or {@code 1}, which
	 * a MySQL-compatible (B) database of openGauss returns and the driver reads
	 * as {@code false}.
	 */
	public static boolean bool(ResultSet rs, int column) throws SQLException {
		String value = rs.getString(column);
		return value != null && (value.equals("t") || value.equalsIgnoreCase("true") || value.equals("1"));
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
