package dev.sqlapp.data.db.maintenance.partition;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;

import dev.sqlapp.data.schemas.Table;

/**
 * Reads what partition maintenance needs from a database. Each dialect that
 * supports partition maintenance returns an implementation from
 * {@link dev.sqlapp.data.db.dialect.Dialect#createPartitionInspector()}.
 */
public interface PartitionInspector {

	/**
	 * Checks dialect-specific preconditions on {@code parent} before planning (for
	 * example, SQL Server {@code RANGE LEFT} or a shared partition function). Any
	 * error stops the table as {@code UNSUPPORTED}.
	 *
	 * @param parent partitioned table
	 * @param tables tables read from the database
	 * @return issues found, empty when the table can be maintained
	 */
	default List<PartitionPlanIssue> validateTable(Table parent, Collection<Table> tables) {
		return List.of();
	}

	/**
	 * Checks dialect-specific preconditions for expiry on {@code parent} (for
	 * example, SQL Server non-aligned indexes preventing {@code SWITCH PARTITION}).
	 * Any error stops expiry only; creation still runs.
	 *
	 * @param parent partitioned table
	 * @param tables tables read from the database
	 * @return issues found, empty when expiry can run
	 */
	default List<PartitionPlanIssue> validateExpiry(Table parent, Collection<Table> tables) {
		return List.of();
	}

	/**
	 * Policy-aware overload of {@link #validateExpiry(Table, Collection)} (for
	 * example, validating a {@code MOVE} target table's existence, UUID, and
	 * structural compatibility).
	 */
	default List<PartitionPlanIssue> validateExpiry(Table parent, PartitionPolicy policy, Collection<Table> tables) {
		return validateExpiry(parent, tables);
	}

	/**
	 * Checks whether {@code policy}'s {@code expiry} configuration is supported on
	 * a table with {@code subpartitionBy}. Called both before initialization and on
	 * already-partitioned tables.
	 */
	default List<PartitionPlanIssue> validateSubpartitionedExpiry(Table parent, PartitionPolicy policy,
			Collection<Table> tables) {
		return List.of(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
				PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
				"Expiry is not supported on subpartitioned tables; remove expiry from the policy " + policy.id()));
	}

	/**
	 * Optional fingerprint of a {@code MOVE} target table (UUID and structural
	 * summary) included in {@code stateFingerprint} so target table replacement or
	 * schema drift invalidates an approved plan.
	 */
	default String moveTargetFingerprint(Table parent, PartitionPolicy policy, Collection<Table> tables) {
		return null;
	}

	/**
	 * Whether the database creates partitions of {@code parent} automatically on
	 * {@code INSERT} from a partition expression (such as ClickHouse MergeTree or
	 * Vertica). When {@code true}, {@link PartitionPlanner} skips pre-creation and
	 * plans retention/expiry only.
	 *
	 * @param parent partitioned table
	 * @return {@code true} when partitions are auto-created on {@code INSERT}
	 */
	default boolean isAutoPartitioned(Table parent) {
		return false;
	}

	/**
	 * Returns the raw partition expression of an auto-partitioned table for error
	 * messages, or {@code null} when none is present.
	 *
	 * @param parent partitioned table
	 * @return partition expression, or {@code null}
	 */
	default String partitionExpression(Table parent) {
		return parent.getPartitioning() == null ? null : parent.getPartitioning().getExpression();
	}

	/**
	 * Checks dialect-specific preconditions for initializing an empty
	 * non-partitioned table according to {@code policy} (key/subpartition column
	 * types, PK/UK alignment, foreign keys, indexes, storage engine, etc.).
	 *
	 * @param table  non-partitioned table
	 * @param policy policy with {@link PartitionPolicy#partitionBy()} set
	 * @param tables tables read from the database
	 * @return issues found, empty when initialization can proceed
	 */
	default List<PartitionPlanIssue> validateInitialization(Table table, PartitionPolicy policy,
			Collection<Table> tables) {
		return List.of(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
				PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
				"Empty-table partition initialization is not supported for this database"));
	}

	/**
	 * Checks dialect-specific consistency of an already-partitioned table against
	 * {@code policy}'s {@code partitionBy} and {@code subpartitionBy} settings.
	 *
	 * @param parent      already-partitioned table
	 * @param policy      policy
	 * @param resolvedKey resolved RANGE partition key
	 * @return issues found, empty when the table matches the policy
	 */
	default List<PartitionPlanIssue> validateExistingPartitioning(Table parent, PartitionPolicy policy,
			PartitionKey resolvedKey) {
		return List.of();
	}

	/**
	 * Catalog-aware overload of
	 * {@link #validateExistingPartitioning(Table, PartitionPolicy, PartitionKey)}
	 * for dialects (such as PostgreSQL) where child partitions and subpartitions
	 * are separate {@link Table} entries in {@code tables}.
	 */
	default List<PartitionPlanIssue> validateExistingPartitioning(Table parent, PartitionPolicy policy,
			PartitionKey resolvedKey, Collection<Table> tables) {
		return validateExistingPartitioning(parent, policy, resolvedKey);
	}

	/**
	 * @param parent partitioned table
	 * @param tables tables read from the database. A dialect that keeps partitions
	 *               inside {@code parent} may not use them.
	 * @return the partitions of {@code parent}
	 */
	List<ExistingPartition> partitionsOf(Table parent, Collection<Table> tables);

	/**
	 * Observes the facts a plan depends on. The default reads the product name and
	 * version and leaves the identifier limit unknown.
	 *
	 * @param connection connection
	 * @return the environment
	 * @throws SQLException when the database cannot be read
	 */
	default PartitionEnvironment observe(Connection connection) throws SQLException {
		DatabaseMetaData metaData = connection.getMetaData();
		return new PartitionEnvironment(metaData.getDatabaseProductName(), metaData.getDatabaseProductVersion(), null);
	}
}
