/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.yugabyte.purge;

import java.sql.Connection;

import dev.sqlapp.data.db.dialect.yugabyte.partition.YugabytePartitionApplySupport;

/**
 * Session operations of maintenance other than partition maintenance on
 * YugabyteDB: the run lock, timeouts, clock and cluster identity of partition
 * maintenance, so that every kind of maintenance excludes the others on a
 * table and the records of a cluster match through any node.
 * <p>
 * Row purge runs no DDL, so it does not need
 * {@value YugabytePartitionApplySupport#DDL_TRANSACTION_SETTING}, which
 * partition maintenance still checks through its own apply support.
 * </p>
 */
public class YugabyteMaintenanceSessionSupport extends YugabytePartitionApplySupport {

	/** Nothing keeps a run without DDL from changing the database. */
	@Override
	public String applyProblem(Connection connection) {
		return null;
	}
}
