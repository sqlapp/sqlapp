package dev.sqlapp.data.db.maintenance;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;

import org.junit.jupiter.api.Test;

class RunLockHoldersTest {

	private static Connection connection(Callable<Boolean> isClosed) {
		return (Connection) Proxy.newProxyInstance(RunLockHoldersTest.class.getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> {
					if (method.getName().equals("isClosed")) {
						return isClosed.call();
					}
					throw new UnsupportedOperationException(method.getName());
				});
	}

	@Test
	void readsAnOpenAndAClosedConnection() {
		assertFalse(RunLockHolders.isClosed(connection(() -> false)));
		assertTrue(RunLockHolders.isClosed(connection(() -> true)));
	}

	@Test
	void takesAFailingCheckAsClosed() {
		assertTrue(RunLockHolders.isClosed(connection(() -> {
			throw new SQLException("closed");
		})));
	}

	@Test
	void takesABusyConnectionAsOpenWithoutWaitingForIt() throws Exception {
		CountDownLatch release = new CountDownLatch(1);
		try {
			long start = System.nanoTime();
			assertFalse(RunLockHolders.isClosed(connection(() -> {
				release.await();
				return true;
			}), Duration.ofMillis(200)));
			assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(5)) < 0);
		} finally {
			release.countDown();
		}
	}
}
