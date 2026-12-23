/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.db2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.Locale;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.dialect.db2.partition.Db2PartitionApplySupport;
import dev.sqlapp.data.db.dialect.db2.partition.Db2PartitionInspector;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.partition.ParentTableIdentity;

/**
 * The run lock of partition maintenance on Db2: {@code DBMS_LOCK} when the
 * module is in {@code SYSCAT.MODULES}; otherwise an in-JVM lock that the plan
 * reports. Another session asks {@code DBMS_LOCK} for the same name, to see
 * that the lock is one of the database. See
 * {@code docs/gradle-plugin/partition-maintenance.md}.
 */
class Db2PartitionRunLockDockerTest {

	@ParameterizedTest
	@ValueSource(strings = { "icr.io/db2_community/db2:11.5.8.0", "icr.io/db2_community/db2:12.1.5.0" })
	void usesTheLockOfTheDatabase(String image) throws Exception {
		SqlReadyDb2Container container = new SqlReadyDb2Container(image);
		container.start();
		try (Connection first = container.createConnection("");
				Connection second = container.createConnection("");
				Connection other = container.createConnection("")) {
			String schema = container.getUsername().toUpperCase(Locale.ROOT);
			ParentTableIdentity parent = new ParentTableIdentity(4711L, schema, "EVENTS_RUN_LOCK");
			boolean available = Db2PartitionApplySupport.isDbmsLockAvailable(first);
			System.out.println(image + ": DBMS_LOCK in SYSCAT.MODULES = " + available);
			assertEquals(!available, new Db2PartitionInspector().observe(first).inJvmRunLock());
			Db2PartitionApplySupport support = new Db2PartitionApplySupport();
			assertTrue(support.tryLock(first, parent));
			assertFalse(support.tryLock(second, parent));
			if (available) {
				String key = lockKey(support, first, parent);
				// 1: another session holds it, as the database sees it
				assertEquals(1, request(other, key));
				support.transactionEnded(first);
				assertEquals(0, request(other, key));
				release(other, key);
				// the session lock of a concurrent detach lasts over transactions
				assertTrue(support.tryLockSession(first, parent));
				support.transactionEnded(first);
				assertEquals(1, request(other, key));
				assertTrue(support.unlockSession(first, parent));
				assertEquals(0, request(other, key));
				release(other, key);
			} else {
				support.transactionEnded(first);
			}
			assertTrue(support.tryLock(second, parent));
			support.runEnded(second);
			support.runEnded(first);
		} finally {
			if (!ReusableTestcontainers.isReuseEnabled()) {
				container.stop();
			}
		}
	}

	private static String lockKey(Db2PartitionApplySupport support, Connection connection, ParentTableIdentity parent)
			throws Exception {
		Method method = Db2PartitionApplySupport.class.getDeclaredMethod("lockKey", Connection.class,
				ParentTableIdentity.class);
		method.setAccessible(true);
		return (String) method.invoke(support, connection, parent);
	}

	private static String handle(Connection connection, String key) throws SQLException {
		try (CallableStatement alloc = connection.prepareCall("CALL DBMS_LOCK.ALLOCATE_UNIQUE(?, ?)")) {
			alloc.setString(1, key);
			alloc.registerOutParameter(2, Types.VARCHAR);
			alloc.execute();
			return alloc.getString(2);
		}
	}

	/**
	 * @return the result of {@code DBMS_LOCK.REQUEST} without waiting: 0, 1 when
	 *         another session holds the lock, or 9 for any other
	 */
	private static int request(Connection connection, String key) throws SQLException {
		String handle = handle(connection, key).replace("'", "''");
		try (Statement statement = connection.createStatement()) {
			statement.execute("BEGIN DECLARE r INTEGER; SET r = DBMS_LOCK.REQUEST('" + handle + "', 6, 0, FALSE);"
					+ " IF r = 1 THEN SIGNAL SQLSTATE '75T01' SET MESSAGE_TEXT = 'held';"
					+ " ELSEIF r <> 0 THEN SIGNAL SQLSTATE '75T09' SET MESSAGE_TEXT = 'other'; END IF; END");
			return 0;
		} catch (SQLException e) {
			if (e.getSQLState() != null && e.getSQLState().startsWith("75T0")) {
				return Integer.parseInt(e.getSQLState().substring(4));
			}
			throw e;
		}
	}

	private static void release(Connection connection, String key) throws SQLException {
		String handle = handle(connection, key).replace("'", "''");
		try (Statement statement = connection.createStatement()) {
			statement.execute("BEGIN DECLARE r INTEGER; SET r = DBMS_LOCK.RELEASE('" + handle + "');"
					+ " IF r <> 0 THEN SIGNAL SQLSTATE '75T09' SET MESSAGE_TEXT = 'release'; END IF; END");
		}
	}
}
