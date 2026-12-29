/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sqlserver;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.SQLException;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mssqlserver.MSSQLServerContainer;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Synonym;

/** Each invocation owns a disposable local database; no external server is used. */
class SqlServerSynonymDockerTest {
	@ParameterizedTest
	@ValueSource(strings = { "2017-latest", "2025-latest" })
	void recreatesMetadataTargetsAndReplacesThemTransactionally(final String version) throws Exception {
		try (var db = new MSSQLServerContainer("mcr.microsoft.com/mssql/server:" + version).acceptLicense()
				.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
						.withPortBindings(new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(1433))))) {
			db.start();
			try (var connection = db.createConnection(""); var statement = connection.createStatement()) {
				statement.execute("CREATE DATABASE SQLAPP_SYNONYMS");
				statement.execute("USE SQLAPP_SYNONYMS");
				statement.execute("CREATE SCHEMA [sales.data]");
				statement.execute("CREATE TABLE [sales.data].[items]]1](id int)");
				statement.execute("CREATE TABLE [sales.data].[items]]2](id int)");
				statement.execute("INSERT INTO [sales.data].[items]]1] VALUES (1)");
				statement.execute("INSERT INTO [sales.data].[items]]2] VALUES (2)");
				final var dialect = DialectResolver.getInstance().getDialect(connection);
				final var registry = dialect.createSqlFactoryRegistry();
				System.out.println("SQL Server synonym verification: " + connection.getMetaData().getDatabaseProductVersion()
						+ "; JDBC " + connection.getMetaData().getDriverVersion());
				statement.execute("CREATE SYNONYM [sales.data].[alias]]name] FOR [SQLAPP_SYNONYMS].[sales.data].[items]]1]");
				final var original = read(connection, dialect, "alias]name");
				assertEquals("[SQLAPP_SYNONYMS].[sales.data].[items]]1]", original.getObjectName());
				for (final var sql : registry.createSqlRequired(original, SqlType.DROP))
					statement.execute(sql.getSqlText());
				for (final var sql : registry.createSqlRequired(original, SqlType.CREATE))
					statement.execute(sql.getSqlText());
				assertEquals(original.getObjectName(), read(connection, dialect, "alias]name").getObjectName());
				assertValue(connection, 1);
				// The reader preserves full multipart names; split model names are also accepted.
				final var split = new Synonym("split").setSchemaName("sales.data")
						.setObjectSchemaName("sales.data").setObjectName("items]1");
				statement.execute(registry.createSqlRequired(split, SqlType.CREATE).getFirst().getSqlText());
				final var reserved = new Synonym("select").setSchemaName("sales.data").setObjectName("[sales.data].[items]]1]");
				statement.execute(registry.createSqlRequired(reserved, SqlType.CREATE).getFirst().getSqlText());
				statement.execute(registry.createSqlRequired(reserved, SqlType.DROP).getFirst().getSqlText());
				final var omitted = new Synonym("missing").setSchemaName("sales.data")
						.setObjectName("SQLAPP_SYNONYMS..not_created");
				// CREATE does not require the target to exist, and retains the omitted schema.
				statement.execute(registry.createSqlRequired(omitted, SqlType.CREATE).getFirst().getSqlText());
				assertEquals("[SQLAPP_SYNONYMS]..[not_created]", read(connection, dialect, "missing").getObjectName());
				statement.execute("CREATE USER limited WITHOUT LOGIN");
				statement.execute("EXECUTE AS USER = 'limited'");
				try {
					final var denied = new Synonym("denied").setSchemaName("sales.data").setObjectName("dbo.items");
					assertThrows(SQLException.class,
							() -> statement.execute(registry.createSqlRequired(denied, SqlType.CREATE).getFirst().getSqlText()));
				} finally {
					statement.execute("REVERT");
				}
				statement.execute("GRANT SELECT ON OBJECT::[sales.data].[alias]]name] TO limited");
				final var target = original.clone().setObjectName("[SQLAPP_SYNONYMS].[sales.data].[items]]2]");
				final var difference = original.diff(target);
				final var replacement = registry.getSqlFactory(difference).createDiffSql(difference);
				assertTrue(replacement.stream().anyMatch(s -> s.getSqlText().contains("WARNING:")));
				connection.setAutoCommit(false);
				for (final SqlOperation sql : replacement)
					statement.execute(sql.getSqlText());
				assertValue(connection, 2);
				assertEquals(0, grantCount(connection));
				connection.rollback();
				assertValue(connection, 1);
				assertEquals(1, grantCount(connection));
				connection.rollback();
				connection.setAutoCommit(true);
				for (final SqlOperation sql : replacement)
					statement.execute(sql.getSqlText());
				assertValue(connection, 2);
				assertEquals(target.getObjectName(), read(connection, dialect, "alias]name").getObjectName());
				assertEquals(0, grantCount(connection));
			}
		}
	}

	private static Synonym read(final Connection connection, final Dialect dialect, final String name) {
		final var reader = dialect.getCatalogReader().getSchemaReader().getSynonymReader();
		reader.setSchemaName("sales.data");
		return reader.getAll(connection).stream().filter(s -> name.equals(s.getName())).findFirst().orElseThrow();
	}

	private static void assertValue(final Connection connection, final int value) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT id FROM [sales.data].[alias]]name]")) {
			assertTrue(rows.next());
			assertEquals(value, rows.getInt(1));
			assertFalse(rows.next());
		}
	}

	private static int grantCount(final Connection connection) throws SQLException {
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(
				"SELECT COUNT(*) FROM sys.database_permissions WHERE major_id=OBJECT_ID(N'[sales.data].[alias]]name]') AND grantee_principal_id=USER_ID('limited')")) {
			assertTrue(rows.next());
			return rows.getInt(1);
		}
	}
}
