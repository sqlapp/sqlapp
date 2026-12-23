/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.oracle.OracleContainer;

import dev.sqlapp.data.db.dialect.oracle.partition.OraclePartitionApplySupport;
import dev.sqlapp.data.db.dialect.oracle.partition.OraclePartitionInspector;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.partition.ParentTableIdentity;

/**
 * The run lock of partition maintenance on Oracle: {@code DBMS_LOCK} when the
 * user can execute it, read from {@code ALL_OBJECTS}; otherwise an in-JVM lock
 * that the plan reports. See
 * {@code docs/gradle-plugin/partition-maintenance.md}.
 */
class OraclePartitionRunLockDockerTest {

	private static final OracleContainer ORACLE = ReusableTestcontainers
			.configure(new OracleContainer(OracleTestEnvironment.image()));

	@BeforeAll
	static void start() {
		ReusableTestcontainers.start(ORACLE);
	}

	@AfterAll
	static void stop() {
		ReusableTestcontainers.stop(ORACLE);
	}

	private static Connection user() throws SQLException {
		return ORACLE.createConnection("");
	}

	private static Connection admin() throws SQLException {
		return DriverManager.getConnection(ORACLE.getJdbcUrl(), "system", ORACLE.getPassword());
	}

	/** SYS, which owns {@code DBMS_LOCK} and grants it. */
	private static Connection sys() throws SQLException {
		java.util.Properties properties = new java.util.Properties();
		properties.setProperty("user", "sys");
		properties.setProperty("password", ORACLE.getPassword());
		properties.setProperty("internal_logon", "sysdba");
		return DriverManager.getConnection(ORACLE.getJdbcUrl(), properties);
	}

	private static long userLocks(Statement admin) throws SQLException {
		try (ResultSet rs = admin.executeQuery("SELECT COUNT(*) FROM V$LOCK WHERE TYPE = 'UL'")) {
			rs.next();
			return rs.getLong(1);
		}
	}

	@Test
	void usesDbmsLockOnlyWhenTheUserCanExecuteIt() throws Exception {
		String user = ORACLE.getUsername().toUpperCase(Locale.ROOT);
		ParentTableIdentity parent = new ParentTableIdentity(4711L, user, "EVENTS_RUN_LOCK");
		try (Connection sys = sys(); Statement sql = sys.createStatement()) {
			sql.execute("REVOKE EXECUTE ON SYS.DBMS_LOCK FROM " + user);
		} catch (SQLException e) {
			// ORA-01927: not granted, the state of a new user
			assertEquals(1927, e.getErrorCode(), e.getMessage());
		}
		// without the privilege: the in-JVM lock, which the plan reports
		try (Connection first = user();
				Connection second = user();
				Connection admin = admin();
				Statement sql = admin.createStatement()) {
			assertFalse(OraclePartitionApplySupport.isDbmsLockAvailable(first));
			assertTrue(new OraclePartitionInspector().observe(first).inJvmRunLock());
			OraclePartitionApplySupport support = new OraclePartitionApplySupport();
			assertTrue(support.tryLock(first, parent));
			assertFalse(support.tryLock(second, parent));
			assertEquals(0, userLocks(sql));
			support.runEnded(first);
			assertTrue(support.tryLock(second, parent));
			support.runEnded(second);
		}
		try (Connection sys = sys(); Statement sql = sys.createStatement()) {
			sql.execute("GRANT EXECUTE ON SYS.DBMS_LOCK TO " + user);
		}
		try {
			// with the privilege: a lock of the database, which another session sees
			try (Connection first = user();
					Connection second = user();
					Connection admin = admin();
					Statement sql = admin.createStatement()) {
				assertTrue(OraclePartitionApplySupport.isDbmsLockAvailable(first));
				assertFalse(new OraclePartitionInspector().observe(first).inJvmRunLock());
				OraclePartitionApplySupport support = new OraclePartitionApplySupport();
				long before = userLocks(sql);
				assertTrue(support.tryLock(first, parent));
				assertEquals(before + 1, userLocks(sql));
				assertFalse(support.tryLock(second, parent));
				// the lock lasts until the transaction ends, and is then released
				support.transactionEnded(first);
				assertEquals(before, userLocks(sql));
				assertTrue(support.tryLock(second, parent));
				support.runEnded(second);
				assertEquals(before, userLocks(sql));
				// the session lock of a concurrent detach lasts over transactions
				assertTrue(support.tryLockSession(first, parent));
				support.transactionEnded(first);
				assertFalse(support.tryLock(second, parent));
				assertTrue(support.unlockSession(first, parent));
				assertTrue(support.tryLock(second, parent));
				support.runEnded(second);
				support.runEnded(first);
				assertEquals(before, userLocks(sql));
			}
		} finally {
			try (Connection sys = sys(); Statement sql = sys.createStatement()) {
				sql.execute("REVOKE EXECUTE ON SYS.DBMS_LOCK FROM " + user);
			}
		}
	}
}
