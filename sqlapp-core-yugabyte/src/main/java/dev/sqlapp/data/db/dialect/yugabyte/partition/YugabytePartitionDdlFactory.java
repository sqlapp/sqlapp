/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.yugabyte.partition;

import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.partition.PostgresPartitionDdlFactory;
import dev.sqlapp.data.db.maintenance.partition.PartitionOperation;

/**
 * Partition DDL of YugabyteDB YSQL. A concurrent detach is not offered: its
 * behavior is not verified on YugabyteDB, and {@code DETACH PARTITION ...
 * FINALIZE} fails there with SQLSTATE {@code 0A000}. Without
 * {@link PartitionOperation#DETACH_CONCURRENTLY} a plan does not finish pending
 * detaches either. Moving rows out of a default partition
 * ({@link PartitionOperation#CREATE_RANGE_MOVING_DEFAULT_ROWS}) is offered: its
 * {@code LOCK TABLE ... IN SHARE ROW EXCLUSIVE MODE} needs table-level locks
 * ({@code enable_object_locking_for_table_locks}), without which the move fails
 * with {@code 0A000} and rolls back.
 */
public class YugabytePartitionDdlFactory extends PostgresPartitionDdlFactory {

	public YugabytePartitionDdlFactory(Dialect dialect) {
		super(dialect);
	}

	@Override
	public Set<PartitionOperation> supportedOperations() {
		Set<PartitionOperation> operations = super.supportedOperations();
		operations.remove(PartitionOperation.DETACH_CONCURRENTLY);
		operations.remove(PartitionOperation.INITIALIZE);
		operations.remove(PartitionOperation.INITIALIZE_HASH_SUBPARTITION);
		return operations;
	}
}
