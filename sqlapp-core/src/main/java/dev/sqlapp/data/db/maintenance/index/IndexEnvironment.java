package dev.sqlapp.data.db.maintenance.index;

/**
 * What the database can do for index maintenance, read by the dialect.
 *
 * @param product                 product name, for messages
 * @param majorVersion            major version
 * @param online                  online rebuilds are available in this edition
 * @param onlineMaxLob            an online rebuild allows {@code (max)} and
 *                                {@code xml} data
 * @param onlineSinglePartition   one partition can be rebuilt online
 * @param waitAtLowPriority       {@code WAIT_AT_LOW_PRIORITY} is available
 * @param resumable               resumable rebuilds and {@code MAX_DURATION}
 *                                are available
 */
public record IndexEnvironment(String product, int majorVersion, boolean online, boolean onlineMaxLob,
		boolean onlineSinglePartition, boolean waitAtLowPriority, boolean resumable) {
}
