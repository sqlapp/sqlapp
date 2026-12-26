/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.maintenance;

import java.sql.Connection;
import java.time.Duration;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Run locks kept in this JVM, for a database without a named server lock that
 * excludes other sessions. A lock is named by a key, such as the database and
 * the table, and held by a connection, either for its transaction
 * ({@link #tryLock}, released by {@link #transactionEnded}) or over its
 * transactions ({@link #tryLockSession}, released by {@link #unlockSession} or
 * {@link #runEnded}). A lock whose connection is closed is taken over. Runs of
 * other processes are not excluded.
 * <p>
 * A {@link MaintenanceSessionSupport} keeps one instance for all its
 * connections, usually in a static field, so that every run of the JVM on the
 * database shares it.
 * </p>
 */
public final class InJvmRunLocks {

	private final ConcurrentHashMap<String, Connection> holders = new ConcurrentHashMap<>();

	private final Map<Connection, Set<String>> transactionLocks = Collections.synchronizedMap(new IdentityHashMap<>());

	private final Map<Connection, Set<String>> sessionLocks = Collections.synchronizedMap(new IdentityHashMap<>());

	/**
	 * Takes the lock for the transaction of the connection, without waiting.
	 *
	 * @return {@code false} when another connection holds it
	 */
	public boolean tryLock(Connection connection, String key) {
		return acquire(connection, key, transactionLocks);
	}

	/**
	 * Takes the lock for the transaction, waiting at most {@code wait}.
	 *
	 * @return {@code false} when it was not taken in time
	 */
	public boolean lock(Connection connection, String key, Duration wait) {
		if (tryLock(connection, key)) {
			return true;
		}
		if (wait == null || wait.isZero() || wait.isNegative()) {
			return false;
		}
		long deadline = System.nanoTime() + wait.toNanos();
		while (System.nanoTime() < deadline) {
			try {
				Thread.sleep(20L);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return false;
			}
			if (tryLock(connection, key)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Takes the lock over the transactions of the connection, without waiting.
	 *
	 * @return {@code false} when another connection holds it
	 */
	public boolean tryLockSession(Connection connection, String key) {
		return acquire(connection, key, sessionLocks);
	}

	/**
	 * Releases a lock taken by {@link #tryLockSession}; a transaction lock of the
	 * same key stays held until its transaction ends.
	 *
	 * @return {@code true} when the connection held the session lock
	 */
	public boolean unlockSession(Connection connection, String key) {
		Set<String> held = sessionLocks.get(connection);
		if (held == null || !held.remove(key)) {
			return false;
		}
		Set<String> transaction = transactionLocks.get(connection);
		if (transaction == null || !transaction.contains(key)) {
			holders.remove(key, connection);
		}
		return true;
	}

	/** Releases the transaction locks of the connection, but not its session locks. */
	public void transactionEnded(Connection connection) {
		Set<String> keys = transactionLocks.remove(connection);
		if (keys == null) {
			return;
		}
		Set<String> session = sessionLocks.getOrDefault(connection, Set.of());
		synchronized (keys) {
			for (String key : keys) {
				if (!session.contains(key)) {
					holders.remove(key, connection);
				}
			}
		}
	}

	/** Releases every lock of the connection. */
	public void runEnded(Connection connection) {
		transactionEnded(connection);
		Set<String> keys = sessionLocks.remove(connection);
		if (keys != null) {
			synchronized (keys) {
				for (String key : keys) {
					holders.remove(key, connection);
				}
			}
		}
	}

	private boolean acquire(Connection connection, String key, Map<Connection, Set<String>> holder) {
		while (true) {
			Connection existing = holders.putIfAbsent(key, connection);
			if (existing == null || existing == connection) {
				holder.computeIfAbsent(connection, c -> Collections.synchronizedSet(new LinkedHashSet<>())).add(key);
				return true;
			}
			if (RunLockHolders.isClosed(existing) && holders.remove(key, existing)) {
				continue;
			}
			return false;
		}
	}
}
