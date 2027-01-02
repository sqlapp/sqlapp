/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

/**
 * Whether identity counters are raised past explicitly loaded keys, so that the
 * next automatic key does not collide with them. Counters are never moved back.
 */
public enum SyncCounters {
	/**
	 * Raises the counters. In a borrowed transaction a counter is left alone and
	 * reported when raising it would commit that transaction. In a joined Spring
	 * transaction a separate connection raises it instead.
	 */
	AUTO,
	/**
	 * Always raises the counters, also where the database needs an explicit request
	 * (Db2). On databases that commit DDL implicitly, such as H2 and Oracle, this
	 * commits a borrowed transaction, so that it can no longer be rolled back.
	 */
	ALWAYS,
	/** Leaves the counters alone. */
	OFF
}
