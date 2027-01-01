package dev.sqlapp.data.db.maintenance.partition;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.schemas.Table;

/**
 * Database operations of applying partition maintenance. Each dialect that
 * supports applying returns an implementation from
 * {@link dev.sqlapp.data.db.dialect.Dialect#createPartitionApplySupport()}. The
 * SQL of these operations stays in the dialect. The session operations shared
 * with the other kinds of maintenance come from
 * {@link MaintenanceSessionSupport}.
 */
public interface PartitionApplySupport extends MaintenanceSessionSupport {

	/**
	 * Checks, for the user of the connection, the permissions to add partitions to
	 * the table in the schema.
	 */
	PermissionCheck checkPermissions(Connection connection, TableIdentity parent, String partitionSchemaName)
			throws SQLException;

	/**
	 * Checks, for the user of the connection, the permissions to initialize a
	 * non-partitioned table as a partitioned table. Defaults to
	 * {@link #checkPermissions(Connection, TableIdentity, String)}.
	 */
	default PermissionCheck checkInitializePermissions(Connection connection, TableIdentity parent,
			String partitionSchemaName) throws SQLException {
		return checkPermissions(connection, parent, partitionSchemaName);
	}

	/**
	 * Probes whether a table is empty using a single-row check (never
	 * {@code COUNT(*)}), returning an approximate row count from catalog statistics
	 * when non-empty.
	 */
	default EmptyTableCheck checkTableEmpty(Connection connection, String schemaName, String tableName)
			throws SQLException {
		throw new UnsupportedOperationException("Empty-table probe is not supported");
	}

	/**
	 * Checks live-database blockers for empty-table initialization (for example,
	 * PostgreSQL dependent views, materialized views, rules, RLS policies,
	 * publications, or user triggers).
	 */
	default List<PartitionPlanIssue> checkInitializeBlockers(Connection connection, Table table, PartitionPolicy policy)
			throws SQLException {
		return List.of();
	}

	/**
	 * Result of a single-row emptiness probe on a table.
	 *
	 * @param empty           {@code true} when the table has no rows
	 * @param approximateRows approximate row count from catalog statistics when
	 *                        known, or {@code null}
	 */
	record EmptyTableCheck(boolean empty, Long approximateRows) {
		public static EmptyTableCheck ofEmpty() {
			return new EmptyTableCheck(true, 0L);
		}

		public static EmptyTableCheck notEmpty(Long approximateRows) {
			return new EmptyTableCheck(false, approximateRows);
		}
	}

	/**
	 * Checks, for the user of the connection, the permissions to detach partitions
	 * in the schema from the table.
	 */
	PermissionCheck checkDetachPermissions(Connection connection, TableIdentity parent, String partitionSchemaName)
			throws SQLException;

	/**
	 * Policy-aware permission check for expiry operations (for example,
	 * {@code MOVE} requires privileges on both source and target tables).
	 */
	default PermissionCheck checkExpiryPermissions(Connection connection, TableIdentity parent, PartitionPolicy policy,
			String partitionSchemaName) throws SQLException {
		return checkDetachPermissions(connection, parent, partitionSchemaName);
	}

	/**
	 * @return the state of a table as a partition of {@code parent}
	 */
	PartitionState partitionState(Connection connection, TableIdentity parent, String schemaName, String tableName)
			throws SQLException;

	/**
	 * @return names of the partitions of {@code parent} with a detach pending, as
	 *         {@code schema.name}; empty where the database has no pending detach
	 */
	default List<String> pendingDetaches(Connection connection, TableIdentity parent) throws SQLException {
		return List.of();
	}

	/**
	 * Runs the SQL of a detach outside a transaction, for {@link PartitionApplier}.
	 * A database whose detach takes several statements that commit one by one can
	 * check the state between them, and skip the statements that an interrupted run
	 * already finished. Each statement that ran is added to {@code executed}.
	 *
	 * @param parent   the partitioned table
	 * @param detach   the planned detach or finish of a pending detach
	 * @param executed the statements that ran, in order
	 * @throws SQLException when a statement fails or the state does not allow the
	 *                      next statement
	 */
	default void executeDetach(Connection connection, TableIdentity parent, PlannedPartition detach,
			List<String> executed) throws SQLException {
		for (dev.sqlapp.data.db.sql.SqlOperation operation : detach.sql()) {
			try (java.sql.Statement statement = connection.createStatement()) {
				statement.execute(operation.getSqlText());
			}
			executed.add(operation.getSqlText());
		}
	}

	/**
	 * Runs the SQL of an expiry operation ({@code DETACH}, {@code DROP_PARTITION},
	 * or {@code MOVE}) outside a transaction. Defaults to
	 * {@link #executeDetach(Connection, TableIdentity, PlannedPartition, List)}.
	 */
	default void executeExpiry(Connection connection, TableIdentity parent, PartitionExpiry.Action action,
			PlannedPartition expiry, Duration lockTimeout, Duration statementTimeout, List<String> executed)
			throws SQLException {
		executeDetach(connection, parent, expiry, executed);
	}

	/**
	 * Performs dialect-specific pre-execution safety checks right before running
	 * {@code DROP_PARTITION} or {@code MOVE} under the run lock (for example,
	 * verifying ClickHouse {@code system.parts} {@code max_time} / {@code max_date}
	 * is populated and strictly below the retention boundary).
	 *
	 * @return error message stopping the operation, or {@code null} when safe
	 */
	default String validateBeforeExpiry(Connection connection, TableIdentity parent, PartitionPolicy policy,
			PartitionPlan plan, PlannedPartition target) throws SQLException {
		return null;
	}

	/**
	 * Captures a pre-execution snapshot of an active partition (for example,
	 * ClickHouse active part names and {@code max_block_number}) for post-DDL
	 * verification when late-arriving rows may recreate the partition.
	 *
	 * @return snapshot text recorded before DDL, or {@code null} when not needed
	 */
	default String capturePartitionSnapshot(Connection connection, TableIdentity parent, String schemaName,
			String partitionName) throws SQLException {
		return null;
	}

	/**
	 * Policy-aware snapshot capture (for example, {@code MOVE} also records target
	 * table UUID, row count, and {@code max_block_number} for arrival
	 * verification).
	 */
	default String capturePartitionSnapshot(Connection connection, TableIdentity parent, PartitionPolicy policy,
			String schemaName, String partitionName) throws SQLException {
		return capturePartitionSnapshot(connection, parent, schemaName, partitionName);
	}

	/**
	 * Verifies the state of a partition after {@code DROP_PARTITION} or
	 * {@code MOVE} completed or ended with an uncertain result.
	 *
	 * @param afterUncertainError {@code true} when called after a
	 *                            connection/timeout error during DDL
	 * @return {@link PartitionExpiryResult.Status#APPLIED},
	 *         {@link PartitionExpiryResult.Status#VERIFIED_APPLIED}, or
	 *         {@link PartitionExpiryResult.Status#NEEDS_REVIEW}
	 */
	default PartitionExpiryResult.Status verifyAutoExpiry(Connection connection, TableIdentity parent,
			PartitionExpiry.Action action, PartitionRunRecorder.DetachTarget target, boolean afterUncertainError)
			throws SQLException {
		PartitionState state = partitionState(connection, parent, target.schemaName(), target.name());
		if (state.kind() == PartitionState.Kind.MISSING) {
			return afterUncertainError ? PartitionExpiryResult.Status.VERIFIED_APPLIED
					: PartitionExpiryResult.Status.APPLIED;
		}
		return PartitionExpiryResult.Status.NEEDS_REVIEW;
	}

	/**
	 * Reads tables by their identifiers, in one read.
	 *
	 * @param ids identifiers of tables (PostgreSQL OIDs)
	 * @return the tables that exist, by identifier; a missing table is left out
	 */
	default Map<Long, TableState> tablesById(Connection connection, java.util.Collection<Long> ids)
			throws SQLException {
		throw new UnsupportedOperationException("Reading tables by identifier is not supported");
	}

	/**
	 * Checks whether a table can be moved to a schema: the schema exists and no
	 * name that the move takes along, of the table, its indexes, its owned
	 * sequences or its row type, is used there.
	 *
	 * @param tableId    identifier of the table
	 * @param schemaName schema to move it to
	 * @return the result
	 */
	default ArchiveCheck checkArchive(Connection connection, long tableId, String schemaName) throws SQLException {
		throw new UnsupportedOperationException("Archiving a table is not supported");
	}

	/**
	 * Reads what decides whether rows can be moved out of a default partition, in
	 * one read. See {@code docs/development/partition-default-rows.md}.
	 *
	 * @param parentSchemaName schema of the partitioned table
	 * @param parentName       partitioned table
	 * @param schemaName       schema of the default partition
	 * @param name             default partition
	 * @return the facts
	 */
	default DefaultPartitionRows.Facts readDefaultPartition(Connection connection, String parentSchemaName,
			String parentName, String schemaName, String name) throws SQLException {
		throw new UnsupportedOperationException("Moving rows out of a default partition is not supported");
	}

	/**
	 * Resolves a partition key that is an expression. See
	 * {@code docs/development/partition-expression-keys.md}.
	 *
	 * @param schemaName schema of the partitioned table
	 * @param tableName  partitioned table
	 * @return the resolved key
	 * @throws PartitionKey.UnsupportedKeyException when the key is not supported,
	 *                                              with the reason
	 */
	default PartitionKey resolveKey(Connection connection, String schemaName, String tableName) throws SQLException {
		throw new PartitionKey.UnsupportedKeyException(
				"partition maintenance does not support expression keys on this database");
	}

	/**
	 * Computes the key of each value with the database, for a key whose
	 * {@link PartitionKey#databaseBounds()} is true.
	 *
	 * @param key    resolved key
	 * @param values values of the column
	 * @return the key of each value, in order
	 */
	default List<Instant> truncate(Connection connection, PartitionKey key, List<Instant> values) throws SQLException {
		throw new UnsupportedOperationException("Computing partition key values is not supported");
	}

	/**
	 * Locks a table against every other use until the transaction ends, waiting at
	 * most the lock timeout. Unlike the run lock, it stops other programs.
	 */
	default void lockTable(Connection connection, String schemaName, String tableName) throws SQLException {
		throw new UnsupportedOperationException("Locking a table is not supported");
	}

	/**
	 * Checks, for the user of the connection, the permissions to move a detached
	 * table to the archive schema or to drop it: the privileges of the table owner
	 * and USAGE on its schema, and for a move CREATE on the archive schema.
	 *
	 * @param tableId           identifier of the table
	 * @param archiveSchemaName archive schema for a move, or {@code null} for a
	 *                          drop
	 */
	default PermissionCheck checkRetirePermissions(Connection connection, long tableId, String archiveSchemaName)
			throws SQLException {
		return new PermissionCheck(PermissionCheck.Result.UNKNOWN, "Permissions cannot be checked");
	}

	/**
	 * A table read by its identifier.
	 *
	 * @param id               identifier
	 * @param schemaName       schema
	 * @param name             name
	 * @param ordinary         {@code true} for an ordinary table, not a
	 *                         partitioned, foreign or other table
	 * @param partition        {@code true} when it is a partition
	 * @param inheritance      {@code true} when it has an inheritance parent or
	 *                         non-partition inheritance children
	 * @param partitionedTable {@code true} when it is a partitioned table
	 *                         ({@code relkind = 'p'})
	 */
	record TableState(long id, String schemaName, String name, boolean ordinary, boolean partition,
			boolean inheritance, boolean partitionedTable) {
		/**
		 * Constructor for non-partitioned table states.
		 */
		public TableState(long id, String schemaName, String name, boolean ordinary, boolean partition,
				boolean inheritance) {
			this(id, schemaName, name, ordinary, partition, inheritance, false);
		}

		/**
		 * @return {@code true} when it is an ordinary table on its own
		 */
		public boolean isStandalone() {
			return ordinary && !partition && !inheritance;
		}

		/**
		 * @return {@code true} when it can be retired by {@code DROP TABLE}: either a
		 *         standalone ordinary table, or a detached partitioned table whose
		 *         only children are its own partitions
		 */
		public boolean isDroppable() {
			return (ordinary || partitionedTable) && !partition && !inheritance;
		}
	}

	/**
	 * Result of {@link PartitionApplySupport#checkArchive}.
	 *
	 * @param schemaExists {@code true} when the archive schema exists
	 * @param conflicts    names used in the archive schema that the move would take
	 *                     along, such as {@code relation idx_a} or
	 *                     {@code type events_p202601}
	 */
	record ArchiveCheck(boolean schemaExists, List<String> conflicts) {
		public ArchiveCheck {
			conflicts = conflicts == null ? List.of() : List.copyOf(conflicts);
		}

		public boolean isClear() {
			return schemaExists && conflicts.isEmpty();
		}
	}

	/**
	 * @param e error of an operation
	 * @return kind of the failure
	 */
	FailureKind classify(SQLException e);

	/**
	 * A table as a partition of a partitioned table.
	 *
	 * @param id   identifier of the table (PostgreSQL OID), or {@code null} when it
	 *             does not exist
	 * @param kind state
	 */
	record PartitionState(Long id, Kind kind) {

		/** State of a table as a partition. */
		public enum Kind {
			/** A partition of the table. */
			ATTACHED,
			/** A partition of the table with a detach pending. */
			DETACH_PENDING,
			/**
			 * A partition of the table that is not an ordinary table, such as a partitioned
			 * or a foreign table; it is not detached automatically.
			 */
			NOT_ORDINARY,
			/** An ordinary table, not a partition. */
			DETACHED,
			/** A partition of another table. */
			OTHER_PARENT,
			/** No such table. */
			MISSING
		}

		public static PartitionState missing() {
			return new PartitionState(null, Kind.MISSING);
		}
	}

	/** Result of a permission check. */
	record PermissionCheck(Result result, String message) {

		/** Permission state. */
		public enum Result {
			GRANTED, DENIED, UNKNOWN
		}

		public static PermissionCheck granted() {
			return new PermissionCheck(Result.GRANTED, null);
		}
	}

	/** Kind of a failure. */
	enum FailureKind {
		/** A lock was not taken within the lock timeout. */
		LOCK_TIMEOUT,
		/** A statement ran longer than the statement timeout. */
		STATEMENT_TIMEOUT,
		/** The database rejected the DDL. */
		DDL_ERROR,
		/** The connection failed. */
		CONNECTION,
		/** Another error. */
		OTHER
	}
}
