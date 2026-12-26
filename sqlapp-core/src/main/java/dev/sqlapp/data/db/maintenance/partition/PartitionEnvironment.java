package dev.sqlapp.data.db.maintenance.partition;

/**
 * Facts about the database that a plan depends on, as observed through a
 * connection.
 *
 * @param productName     database product name, or {@code null} when unknown
 * @param productVersion  database product version, or {@code null} when unknown
 * @param identifierLimit identifier length limit, or {@code null} when unknown
 * @param serverTimeZone  effective server time zone ID (such as ClickHouse
 *                        {@code serverTimeZone()}), or {@code null} when
 *                        unknown or not applicable
 * @param inJvmRunLock    {@code true} when the run lock on this connection is
 *                        an in-JVM cooperative lock, because the database-side
 *                        lock that the dialect prefers (such as
 *                        {@code DBMS_LOCK}) is not available; the plan then
 *                        warns with
 *                        {@link PartitionPlanIssue.Code#IN_JVM_RUN_LOCK}
 */
public record PartitionEnvironment(String productName, String productVersion, IdentifierLimit identifierLimit,
		String serverTimeZone, boolean inJvmRunLock) {

	/** Nothing is known. */
	public static final PartitionEnvironment UNKNOWN = new PartitionEnvironment(null, null, null, null, false);

	public PartitionEnvironment(String productName, String productVersion, IdentifierLimit identifierLimit,
			String serverTimeZone) {
		this(productName, productVersion, identifierLimit, serverTimeZone, false);
	}

	public PartitionEnvironment(String productName, String productVersion, IdentifierLimit identifierLimit) {
		this(productName, productVersion, identifierLimit, null, false);
	}
}
