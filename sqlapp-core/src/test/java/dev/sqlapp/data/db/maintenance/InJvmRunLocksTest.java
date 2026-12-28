/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.maintenance;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

class InJvmRunLocksTest {

	private static Connection connection(AtomicBoolean closed) {
		return (Connection) Proxy.newProxyInstance(InJvmRunLocksTest.class.getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> switch (method.getName()) {
				case "isClosed" -> closed.get();
				case "hashCode" -> System.identityHashCode(proxy);
				case "equals" -> proxy == args[0];
				default -> throw new UnsupportedOperationException(method.getName());
				});
	}

	@Test
	void aTransactionLockIsHeldUntilTheTransactionEnds() {
		InJvmRunLocks locks = new InJvmRunLocks();
		Connection a = connection(new AtomicBoolean());
		Connection b = connection(new AtomicBoolean());
		assertTrue(locks.tryLock(a, "t"));
		assertTrue(locks.tryLock(a, "t"), "again by its holder");
		assertFalse(locks.tryLock(b, "t"));
		assertTrue(locks.tryLock(b, "other"));
		locks.transactionEnded(a);
		assertTrue(locks.tryLock(b, "t"));
	}

	@Test
	void aSessionLockOutlivesTheTransactionsOfItsConnection() {
		InJvmRunLocks locks = new InJvmRunLocks();
		Connection a = connection(new AtomicBoolean());
		Connection b = connection(new AtomicBoolean());
		assertTrue(locks.tryLockSession(a, "t"));
		assertTrue(locks.tryLock(a, "t"));
		locks.transactionEnded(a);
		assertFalse(locks.tryLockSession(b, "t"), "the session lock stays");
		assertTrue(locks.unlockSession(a, "t"));
		assertFalse(locks.unlockSession(a, "t"), "released once");
		assertTrue(locks.tryLockSession(b, "t"));
		locks.runEnded(b);
		assertTrue(locks.tryLock(a, "t"));
	}

	@Test
	void unlockingTheSessionKeepsALockOfTheRunningTransaction() {
		InJvmRunLocks locks = new InJvmRunLocks();
		Connection a = connection(new AtomicBoolean());
		Connection b = connection(new AtomicBoolean());
		assertTrue(locks.tryLockSession(a, "t"));
		assertTrue(locks.tryLock(a, "t"));
		assertTrue(locks.unlockSession(a, "t"));
		assertFalse(locks.tryLock(b, "t"));
		locks.transactionEnded(a);
		assertTrue(locks.tryLock(b, "t"));
	}

	@Test
	void theLockOfAClosedConnectionIsTakenOver() {
		InJvmRunLocks locks = new InJvmRunLocks();
		AtomicBoolean closed = new AtomicBoolean();
		Connection a = connection(closed);
		Connection b = connection(new AtomicBoolean());
		assertTrue(locks.tryLockSession(a, "t"));
		assertFalse(locks.tryLockSession(b, "t"));
		closed.set(true);
		assertTrue(locks.tryLockSession(b, "t"));
	}

	@Test
	void waitsForALockAtMostTheGivenTime() {
		InJvmRunLocks locks = new InJvmRunLocks();
		Connection a = connection(new AtomicBoolean());
		Connection b = connection(new AtomicBoolean());
		assertTrue(locks.tryLock(a, "t"));
		long started = System.nanoTime();
		assertFalse(locks.lock(b, "t", Duration.ofMillis(100)));
		assertTrue(System.nanoTime() - started >= 100_000_000L);
		assertFalse(locks.lock(b, "t", Duration.ZERO));
		locks.transactionEnded(a);
		assertTrue(locks.lock(b, "t", Duration.ofMillis(100)));
	}
}
