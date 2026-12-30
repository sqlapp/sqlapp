package dev.sqlapp.data.db.maintenance.partition;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

/**
 * Creates the SQL of partition maintenance for one database.
 * <p>
 * Each dialect that supports partition maintenance returns an implementation
 * from {@link dev.sqlapp.data.db.dialect.Dialect#createPartitionDdlFactory()}.
 * The operations it can do on the dialect version are given by
 * {@link #supportedOperations()}, so that a plan can report what is not
 * supported instead of failing at run time.
 * </p>
 */
public interface PartitionDdlFactory {

	/**
	 * @return the number of partitions of one table above which the plan warns
	 *         ({@code MANY_PARTITIONS}), or {@code null} when the database has no
	 *         such concern
	 */
	default Integer manyPartitionsWarning() {
		return null;
	}

	/**
	 * @return hard limit on total partitions + subpartitions per table enforced by
	 *         the database (for example 8192 on MySQL/MariaDB), or {@code null}
	 */
	default Integer maxTotalPartitions() {
		return null;
	}

	/**
	 * Resolves the {@link PartitionKey} that empty-table initialization will create
	 * for {@code column} on {@code table}, or {@code null} when the column type is
	 * not supported for RANGE partitioning.
	 */
	default PartitionKey resolveInitializationKey(Table table, Column column) {
		if (column == null) {
			return null;
		}
		Class<?> keyClass = PartitionKeyTypes.valueClassOf(column.getDataType());
		if (keyClass == null) {
			return null;
		}
		return PartitionKey.column(column.getName(), keyClass);
	}

	/**
	 * Creates the SQL that initializes an empty non-partitioned table as a
	 * RANGE-partitioned table together with its initial partitions (and optional
	 * subpartitioning).
	 */
	default List<SqlOperation> initializeTable(Table table, PartitionPolicy policy, PartitionKey key,
			List<PlannedPartition> initialPartitions) {
		throw new IllegalArgumentException("Empty-table partition initialization is not supported");
	}

	/**
	 * Returns dialect auxiliary object names created during initialization (for
	 * example SQL Server partition function and partition scheme names) to record
	 * in {@link PlannedInitialization#auxiliaryObjects()} and approval fingerprints.
	 */
	default List<String> initializationAuxiliaryObjects(Table table, PartitionPolicy policy) {
		return List.of();
	}

	/**
	 * @return the operations supported on this dialect version
	 */
	Set<PartitionOperation> supportedOperations();

	/**
	 * @param key resolved partition key
	 * @return the partition interval units supported for {@code key} on this
	 *         dialect version
	 */
	default Set<PartitionInterval.Unit> supportedIntervalUnits(PartitionKey key) {
		return EnumSet.allOf(PartitionInterval.Unit.class);
	}

	/**
	 * Creates the SQL that adds an empty partition. Indexes and constraints of the
	 * parent are left to the database.
	 *
	 * @param parent    partitioned table, with its partitioning
	 * @param partition the new partition: its name and schema name are used
	 * @param bound     bound of the new partition. Values may be typed or keep
	 *                  their literal.
	 * @return the SQL
	 * @throws IllegalArgumentException when the bound does not fit the parent or
	 *                                  the operation is not supported
	 */
	List<SqlOperation> createPartition(Table parent, Table partition, PartitionBound bound);

	/**
	 * Policy-aware overload of {@link #createPartition(Table, Table, PartitionBound)}
	 * used when a dialect creates second-level subpartitions (for example
	 * PostgreSQL {@code PARTITION BY HASH} leaf tables) as part of creating a period.
	 */
	default List<SqlOperation> createPartition(Table parent, Table partition, PartitionBound bound,
			PartitionPolicy policy) {
		return createPartition(parent, partition, bound);
	}

	/**
	 * Returns additional child/leaf partition names created for a period partition
	 * (for example PostgreSQL {@code <period>_h0 .. <period>_h<n-1>}), so the
	 * planner can check them against identifier length limits and name collisions.
	 */
	default List<String> subpartitionLeafNames(String periodPartitionName, SubpartitionPolicy subpartitionBy) {
		return List.of();
	}

	/**
	 * Creates the SQL that detaches a partition. The partition stays as an ordinary
	 * table.
	 *
	 * @param parent    partitioned table
	 * @param partition partition to detach
	 * @param mode      detach mode
	 * @return the SQL
	 * @throws IllegalArgumentException when the mode is not supported
	 */
	List<SqlOperation> detachPartition(Table parent, Table partition, DetachMode mode);

	/**
	 * Creates the SQL that drops an active expired partition directly.
	 *
	 * @param parent    partitioned table
	 * @param partition partition to drop ({@code partition.getName()} is the
	 *                  partition identifier/key)
	 * @return the SQL
	 * @throws IllegalArgumentException when direct partition drop is not supported
	 */
	default List<SqlOperation> dropPartition(Table parent, Table partition) {
		throw new IllegalArgumentException("Dropping an active partition directly is not supported");
	}

	/**
	 * Creates the SQL that moves an active expired partition directly into an
	 * existing archive table.
	 *
	 * @param parent      partitioned table
	 * @param partition   partition to move
	 * @param targetTable existing archive table
	 * @return the SQL
	 * @throws IllegalArgumentException when moving an active partition is not
	 *                                  supported
	 */
	default List<SqlOperation> movePartition(Table parent, Table partition, Table targetTable) {
		throw new IllegalArgumentException("Moving an active partition to another table is not supported");
	}

	/**
	 * @return {@code true} when this dialect uses an in-JVM cooperative run lock
	 *         rather than a database-side advisory lock
	 */
	default boolean usesInJvmRunLock() {
		return false;
	}

	/**
	 * @return {@code true} when created partitions carry the planned name in the
	 *         database catalog; {@code false} when the database assigns its own
	 *         identifier (for example SAP HANA numeric partition IDs or SQL Server
	 *         boundary-indexed partitions) so post-commit verification must match
	 *         by bound rather than by planned name
	 */
	default boolean namesCreatedPartitions() {
		return true;
	}

	/**
	 * Creates the SQL that moves a table, a partition detached earlier, to another
	 * schema, with its indexes and owned sequences.
	 *
	 * @param table      the table, with its current schema name
	 * @param schemaName schema to move it to
	 * @return the SQL
	 * @throws IllegalArgumentException when the operation is not supported
	 */
	default List<SqlOperation> archiveTable(Table table, String schemaName) {
		throw new IllegalArgumentException("Archiving a table is not supported");
	}

	/**
	 * Creates the SQL that drops a table, a partition detached earlier, without
	 * dropping objects that depend on it: the drop fails when there are any.
	 *
	 * @param table the table, with its current schema name
	 * @return the SQL
	 * @throws IllegalArgumentException when the operation is not supported
	 */
	default List<SqlOperation> dropTable(Table table) {
		throw new IllegalArgumentException("Dropping a table is not supported");
	}

	/**
	 * Creates a query that counts the rows of each range in a table, at most
	 * {@code limit} for each, in one row with one column per range.
	 *
	 * @param table  the table, a default partition
	 * @param key    resolved partition key
	 * @param bounds RANGE bounds with typed values
	 * @param limit  most rows counted for one range, 1 or more
	 * @return the query
	 * @throws IllegalArgumentException when the operation is not supported
	 */
	default String countRows(Table table, PartitionKey key, List<PartitionBound> bounds, long limit) {
		throw new IllegalArgumentException("Counting the rows of a default partition is not supported");
	}

	/**
	 * Creates the SQL that creates a RANGE partition and moves the rows of its
	 * range out of the default partition, in one transaction. See
	 * {@code docs/development/partition-default-rows.md}.
	 *
	 * @param parent           partitioned table, with its partitioning
	 * @param partition        the new partition: its name and schema name are used
	 * @param bound            bound of the new partition, with typed values
	 * @param defaultPartition the default partition: its name and schema name are
	 *                         used
	 * @param key              resolved partition key
	 * @param columns          columns to move, in order, without generated columns
	 * @return the SQL of each step
	 * @throws IllegalArgumentException when the operation is not supported
	 */
	default DefaultRowMove.Sql moveDefaultRows(Table parent, Table partition, PartitionBound bound,
			Table defaultPartition, PartitionKey key, List<String> columns) {
		throw new IllegalArgumentException("Moving rows out of a default partition is not supported");
	}

	/**
	 * Whether a RANGE partition of this database has only an upper bound, its lower
	 * bound being the upper bound of the partition before it, as with MySQL
	 * {@code VALUES LESS THAN}. Then partitions are only added above the highest
	 * bound, period by period, and a partition up to {@code MAXVALUE} takes the
	 * place of the default partition: a new partition is made by splitting it. See
	 * {@code docs/development/partition-mysql.md}.
	 *
	 * @return {@code true} for upper bounds only
	 */
	default boolean upperBoundsOnly() {
		return false;
	}

	/**
	 * Whether a database with {@link #upperBoundsOnly()} detaches its lowest
	 * partition (whose lower bound is {@code MINVALUE}), as MySQL does. SQL Server
	 * {@code RANGE RIGHT} keeps partition 1 ({@code < lowest boundary}) and
	 * detaches from the lowest boundary up (partition 2 onward).
	 *
	 * @return {@code true} to allow detaching a {@code MINVALUE} partition
	 */
	default boolean detachesLowestUnbounded() {
		return upperBoundsOnly();
	}

	/**
	 * Whether a split of the unbounded partition only moves rows matching each new
	 * boundary (SQL Server {@code RANGE RIGHT} {@code SPLIT RANGE}), so rows are
	 * counted per bound via {@link #countRows} instead of counting the entire
	 * unbounded partition via {@link #countUnboundedRows}.
	 *
	 * @return {@code true} to count per bound
	 */
	default boolean countsSplitRowsByBound() {
		return false;
	}

	/**
	 * Whether adding a RANGE partition natively moves matching rows out of a
	 * default partition (such as SAP HANA {@code ALTER TABLE ... ADD PARTITION}
	 * with {@code PARTITION OTHERS}), so rows are counted per bound on the parent
	 * table via {@link #countRows} and moving them uses {@link #createPartition}
	 * directly rather than a multi-step {@link #moveDefaultRows} sequence.
	 *
	 * @return {@code true} when partition creation natively moves rows from the
	 *         default partition
	 */
	default boolean nativeDefaultRowMove() {
		return false;
	}

	/**
	 * Creates the SQL that makes a new partition out of the partition up to
	 * {@code MAXVALUE}, for a database with {@link #upperBoundsOnly()}. The rows of
	 * the unbounded partition are moved by the database.
	 *
	 * @param parent    partitioned table, with its partitioning
	 * @param partition the new partition: its name is used
	 * @param bound     bound of the new partition, with typed values
	 * @param unbounded name of the partition up to {@code MAXVALUE}
	 * @param fileGroup optional filegroup override from the policy, or {@code null}
	 * @return the SQL
	 * @throws IllegalArgumentException when the operation is not supported
	 */
	default List<SqlOperation> splitUnboundedPartition(Table parent, Table partition, PartitionBound bound,
			String unbounded, String fileGroup) {
		return splitUnboundedPartition(parent, partition, bound, unbounded);
	}

	/**
	 * Creates the SQL that makes a new partition out of the partition up to
	 * {@code MAXVALUE}, for a database with {@link #upperBoundsOnly()}. The rows of
	 * the unbounded partition are moved by the database.
	 *
	 * @param parent    partitioned table, with its partitioning
	 * @param partition the new partition: its name is used
	 * @param bound     bound of the new partition, with typed values
	 * @param unbounded name of the partition up to {@code MAXVALUE}
	 * @return the SQL
	 * @throws IllegalArgumentException when the operation is not supported
	 */
	default List<SqlOperation> splitUnboundedPartition(Table parent, Table partition, PartitionBound bound,
			String unbounded) {
		throw new IllegalArgumentException("Splitting a partition up to MAXVALUE is not supported");
	}

	/**
	 * Creates a query that counts the rows of the partition up to {@code MAXVALUE},
	 * at most {@code limit}, in one row with one column, for a database with
	 * {@link #upperBoundsOnly()}: a split copies all of them.
	 *
	 * @param parent    partitioned table
	 * @param unbounded name of the partition up to {@code MAXVALUE}
	 * @param limit     most rows counted, 1 or more
	 * @return the query
	 * @throws IllegalArgumentException when the operation is not supported
	 */
	default String countUnboundedRows(Table parent, String unbounded, long limit) {
		throw new IllegalArgumentException("Counting the rows of a partition up to MAXVALUE is not supported");
	}

	/**
	 * @return {@code true} when the SQL of {@link #createPartition} can run in a
	 *         transaction
	 */
	default boolean isCreateTransactional() {
		return true;
	}

	/**
	 * @param mode detach mode
	 * @return {@code true} when the detach SQL must run outside a transaction
	 */
	default boolean requiresNoTransaction(DetachMode mode) {
		return false;
	}

	/**
	 * @return {@code true} when a detach that was interrupted part way can be
	 *         finished with {@link DetachMode#FINALIZE}
	 */
	default boolean finishesPendingDetaches() {
		return supportedOperations().contains(PartitionOperation.DETACH_CONCURRENTLY);
	}

	/**
	 * @param action expiry action
	 * @return human-readable precondition description for a planned expiry
	 */
	default String expiryPreconditionDescription(PartitionExpiry.Action action) {
		if (action == PartitionExpiry.Action.DROP_PARTITION) {
			return "The partition is dropped directly and permanently; actual data range is verified below the retention boundary before execution.";
		}
		if (action == PartitionExpiry.Action.MOVE) {
			return "The partition is moved directly into the target archive table; structural compatibility is checked before execution.";
		}
		return detachPreconditionDescription();
	}

	/**
	 * @return human-readable precondition description for a planned detach
	 */
	default String detachPreconditionDescription() {
		return upperBoundsOnly()
				? "The rows are exchanged into an empty table of the same structure, and the partition is dropped only when it is empty; checked when applied."
				: "Foreign keys that reference the table allow the detach; the detach takes a SHARE lock on the referencing tables.";
	}

	/** Detach mode. */
	enum DetachMode {
		/** Detach in the current transaction. */
		NORMAL,
		/** Detach without blocking readers and writers of the parent, if supported. */
		CONCURRENTLY,
		/** Finish a concurrent detach that was interrupted, if supported. */
		FINALIZE
	}
}
