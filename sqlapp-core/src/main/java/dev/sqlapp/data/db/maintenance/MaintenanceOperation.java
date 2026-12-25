package dev.sqlapp.data.db.maintenance;

/**
 * An operation of an apply that removes data or blocks a table, and so must be
 * allowed by the apply as well as by the policy. Operations that are not listed
 * here, such as creating partitions, need no permission of the apply.
 */
public enum MaintenanceOperation {

	/** Detach expired partitions. */
	PARTITION_DETACH(MaintenanceKind.PARTITIONS),
	/** Finish a pending concurrent detach recorded by an earlier run. */
	PARTITION_FINALIZE(MaintenanceKind.PARTITIONS),
	/** Drop an expired partition directly (ClickHouse, Vertica). */
	PARTITION_DROP(MaintenanceKind.PARTITIONS),
	/**
	 * Move an expired partition to another table directly (ClickHouse, Vertica).
	 */
	PARTITION_MOVE(MaintenanceKind.PARTITIONS),
	/** Move a table detached by an earlier run to the archive schema. */
	DETACHED_TABLE_ARCHIVE(MaintenanceKind.PARTITIONS),
	/** Drop a table detached by an earlier run. */
	DETACHED_TABLE_DROP(MaintenanceKind.PARTITIONS),
	/** Move rows of a new partition out of the default partition. */
	PARTITION_DEFAULT_ROW_MOVE(MaintenanceKind.PARTITIONS),
	/** Delete expired rows of a row purge policy with {@code action: DELETE}. */
	ROW_DELETE(MaintenanceKind.ROW_PURGE),
	/** Rebuild an index offline, which blocks the table. */
	INDEX_REBUILD_OFFLINE(MaintenanceKind.INDEXES),
	/** Delete old local run record directories during housekeeping. */
	RUN_RECORD_DELETE(MaintenanceKind.HOUSEKEEPING);

	private final MaintenanceKind kind;

	MaintenanceOperation(MaintenanceKind kind) {
		this.kind = kind;
	}

	/**
	 * @return the kind of maintenance the operation belongs to
	 */
	public MaintenanceKind kind() {
		return kind;
	}
}
