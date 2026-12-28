package dev.sqlapp.data.db.dialect.saphana.partition;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * The in-JVM session run lock of SAP HANA, without a database.
 */
class SapHanaSessionRunLockTest {

	/** A connection on which every statement fails. */
	private static Connection connection() {
		return (Connection) Proxy.newProxyInstance(SapHanaSessionRunLockTest.class.getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> switch (method.getName()) {
				case "isClosed" -> false;
				case "hashCode" -> System.identityHashCode(proxy);
				case "equals" -> proxy == args[0];
				case "createStatement", "prepareStatement" -> throw new SQLException("no database");
				default -> throw new UnsupportedOperationException(method.getName());
				});
	}

	@Test
	void sessionLockExcludesOtherConnectionsUntilUnlockedAndSurvivesTransactionEnd() throws SQLException {
		SapHanaPartitionApplySupport support = new SapHanaPartitionApplySupport();
		Connection first = connection();
		Connection second = connection();
		TableIdentity table = new TableIdentity(System.nanoTime(), "APP", "JOBS");
		assertTrue(support.tryLockSession(first, table));
		// the lock of partition maintenance, taken and ended in a transaction
		assertTrue(support.tryLock(first, table));
		support.transactionEnded(first);
		assertFalse(support.tryLockSession(second, table), "a transaction end does not release it");
		assertFalse(support.tryLock(second, table), "it is the lock of partition maintenance");
		assertTrue(support.unlockSession(first, table));
		assertFalse(support.unlockSession(first, table), "not held any more");
		assertTrue(support.tryLockSession(second, table));
		support.runEnded(second);
		assertTrue(support.tryLockSession(first, table), "the end of the run releases it");
		support.runEnded(first);
	}
}
