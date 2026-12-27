/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.yugabyte.purge;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.purge.PostgresRowPurgeSupport;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeBatchStrategy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlan;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeStatement;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableMetadata;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;

/**
 * Row purge on YugabyteDB YSQL 15 (2025.2 and 2026.1). It is the PostgreSQL
 * support with the differences checked on YugabyteDB 2026.1:
 * <ul>
 * <li>YSQL has no {@code ctid} ({@code system column "ctid" is not supported
 * yet}), so a batch locks and deletes its rows by a non-null unique key, the
 * primary key first:
 *
 * <pre>
 * DELETE FROM s.t AS d WHERE (d.k1, d.k2) IN (SELECT c.k1, c.k2 FROM s.t AS c
 *   WHERE &lt;predicate on c&gt; LIMIT ? FOR UPDATE OF c [SKIP LOCKED])
 *   AND &lt;predicate on d&gt;
 * </pre>
 *
 * The outer delete reads the rows through the key index (a batched nested
 * loop). The primary key of a partitioned table holds the partition key and is
 * unique over all partitions, so the same statement serves partitioned
 * tables.</li>
 * <li>Table inheritance is a beta feature of YugabyteDB, and a key of the parent
 * does not hold in its children: a table with inheritance children is
 * reported as unsupported.</li>
 * <li>An index is a range index only when it is an {@code lsm} index without a
 * {@code HASH} column ({@code pg_index.indoption} bit 4). A single-column
 * index of YSQL is {@code HASH} unless it is declared {@code ASC} or
 * {@code DESC}, so it does not count for the expiry column.</li>
 * <li>The primary and unique keys of YSQL are always enforced, as on
 * PostgreSQL; the planner is told so, and deferrable keys are still not
 * used.</li>
 * <li>A wait for a row lock does not end at {@code lock_timeout}: with wait
 * queues it waits until the other transaction ends or
 * {@code statement_timeout} cancels the statement.</li>
 * </ul>
 * The run lock, timeouts, clock and cluster identity are those of
 * {@link dev.sqlapp.data.db.dialect.yugabyte.partition.YugabytePartitionApplySupport}.
 */
public class YugabyteRowPurgeSupport extends PostgresRowPurgeSupport {

	/**
	 * The batch strategy: the rows of a batch by their non-null unique key,
	 * locked with {@code FOR UPDATE}.
	 */
	public static final RowPurgeBatchStrategy KEY_STRATEGY = new RowPurgeBatchStrategy("yugabyte-key-for-update",
			RowPurgeBatchStrategy.Identity.UNIQUE_KEY, true, true);

	/** {@code INDOPTION_HASH} of YSQL in {@code pg_index.indoption}. */
	static final int INDOPTION_HASH = 4;

	public YugabyteRowPurgeSupport(Dialect dialect) {
		super(dialect);
	}

	/**
	 * The primary and unique keys read from the catalog are enforced; their
	 * deferrability comes from the catalog and is kept.
	 */
	@Override
	public List<Inspection> inspect(Connection connection, List<Table> tables) throws SQLException {
		for (Table table : tables) {
			for (UniqueConstraint constraint : table.getConstraints().getUniqueConstraints()) {
				if (constraint.getEnforced() == null) {
					constraint.setEnforced(Boolean.TRUE).setValidated(Boolean.TRUE);
				}
			}
		}
		return super.inspect(connection, tables);
	}

	@Override
	protected String rangeIndexCondition() {
		return "a.amname = 'lsm' AND x.indisvalid AND x.indisready AND x.indislive "
				+ "AND NOT EXISTS (SELECT 1 FROM pg_catalog.unnest(x.indoption::pg_catalog.int2[]) AS o(v) "
				+ "WHERE (o.v::int & " + INDOPTION_HASH + ") <> 0)";
	}

	@Override
	protected RowPurgeTableMetadata.Kind kind(String relkind, boolean hasSubclass, List<RowPurgePlanIssue> issues) {
		if ("r".equals(relkind) && hasSubclass) {
			issues.add(new RowPurgePlanIssue(RowPurgePlanIssue.Severity.ERROR, RowPurgePlanIssue.Code.UNSUPPORTED,
					"YugabyteDB row purge does not support tables with inheritance children"));
			return RowPurgeTableMetadata.Kind.UNSUPPORTED;
		}
		return super.kind(relkind, hasSubclass, issues);
	}

	@Override
	protected RowPurgeBatchStrategy strategy(RowPurgeTableMetadata.Kind kind, boolean hasSubclass) {
		return kind == RowPurgeTableMetadata.Kind.REGULAR || kind == RowPurgeTableMetadata.Kind.PARTITIONED
				? KEY_STRATEGY
				: null;
	}

	@Override
	public RowPurgeStatement deleteStatement(RowPurgePlan plan) {
		List<String> keys = plan.target().rowIdentityColumns();
		if (keys.isEmpty()) {
			throw new IllegalArgumentException("YugabyteDB row purge needs the key columns of the plan");
		}
		RowPurgeStatement candidates = RowPurgeStatement.predicate(plan, dialect()::quoteIdentifier, "c.");
		RowPurgeStatement target = RowPurgeStatement.predicate(plan, dialect()::quoteIdentifier, "d.");
		List<Object> parameters = new ArrayList<>(candidates.parameters());
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		parameters.addAll(target.parameters());
		String outer = columns(keys, "d.");
		String inner = columns(keys, "c.");
		String lock = " LIMIT ? FOR UPDATE OF c" + (plan.policy().execution().skipLocked() ? " SKIP LOCKED" : "");
		String sql = "DELETE FROM " + table(plan) + " AS d WHERE " + (keys.size() == 1 ? outer : "(" + outer + ")")
				+ " IN (SELECT " + inner + " FROM " + table(plan) + " AS c WHERE " + candidates.sql() + lock + ") AND "
				+ target.sql();
		return new RowPurgeStatement(sql, parameters);
	}

	private String columns(List<String> keys, String alias) {
		return String.join(", ", keys.stream().map(k -> alias + dialect().quoteIdentifier(k)).toList());
	}

	/**
	 * A lock wait of YugabyteDB can end with SQLSTATE {@code XX000} and a
	 * {@code Timed out waiting} message instead of {@code 55P03}.
	 */
	@Override
	public FailureKind classify(SQLException e) {
		if ("XX000".equals(e.getSQLState())) {
			String message = e.getMessage();
			return message != null && message.contains("Timed out waiting") ? FailureKind.LOCK_TIMEOUT
					: FailureKind.OTHER;
		}
		return super.classify(e);
	}
}
