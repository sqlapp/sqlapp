/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.model;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.mysql.DialectHolder;
import dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import dev.sqlapp.data.schemas.migration.MigrationModelUnitTestDefinition.Fixture;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings.Replacement;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;

class MySqlMigrationModelExecutorTest {
	@Test
	void resolvesOnlyMySql8019AndLaterIncludingNumericTinyIntVariants() {
		for (var dialect : List.of(DialectHolder.mysql8019Dialect, DialectHolder.mysql840Dialect,
				DialectHolder.mysql900Dialect)) {
			assertInstanceOf(MySqlMigrationModelExecutor.class, MigrationModelExecutorResolver.resolve(dialect));
			assertInstanceOf(MySqlMigrationModelExecutor.class, MigrationModelExecutorResolver
					.resolve(DialectHolder.getDialect(dialect, MySqlTinyInt1Mapping.NUMERIC)));
		}
		for (var dialect : List.of(DialectHolder.defaultDialect, DialectHolder.mysql570Dialect,
				DialectHolder.mysql800Dialect, DialectHolder.mysql801Dialect))
			assertTrue(MigrationModelExecutorResolver.find(dialect).isEmpty());
	}

	@Test
	void fixturesUseUnionAndUtf8HexWithoutBackslashModeDependencies() {
		var executor = MigrationModelExecutorResolver.resolve(DialectHolder.mysql840Dialect);
		assertFalse(executor.supportsTransactions());
		assertEquals("`select`", executor.identifier("select"));
		assertEquals("```select```", executor.identifier("`select`"));
		String fixture = executor.fixtureRelation(new Fixture(List.of("name"), List.of(List.of("日本語'\\")), null));
		assertTrue(fixture.contains("CONVERT(X'"));
		assertFalse(fixture.contains("日本語"));
		assertTrue(executor.fixtureRelation(new Fixture(List.of("name"), List.of(), null)).contains("WHERE 1=0"));
		assertThrows(IllegalArgumentException.class, () -> executor.identifier("a".repeat(65)));
	}

	@Test
	void castBackTypesAreExplicitAndRejectUnmodeledTypes() {
		assertEquals("UNSIGNED", MySqlMigrationModelExecutor.castType("bigint unsigned"));
		assertEquals("SIGNED", MySqlMigrationModelExecutor.castType("tinyint(1)"));
		assertEquals("decimal(12,2)", MySqlMigrationModelExecutor.castType("decimal(12,2)"));
		assertEquals("datetime(6)", MySqlMigrationModelExecutor.castType("timestamp(6)"));
		assertEquals("CHAR CHARACTER SET utf8mb4", MySqlMigrationModelExecutor.castType("varchar(30)"));
		assertThrows(IllegalArgumentException.class, () -> MySqlMigrationModelExecutor.castType("json"));
	}

	@Test
	void executionControlValidatesLockTimeoutLockNamesAndReplacementSettings() {
		assertEquals(3, AbstractMySqlFamilyMigrationModelExecutor.lockTimeoutSeconds(null));
		assertEquals(1, AbstractMySqlFamilyMigrationModelExecutor.lockTimeoutSeconds(Duration.ofSeconds(1)));
		assertEquals(31_536_000,
				AbstractMySqlFamilyMigrationModelExecutor.lockTimeoutSeconds(Duration.ofSeconds(31_536_000)));
		assertThrows(IllegalArgumentException.class,
				() -> AbstractMySqlFamilyMigrationModelExecutor.lockTimeoutSeconds(Duration.ofMillis(500)));
		assertThrows(IllegalArgumentException.class,
				() -> AbstractMySqlFamilyMigrationModelExecutor.lockTimeoutSeconds(Duration.ofMillis(1500)));
		assertThrows(IllegalArgumentException.class,
				() -> AbstractMySqlFamilyMigrationModelExecutor.lockTimeoutSeconds(Duration.ofSeconds(31_536_001)));

		String lockA = AbstractMySqlFamilyMigrationModelExecutor.lockName("sqlapp-mysql", "app", "orders");
		String lockB = AbstractMySqlFamilyMigrationModelExecutor.lockName("sqlapp-mysql", "app", "customers");
		assertEquals(64, lockA.length());
		assertEquals(lockA, AbstractMySqlFamilyMigrationModelExecutor.lockName("sqlapp-mysql", "app", "orders"));
		assertNotEquals(lockA, lockB);

		var executor = MigrationModelExecutorResolver.resolve(DialectHolder.mysql840Dialect);
		assertTrue(executor.supportsTreeSteps());
		assertThrows(IllegalArgumentException.class, () -> executor.reviewModels(null, List.of(),
				new MigrationModelExecutionSettings(Replacement.TRUNCATE, null, false)));
		assertThrows(IllegalArgumentException.class, () -> executor.beginRun(null, List.of(),
				new MigrationModelExecutionSettings(Replacement.TRUNCATE, null, false)));
		assertThrows(IllegalArgumentException.class, () -> executor.beginRun(null, List.of(),
				new MigrationModelExecutionSettings(Replacement.DELETE, Duration.ofMillis(500), false)));

		// Derived family executors stay opted out of execution control and structural rebuild.
		var derived = new AbstractMySqlFamilyMigrationModelExecutor(DialectHolder.mysql840Dialect) {
			@Override
			protected String outputCollation() {
				return "utf8mb4_0900_bin";
			}

			@Override
			protected String ownershipNamespace() {
				return "sqlapp-derived";
			}

			@Override
			protected dev.sqlapp.jdbc.transform.MigrationModelPublicationException publicationFailure(
					dev.sqlapp.jdbc.transform.MigrationModelPublicationException.Outcome outcome, String target,
					Throwable cause) {
				return new MySqlModelPublicationException(outcome, target, cause);
			}
		};
		assertFalse(derived.supportsTreeSteps());
		assertThrows(IllegalArgumentException.class, () -> derived.reviewModels(null, List.of(),
				new MigrationModelExecutionSettings(Replacement.DELETE, null, false)));
		assertThrows(IllegalArgumentException.class, () -> derived.beginRun(null, List.of(),
				new MigrationModelExecutionSettings(Replacement.AUTO, Duration.ofSeconds(5), false)));
		assertThrows(IllegalArgumentException.class, () -> derived.beginRun(null, List.of(),
				new MigrationModelExecutionSettings(Replacement.AUTO, null, true)));
	}
}
