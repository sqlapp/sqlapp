package com.sqlapp.data.db.partition;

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
 */
public record PartitionEnvironment(String productName, String productVersion, IdentifierLimit identifierLimit,
		String serverTimeZone) {

	/** Nothing is known. */
	public static final PartitionEnvironment UNKNOWN = new PartitionEnvironment(null, null, null, null);

	public PartitionEnvironment(String productName, String productVersion, IdentifierLimit identifierLimit) {
		this(productName, productVersion, identifierLimit, null);
	}
}
