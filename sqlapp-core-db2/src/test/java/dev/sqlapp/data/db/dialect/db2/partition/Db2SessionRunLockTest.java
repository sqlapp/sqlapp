package dev.sqlapp.data.db.dialect.db2.partition;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * The session run lock of Db2 11.5, which is the in-JVM lock, without a
 * database.
 */
class Db2SessionRunLockTest {

	/** A Db2 11.5 connection on which every statement fails. */
	private static Connection connection() {
		DatabaseMetaData meta = (DatabaseMetaData) Proxy.newProxyInstance(Db2SessionRunLockTest.class.getClassLoader(),
				new Class<?>[] { DatabaseMetaData.class }, (proxy, method, args) -> switch (method.getName()) {
				case "getDatabaseMajorVersion" -> 11;
				case "getDatabaseMinorVersion" -> 5;
				default -> throw new UnsupportedOperationException(method.getName());
				});
		return (Connection) Proxy.newProxyInstance(Db2SessionRunLockTest.class.getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> switch (method.getName()) {
				case "getMetaData" -> meta;
				case "isClosed" -> false;
				case "getAutoCommit" -> false;
				case "hashCode" -> System.identityHashCode(proxy);
				case "equals" -> proxy == args[0];
				case "createStatement", "prepareStatement" -> throw new SQLException("no database");
				default -> throw new UnsupportedOperationException(method.getName());
				});
	}

	@Test
	void sessionLockExcludesOtherConnectionsUntilUnlockedAndSurvivesTransactionEnd() throws SQLException {
		Db2PartitionApplySupport support = new Db2PartitionApplySupport();
		Connection first = connection();
		Connection second = connection();
		TableIdentity table = new TableIdentity(7, "APP", "LOCK_TEST_" + System.nanoTime());
		assertTrue(support.tryLockSession(first, table));
		assertTrue(support.tryLockSession(first, table), "the holder takes it again");
		support.transactionEnded(first);
		assertFalse(support.tryLockSession(second, table), "a transaction end does not release it");
		assertFalse(support.tryLock(second, table), "it is the lock of partition maintenance");
		assertTrue(support.unlockSession(first, table));
		assertFalse(support.unlockSession(first, table), "not held any more");
		assertTrue(support.tryLockSession(second, table));
		support.runEnded(second);
		assertTrue(support.tryLockSession(first, table), "the end of the run releases it");
		assertTrue(support.unlockSession(first, table));
	}
}
