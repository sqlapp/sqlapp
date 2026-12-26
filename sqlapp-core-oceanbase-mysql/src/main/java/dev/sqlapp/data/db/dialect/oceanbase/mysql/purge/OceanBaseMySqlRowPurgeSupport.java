/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.purge;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.purge.MySqlRowPurgeSupport;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeBatchStrategy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlan;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableMetadata;
import dev.sqlapp.data.schemas.Table;

/**
 * Row purge on OceanBase 4.2+ MySQL mode.
 * <p>
 * Executes batched {@code DELETE FROM db.t WHERE <predicate> LIMIT ?} on
 * regular and partitioned tables. OceanBase uses Paxos/clog replication rather
 * than MySQL statement-based binary logging and has no {@code sql_log_bin}
 * session variable, so binary-log format checks are skipped.
 */
public class OceanBaseMySqlRowPurgeSupport extends MySqlRowPurgeSupport {
	/** The batch strategy of OceanBase MySQL mode. */
	public static final RowPurgeBatchStrategy STRATEGY = new RowPurgeBatchStrategy("oceanbase-delete-limit",
			RowPurgeBatchStrategy.Identity.NATIVE_LIMIT, false, true);

	private static final int ER_LOCK_WAIT_TIMEOUT = 1205;
	private static final int OB_TRANS_TIMEOUT = 6003;
	private static final int ER_LOCK_DEADLOCK = 1213;
	private static final int OB_TIMEOUT = 4012;
	private static final int ER_QUERY_INTERRUPTED = 1317;
	private static final int ER_QUERY_TIMEOUT = 3024;
	private static final int ER_FILSORT_ABORT = 1028;
	private static final int ER_ROW_IS_REFERENCED = 1451;

	/**
	 * Creates the row purge support.
	 *
	 * @param dialect OceanBase MySQL-mode dialect
	 */
	public OceanBaseMySqlRowPurgeSupport(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected String productLabel() {
		return "OceanBase MySQL";
	}

	@Override
	public RowPurgeBatchStrategy strategy() {
		return STRATEGY;
	}

	@Override
	public List<Inspection> inspect(final Connection connection, final List<Table> tables) throws SQLException {
		final List<Inspection> inspections = super.inspect(connection, tables);
		if (inspections.isEmpty()) {
			return inspections;
		}
		// OceanBase may omit "partitioned" from INFORMATION_SCHEMA.TABLES.CREATE_OPTIONS;
		// confirm partitioned tables with one batched query on INFORMATION_SCHEMA.PARTITIONS.
		final Set<String> partitioned = new HashSet<>();
		final StringBuilder in = new StringBuilder("(");
		for (int i = 0; i < tables.size(); i++) {
			in.append(i == 0 ? "(?, ?)" : ", (?, ?)");
		}
		in.append(')');
		query(connection,
				"SELECT DISTINCT TABLE_SCHEMA, TABLE_NAME FROM information_schema.PARTITIONS "
						+ "WHERE PARTITION_NAME IS NOT NULL AND (TABLE_SCHEMA, TABLE_NAME) IN " + in,
				tables, rs -> partitioned.add(key(rs.getString(1), rs.getString(2))));
		if (partitioned.isEmpty()) {
			return inspections;
		}
		return inspections.stream().map(inspection -> {
			final RowPurgeTableMetadata metadata = inspection.metadata();
			if (metadata.kind() == RowPurgeTableMetadata.Kind.REGULAR
					&& partitioned.contains(key(metadata.table().getSchemaName(), metadata.table().getName()))) {
				return new Inspection(new RowPurgeTableMetadata(metadata.table(),
						RowPurgeTableMetadata.Kind.PARTITIONED, metadata.strategy(), metadata.rangeIndexNames(),
						metadata.incomingForeignKeys(), metadata.deleteTriggerNames(), metadata.issues()),
						inspection.identity());
			}
			return inspection;
		}).toList();
	}

	@Override
	public Map<String, String> executionSettings(final Connection connection, final RowPurgePlan plan) {
		return Map.of();
	}

	@Override
	public List<RowPurgePlanIssue> executionIssues(final Map<String, String> settings, final RowPurgePlan plan) {
		return List.of();
	}

	@Override
	public FailureKind classify(final SQLException e) {
		final int code = e.getErrorCode();
		if (code == ER_LOCK_WAIT_TIMEOUT || code == OB_TRANS_TIMEOUT) {
			return FailureKind.LOCK_TIMEOUT;
		}
		if (code == ER_LOCK_DEADLOCK) {
			return FailureKind.DEADLOCK;
		}
		if (code == OB_TIMEOUT || code == ER_QUERY_TIMEOUT || code == ER_QUERY_INTERRUPTED || code == ER_FILSORT_ABORT
				|| e instanceof SQLTimeoutException) {
			return FailureKind.STATEMENT_TIMEOUT;
		}
		if (code == ER_ROW_IS_REFERENCED) {
			return FailureKind.CONSTRAINT;
		}
		return super.classify(e);
	}
}
