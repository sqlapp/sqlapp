/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.bulk.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientException;

import org.junit.jupiter.api.Test;

import dev.sqlapp.jdbc.bulk.BulkUpsertTransaction;

class BulkMigrationRetryOptionTest {
	@Test
	void rejectsInvalidRetryPolicyWhileBuildingIt() {
		assertThrows(IllegalArgumentException.class, () -> BulkMigrationRetryOption.builder().maxRetries(-1).build());
		assertThrows(IllegalArgumentException.class,
				() -> BulkMigrationRetryOption.builder().initialBackoffMillis(2).maxBackoffMillis(1).build());
		assertThrows(IllegalArgumentException.class,
				() -> BulkMigrationRetryOption.builder().backoffMultiplier(Double.NaN).build());
		assertThrows(IllegalArgumentException.class, () -> BulkMigrationRetryOption.builder().sqlState(" ").build());
	}

	@Test
	void selectsOnlyConfiguredRetryableFailuresAndHonorsTheLimit() {
		final var retry = BulkMigrationRetryOption.builder().maxRetries(2).initialBackoffMillis(10).backoffMultiplier(3)
				.maxBackoffMillis(50).sqlState("40001").errorCode(1205).build();
		retry.validate();

		assertTrue(retry.shouldRetry(new SQLTransientException("transient"), 0));
		assertTrue(retry.shouldRetry(new SQLException("state", "40001"), 0));
		assertTrue(retry.shouldRetry(new SQLException("code", null, 1205), 1));
		assertFalse(retry.shouldRetry(new SQLException("other", "22000"), 0));
		assertFalse(retry.shouldRetry(new SQLTransientException("limit"), 2));
		assertEquals(10, retry.backoffMillis(1));
		assertEquals(30, retry.backoffMillis(2));
		assertEquals(50, retry.backoffMillis(3));
	}

	@Test
	void transactionCompletionFailureVetoesRetryEvenForConfiguredSqlState() throws Exception {
		final Connection connection = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { Connection.class }, (p, m, a) -> switch (m.getName()) {
				case "getAutoCommit" -> true;
				case "commit" -> throw new SQLException("commit failed", "08006", 19);
				default -> null;
				});
		final var retry = BulkMigrationRetryOption.builder().maxRetries(2).sqlState("08006").errorCode(19).build();
		assertTrue(retry.shouldRetry(new SQLException("transient", "08006"), 0));
		try (var tx = BulkUpsertTransaction.begin(connection, true)) {
			final var failure = assertThrows(SQLException.class, tx::commit);
			tx.rollback(failure);
			assertFalse(retry.shouldRetry(failure, 0));
			final var wrapped = new SQLTransientException("wrapped completion failure");
			wrapped.initCause(failure);
			assertFalse(retry.shouldRetry(wrapped, 0));
		}
	}
}
