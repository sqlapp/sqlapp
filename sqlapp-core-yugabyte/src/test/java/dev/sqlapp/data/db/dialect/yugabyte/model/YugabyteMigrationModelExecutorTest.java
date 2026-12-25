/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.yugabyte.model;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;

class YugabyteMigrationModelExecutorTest {
	@Test
	void providerKeepsProductAndEngineBoundaries() {
		var provider = new YugabyteMigrationModelExecutorProvider();
		assertTrue(provider.supports(new dev.sqlapp.data.db.dialect.yugabyte.Yugabyte15()));
		assertFalse(provider.supports(new dev.sqlapp.data.db.dialect.yugabyte.Yugabyte11()));
		assertFalse(provider.supports(dev.sqlapp.data.db.dialect.postgres.DialectHolder.postgreSQL110));
		assertInstanceOf(YugabyteMigrationModelExecutor.class,
				MigrationModelExecutorResolver.resolve(new dev.sqlapp.data.db.dialect.yugabyte.Yugabyte15()));
	}

	@Test
	void rejectsMissingDisabledOrReadOnlyServerCapabilitiesBeforeCatalogAccess() throws Exception {
		for (int invalid = 0; invalid < 4; invalid++) {
			String[] settings = { "on", "off", "on", "off" };
			settings[invalid] = invalid == 0 || invalid == 2 ? "off" : "on";
			assertRejected(settings);
			settings[invalid] = null;
			assertRejected(settings);
		}
	}

	@Test
	void rejectsTruncateOnTheOverloadTheRunnerCalls() {
		// The connection is not touched: the replacement is checked first.
		var connection = (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { java.sql.Connection.class }, (p, m, a) -> {
					throw new AssertionError(m);
				});
		var executor = new YugabyteMigrationModelExecutor(new dev.sqlapp.data.db.dialect.yugabyte.Yugabyte15());
		var truncate = new dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings(
				dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings.Replacement.TRUNCATE,
				java.time.Duration.ofSeconds(10));
		for (var run : java.util.List.<org.junit.jupiter.api.function.Executable>of(
				() -> executor.beginRun(connection, java.util.List.of(), java.util.List.of(), truncate),
				() -> executor.beginRun(connection, java.util.List.of(), truncate)))
			assertTrue(assertThrows(IllegalArgumentException.class, run).getMessage().contains("TRUNCATE"));
	}

	private void assertRejected(String[] settings) throws Exception {
		var rows = (java.sql.ResultSet) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { java.sql.ResultSet.class }, (p, m, a) -> switch (m.getName()) {
				case "next" -> true;
				case "getString" -> settings[(Integer) a[0] - 1];
				case "close" -> null;
				default -> throw new AssertionError(m);
				});
		var statement = (java.sql.Statement) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { java.sql.Statement.class }, (p, m, a) -> switch (m.getName()) {
				case "executeQuery" -> rows;
				case "close" -> null;
				default -> throw new AssertionError(m);
				});
		var connection = (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { java.sql.Connection.class }, (p, m, a) -> switch (m.getName()) {
				case "isReadOnly" -> false;
				case "createStatement" -> statement;
				default -> throw new AssertionError(m);
				});
		var executor = new YugabyteMigrationModelExecutor(new dev.sqlapp.data.db.dialect.yugabyte.Yugabyte15());
		assertThrows(IllegalArgumentException.class, () -> executor.validateModels(connection,
				java.util.List.of(new dev.sqlapp.data.schemas.migration.MigrationModel("test", "SELECT 1", null))));
	}

}
