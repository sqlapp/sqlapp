/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.model;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.migration.MigrationTreeStep;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;

/**
 * Tree-step guards that need no server; the behavior is verified in dockerTest.
 */
class SqlServerMigrationModelExecutorTest {
	private final SqlServerMigrationModelExecutor executor = new SqlServerMigrationModelExecutor(
			DialectResolver.getInstance().getDialect("Microsoft SQL Server", 16, 0, 2000));
	private final MigrationTreeStep step = new MigrationTreeStep("step", "1", List.of(),
			List.of(MigrationTreeStep.TableName.of("dbo", "t")), MigrationTreeStep.Replacement.APPEND,
			List.of(new Table("t")), (session, context) -> {
			});

	private static Connection connection(boolean autoCommit, List<String> calls) {
		return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> {
					calls.add(method.getName());
					if (method.getName().equals("getAutoCommit"))
						return autoCommit;
					throw new AssertionError("Unexpected connection operation: " + method.getName());
				});
	}

	@Test
	void supportsTreeStepsAndRequiresBeginRunBeforeBuildingOne() {
		assertTrue(executor.supportsTreeSteps());
		var calls = new ArrayList<String>();
		var failure = assertThrows(IllegalStateException.class,
				() -> executor.buildTreeStep(connection(false, calls), step, () -> {
					throw new AssertionError("the work must not run");
				}));
		assertTrue(failure.getMessage().contains("beginRun"), failure.getMessage());
		assertTrue(calls.isEmpty(), calls.toString());
	}

	@Test
	void stepsNeedTheCallersTransactionBeforeAnyCatalogRead() {
		var calls = new ArrayList<String>();
		assertThrows(IllegalArgumentException.class, () -> executor.beginRun(connection(true, calls), List.of(),
				List.of(step), MigrationModelExecutionSettings.DEFAULT));
		assertEquals(List.of("getAutoCommit"), calls);
	}
}
