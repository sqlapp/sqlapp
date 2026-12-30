package dev.sqlapp.data.db.maintenance.partition;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Result of {@link PartitionPlanner} for one policy. It applies nothing.
 *
 * @param policy             policy
 * @param now                time the plan was made for
 * @param currentPeriodStart start of the current period, in local wall time of
 *                           the policy time zone
 * @param key                resolved partition key, or {@code null} when the
 *                           key is not supported
 * @param stopped            {@code true} when nothing is planned for the table,
 *                           because the key is not supported or the existing
 *                           partitions cannot be checked safely
 * @param creates            partitions to create
 * @param retentionBoundary  partitions whose upper bound is at or before this
 *                           value are expired, or {@code null} without
 *                           retention
 * @param expired            partitions older than the retention
 * @param expiries           expired partitions to detach, drop or move in this
 *                           run, in order, when the policy has an expiry
 *                           operation
 * @param expiryDeferred     expired partitions left for later runs by
 *                           {@link PartitionExpiry#maxPerRun()}
 * @param issues             problems found
 * @param finalizes          pending detaches to finish before anything else,
 *                           when the policy finalizes them; they count toward
 *                           {@link PartitionExpiry#maxPerRun()}
 */
public record PartitionPlan(PartitionPolicy policy, Instant now, LocalDateTime currentPeriodStart, PartitionKey key,
		boolean stopped, List<PlannedPartition> creates, PartitionBoundValue retentionBoundary,
		List<PlannedPartition> expired, List<PlannedPartition> expiries, int expiryDeferred,
		List<PartitionPlanIssue> issues, List<PlannedPartition> finalizes, PlannedInitialization initialization) {

	public PartitionPlan {
		finalizes = finalizes == null ? List.of() : List.copyOf(finalizes);
		creates = creates == null ? List.of() : List.copyOf(creates);
		expired = expired == null ? List.of() : List.copyOf(expired);
		expiries = expiries == null ? List.of() : List.copyOf(expiries);
		issues = issues == null ? List.of() : List.copyOf(issues);
	}

	/** Plan without initialization. */
	public PartitionPlan(PartitionPolicy policy, Instant now, LocalDateTime currentPeriodStart, PartitionKey key,
			boolean stopped, List<PlannedPartition> creates, PartitionBoundValue retentionBoundary,
			List<PlannedPartition> expired, List<PlannedPartition> expiries, int expiryDeferred,
			List<PartitionPlanIssue> issues, List<PlannedPartition> finalizes) {
		this(policy, now, currentPeriodStart, key, stopped, creates, retentionBoundary, expired, expiries,
				expiryDeferred, issues, finalizes, null);
	}

	/**
	 * @return the key column, or the column of an expression key, or {@code null}
	 */
	public String keyColumn() {
		return key == null ? null : key.columnName();
	}

	/**
	 * @return value class of the key, or {@code null}
	 */
	public Class<?> keyClass() {
		return key == null ? null : key.valueClass();
	}

	/**
	 * @return {@code true} when an error stopped some operations
	 */
	public boolean hasErrors() {
		return issues.stream().anyMatch(PartitionPlanIssue::isError);
	}

	/**
	 * @return {@code true} when nothing is to be initialized, created, finalized, or
	 *         expired
	 */
	public boolean isEmpty() {
		return initialization == null && creates.isEmpty() && expired.isEmpty() && expiries.isEmpty()
				&& finalizes.isEmpty();
	}
}
