/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.model;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.tidb.TiDb75;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings.Replacement;

class TiDbExecutionControlTest {
	private final TiDbMigrationModelExecutor executor = new TiDbMigrationModelExecutor(new TiDb75());

	@Test
	void validatesTiDbTimeoutRangeWithoutServerSideClamping() {
		assertEquals(3, executor.executionLockTimeoutSeconds(null));
		assertEquals(1, executor.executionLockTimeoutSeconds(Duration.ofSeconds(1)));
		assertEquals(3600, executor.executionLockTimeoutSeconds(Duration.ofSeconds(3600)));
		for (var timeout : List.of(Duration.ZERO, Duration.ofSeconds(-1), Duration.ofMillis(500),
				Duration.ofMillis(1500), Duration.ofSeconds(3601))) {
			assertThrows(IllegalArgumentException.class, () -> executor.beginRun(null, List.of(),
					new MigrationModelExecutionSettings(Replacement.AUTO, timeout, false)));
		}
		assertEquals(List.of("innodb_lock_wait_timeout"), executor.executionLockTimeoutVariables());
	}

	@Test
	void acceptsDeleteAndAutoButKeepsUnsupportedGuaranteesDisabled() throws Exception {
		var connection = (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(
				getClass().getClassLoader(), new Class<?>[] { java.sql.Connection.class }, (proxy, method, args) -> switch (method.getName()) {
				case "getAutoCommit" -> true;
				case "getCatalog" -> "app";
				default -> throw new AssertionError("Unexpected JDBC call: " + method.getName());
				});
		for (var replacement : List.of(Replacement.AUTO, Replacement.DELETE)) {
			executor.beginRun(connection, List.of(), new MigrationModelExecutionSettings(replacement, Duration.ofSeconds(1), false));
			executor.endRun(connection);
		}
		assertThrows(IllegalArgumentException.class, () -> executor.beginRun(null, List.of(),
				new MigrationModelExecutionSettings(Replacement.TRUNCATE, null, false)));
		assertThrows(IllegalArgumentException.class, () -> executor.reviewModels(null, List.of(),
				new MigrationModelExecutionSettings(Replacement.AUTO, null, true)));
		assertTrue(executor.supportsTreeSteps());
		assertFalse(executor.supportsTransactions());
	}
}
