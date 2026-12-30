package dev.sqlapp.data.db.maintenance.partition;

import java.util.List;
import java.util.Objects;

import dev.sqlapp.data.db.sql.SqlOperation;

/**
 * Planned initialization of an empty non-partitioned table as a RANGE-partitioned
 * table together with its initial partitions (and optional subpartitioning).
 *
 * @param schemaName        schema of the table, or {@code null}
 * @param tableName         table name
 * @param key               resolved RANGE partition key
 * @param subpartitionBy    optional subpartitioning configuration, or {@code null}
 * @param initialPartitions initial periods created as part of initialization, in order
 * @param sql               SQL statements that perform initialization
 * @param transactional     {@code true} when {@code sql} runs in a transaction
 * @param preconditions     preconditions checked during planning and apply
 * @param auxiliaryObjects  dialect auxiliary object names (for example partition
 *                          function/scheme names), included in approval fingerprints
 */
public record PlannedInitialization(String schemaName, String tableName, PartitionKey key,
		SubpartitionPolicy subpartitionBy, List<PlannedPartition> initialPartitions, List<SqlOperation> sql,
		boolean transactional, List<PartitionPrecondition> preconditions, List<String> auxiliaryObjects) {

	public PlannedInitialization {
		Objects.requireNonNull(tableName, "tableName");
		Objects.requireNonNull(key, "key");
		initialPartitions = initialPartitions == null ? List.of() : List.copyOf(initialPartitions);
		sql = sql == null ? List.of() : List.copyOf(sql);
		preconditions = preconditions == null ? List.of() : List.copyOf(preconditions);
		auxiliaryObjects = auxiliaryObjects == null ? List.of() : List.copyOf(auxiliaryObjects);
	}

	/**
	 * @return {@code true} when SQL is available and every precondition allows apply
	 */
	public boolean isReady() {
		return !sql.isEmpty() && preconditions.stream().allMatch(PartitionPrecondition::allowsApply);
	}

	/**
	 * @return canonical lower bound of the first initial partition, or {@code ""}
	 */
	public String lowerTyped() {
		return initialPartitions.isEmpty() ? ""
				: PartitionApprovedPlan.canonical(initialPartitions.getFirst().bound().lower());
	}

	/**
	 * @return canonical upper bound of the last initial partition, or {@code ""}
	 */
	public String upperTyped() {
		return initialPartitions.isEmpty() ? ""
				: PartitionApprovedPlan.canonical(initialPartitions.getLast().bound().upper());
	}
}
