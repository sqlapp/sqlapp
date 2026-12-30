package dev.sqlapp.data.db.maintenance.partition;

/**
 * A partition maintenance operation, used to report what a dialect can do.
 */
public enum PartitionOperation {
	/** Create a RANGE partition. */
	CREATE_RANGE,
	/**
	 * Create a RANGE partition and move the rows of its range out of the default
	 * partition in the same transaction.
	 */
	CREATE_RANGE_MOVING_DEFAULT_ROWS,
	/** Create a RANGE partition whose bound uses MINVALUE or MAXVALUE. */
	CREATE_RANGE_UNBOUNDED,
	/** Create a LIST partition. */
	CREATE_LIST,
	/** Create a HASH partition. */
	CREATE_HASH,
	/** Create a default partition. */
	CREATE_DEFAULT,
	/** Detach a partition. */
	DETACH,
	/** Detach a partition without blocking the parent. */
	DETACH_CONCURRENTLY,
	/** Drop an active expired partition directly. */
	DROP_PARTITION,
	/** Move an active expired partition directly into an archive table. */
	MOVE_PARTITION,
	/** Move a detached table to another schema. */
	ARCHIVE_TABLE,
	/** Drop a detached table. */
	DROP_TABLE,
	/** Initialize an empty non-partitioned table as a RANGE-partitioned table. */
	INITIALIZE,
	/** Initialize and maintain a RANGE-partitioned table with HASH subpartitioning. */
	INITIALIZE_HASH_SUBPARTITION
}
