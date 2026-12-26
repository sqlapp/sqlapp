/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.purge;

import java.sql.Connection;
import java.util.List;
import java.util.Map;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.purge.MySqlRowPurgeSupport;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeBatchStrategy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlan;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;

/** Transactional TiDB DELETE LIMIT; TiKV replication does not use MySQL binary-log formats. */
public final class TiDbRowPurgeSupport extends MySqlRowPurgeSupport {
	private static final RowPurgeBatchStrategy STRATEGY = new RowPurgeBatchStrategy("tidb-delete-limit",
			RowPurgeBatchStrategy.Identity.NATIVE_LIMIT, false, true);
	public TiDbRowPurgeSupport(Dialect dialect) { super(dialect); }
	@Override
	protected String productLabel() { return "TiDB"; }
	@Override
	public RowPurgeBatchStrategy strategy() { return STRATEGY; }
	@Override
	public Map<String, String> executionSettings(Connection connection, RowPurgePlan plan) { return Map.of(); }
	@Override
	public List<RowPurgePlanIssue> executionIssues(Map<String, String> settings, RowPurgePlan plan) { return List.of(); }
}
