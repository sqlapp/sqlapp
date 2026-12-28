/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.migration.schema;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.diagnostics.DisposableSchemaScope;

class ReplayMigrationsCommandTest {
	@TempDir Path dir;
	JDBCDataSource ds;
	Path sql;
	@BeforeEach void setup() throws Exception {
		ds = new JDBCDataSource();
		ds.setUrl("jdbc:hsqldb:mem:replay" + UUID.randomUUID().toString().replace("-", ""));
		ds.setUser("SA");
		ds.setPassword("");
		sql = Files.createDirectory(dir.resolve("sql"));
	}
	@AfterEach void shutdown() throws Exception { execute("SHUTDOWN"); }
	void execute(String sql) throws Exception {
		try (var c = ds.getConnection(); var s = c.createStatement()) { s.execute(sql); }
	}
	long count(String sql) throws Exception {
		try (var c = ds.getConnection(); var s = c.createStatement(); var r = s.executeQuery(sql)) { r.next(); return r.getLong(1); }
	}
	ReplayMigrationsCommand configure(ReplayMigrationsCommand command) {
		command.setDataSource(ds);
		command.setSqlDirectory(sql.toFile());
		command.setReplayEnabled(true);
		command.setTarget("catalog");
		command.setOutputFile(dir.resolve("before.xml").toFile());
		return command;
	}
	ReplayMigrationsCommand command() { return configure(new ReplayMigrationsCommand()); }
	Catalog output() throws Exception { return (Catalog) SchemaUtils.readXml(dir.resolve("before.xml").toFile()); }
	long publicTables() throws Exception { return count("SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA='PUBLIC'"); }

	@Test void replayOrdersFilesExcludesBothHistoriesAndRowsAndPreservesUnrelatedSchemas() throws Exception {
		execute("CREATE SCHEMA OTHER AUTHORIZATION DBA");
		execute("CREATE TABLE OTHER.KEEP_ME(ID INT)");
		Files.writeString(sql.resolve("10_alter.sql"), "ALTER TABLE CUSTOMER ADD NAME VARCHAR(20);");
		Files.writeString(sql.resolve("2_create.sql"), "CREATE TABLE CUSTOMER(ID INT PRIMARY KEY); INSERT INTO CUSTOMER VALUES(1);");
		Files.writeString(sql.resolve("R__view.sql"), "CREATE VIEW CUSTOMER_VIEW AS SELECT ID,NAME FROM CUSTOMER;");
		var command = command();
		command.setRepeatableMigrations(true);
		command.run();
		var catalog = output();
		assertEquals(List.of("PUBLIC"), catalog.getSchemas().stream().map(Schema::getName).toList());
		var schema = catalog.getSchemas().get("PUBLIC");
		assertEquals(1, schema.getTables().size());
		assertEquals(2, schema.getTables().get("CUSTOMER").getColumns().size());
		assertTrue(schema.getTables().get("CUSTOMER").getRows().isEmpty());
		assertEquals(1, schema.getViews().size());
		assertEquals(0, publicTables());
		assertEquals(1, count("SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA='OTHER'"));
		assertNull(command.getResult().cleanupFailure());
		// A second replay really executes from an empty target.
		command.run();
		assertEquals(List.of(2L, 10L), command.getResult().migration().committedVersions());
	}

	@Test void discoversAndDropsNewSchemasOnSuccessAndFailure() throws Exception {
		Files.writeString(sql.resolve("1_create.sql"), "CREATE SCHEMA APP AUTHORIZATION DBA; CREATE TABLE APP.T(ID INT);");
		var command = command();
		command.run();
		assertNotNull(output().getSchemas().get("APP"));
		assertEquals(0, count("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SCHEMATA WHERE SCHEMA_NAME='APP'"));
		Files.writeString(dir.resolve("before.xml"), "previous XML");
		Files.writeString(sql.resolve("2_fail.sql"), "INVALID SQL;");
		assertThrows(RuntimeException.class, command::run);
		assertEquals("previous XML", Files.readString(dir.resolve("before.xml")));
		assertEquals(0, count("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SCHEMATA WHERE SCHEMA_NAME='APP'"));
		assertEquals(0, publicTables());
	}

	@Test void refusesNonEmptyBeforeCleanupAndProtectsOriginalXml() throws Exception {
		execute("CREATE TABLE KEEP_ME(ID INT)");
		Files.writeString(dir.resolve("before.xml"), "previous XML");
		var command = command();
		assertThrows(RuntimeException.class, command::run);
		assertNull(command.getResult());
		assertEquals(1, publicTables());
		assertEquals("previous XML", Files.readString(dir.resolve("before.xml")));
	}

	@Test void checksExplicitScopeAndCurrentHistorySchemaBeforeMutatingEither() throws Exception {
		execute("CREATE SCHEMA APP AUTHORIZATION DBA");
		execute("CREATE TABLE APP.KEEP_ME(ID INT)");
		var command = command();
		command.setIncludeSchemas(List.of("APP"));
		assertThrows(RuntimeException.class, command::run);
		assertEquals(0, publicTables());
		assertEquals(1, count("SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA='APP'"));
	}

	@Test void explicitOutputScopeOmitsCurrentSchemaAndSupportsSchemaRoot() throws Exception {
		execute("CREATE SCHEMA APP AUTHORIZATION DBA");
		Files.writeString(sql.resolve("1_create.sql"), "CREATE TABLE APP.T(ID INT);");
		var command = command();
		command.setIncludeSchemas(List.of("APP"));
		command.setTarget("schema");
		command.run();
		var schema = (Schema) SchemaUtils.readXml(dir.resolve("before.xml").toFile());
		assertEquals("APP", schema.getName());
		assertEquals(1, schema.getTables().size());
		assertEquals(0, publicTables());
		assertEquals(1, count("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SCHEMATA WHERE SCHEMA_NAME='APP'"));
	}

	@Test void readFailurePreservesXmlAndCleansCreatedObjects() throws Exception {
		Files.writeString(sql.resolve("1_create.sql"), "CREATE TABLE T(ID INT);");
		Files.writeString(dir.resolve("before.xml"), "previous XML");
		var command = configure(new ReplayMigrationsCommand() {
			@Override protected Schema readSchema(DisposableSchemaScope scope, String name) throws SQLException { throw new SQLException("read failed"); }
		});
		assertThrows(RuntimeException.class, command::run);
		assertEquals("previous XML", Files.readString(dir.resolve("before.xml")));
		assertEquals(0, publicTables());
	}

	@Test void cleanupFailureWarnsAndStillPublishesXml() throws Exception {
		Files.writeString(sql.resolve("1_create.sql"), "CREATE TABLE T(ID INT);");
		var command = configure(new ReplayMigrationsCommand() {
			@Override protected String cleanUp(DisposableSchemaScope scope, Set<String> names, List<String> created, Connection connection) { return "injected cleanup failure"; }
		});
		command.run();
		assertNotNull(output().getSchemas().get("PUBLIC").getTables().get("T"));
		assertEquals("injected cleanup failure", command.getResult().cleanupFailure());
		assertFalse(command.getResult().warnings().isEmpty());
		assertThrows(RuntimeException.class, command()::run);
	}

	@Test void keepObjectsRetainsObjectsAndBothHistoriesButDoesNotExportHistory() throws Exception {
		Files.writeString(sql.resolve("1_create.sql"), "CREATE TABLE T(ID INT);");
		Files.writeString(sql.resolve("R__view.sql"), "CREATE VIEW V AS SELECT * FROM T;");
		var command = command();
		command.setKeepObjects(true);
		command.setRepeatableMigrations(true);
		command.run();
		assertTrue(command.getResult().objectsKept());
		assertEquals(3, count("SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA='PUBLIC' AND TABLE_TYPE='BASE TABLE'"));
		assertEquals(1, output().getSchemas().get("PUBLIC").getTables().size());
	}

	@Test void noPendingSqlStillExecutesSetupAndFinalizeAndWarns() throws Exception {
		var setup = Files.createDirectory(dir.resolve("setup"));
		var finalize = Files.createDirectory(dir.resolve("finalize"));
		Files.writeString(setup.resolve("1.sql"), "CREATE TABLE HOOKS(ID INT);");
		Files.writeString(finalize.resolve("1.sql"), "ALTER TABLE HOOKS ADD NAME VARCHAR(10);");
		var command = command();
		command.setSetupSqlDirectory(setup.toFile());
		command.setFinalizeSqlDirectory(finalize.toFile());
		command.run();
		assertEquals(2, output().getSchemas().get("PUBLIC").getTables().get("HOOKS").getColumns().size());
		assertFalse(command.getResult().warnings().isEmpty());
	}

	@Test void enabledRepeatableAloneDoesNotWarnAndRecursiveFilesAreRead() throws Exception {
		var nested = Files.createDirectory(sql.resolve("nested"));
		Files.writeString(nested.resolve("R__table.sql"), "CREATE TABLE T(ID INT);");
		var command = command();
		command.setRecursive(true);
		command.setRepeatableMigrations(true);
		command.run();
		assertTrue(command.getResult().warnings().isEmpty());
		assertEquals(1, output().getSchemas().get("PUBLIC").getTables().size());
	}

	@Test void invalidConfigurationDoesNotCreateHistoryOrReplaceXml() throws Exception {
		Files.writeString(dir.resolve("before.xml"), "previous XML");
		var command = command();
		command.setSqlDirectory(null);
		assertThrows(RuntimeException.class, command::run);
		command.setSqlDirectory(dir.resolve("missing").toFile());
		assertThrows(RuntimeException.class, command::run);
		command.setSqlDirectory(dir.resolve("before.xml").toFile());
		assertThrows(RuntimeException.class, command::run);
		command = command(); command.setDataSource(null);
		assertThrows(RuntimeException.class, command::run);
		command = command(); command.setReplayEnabled(false);
		assertThrows(RuntimeException.class, command::run);
		command = command(); command.setTarget("tables");
		assertThrows(RuntimeException.class, command::run);
		assertEquals(0, publicTables());
		assertEquals("previous XML", Files.readString(dir.resolve("before.xml")));
	}

	@Test void incorrectlyCasedSchemaRefusesBeforeMutation() throws Exception {
		execute("CREATE SCHEMA APP AUTHORIZATION DBA");
		execute("CREATE TABLE APP.KEEP_ME(ID INT)");
		Files.writeString(dir.resolve("before.xml"), "previous XML");
		var command = command();
		command.setIncludeSchemas(List.of("app"));
		var failure = assertThrows(RuntimeException.class, command::run);
		assertTrue(failure.getMessage().contains("case mismatch"), failure.getMessage());
		assertNull(command.getResult());
		assertEquals(0, publicTables());
		assertEquals(1, count("SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA='APP'"));
		assertEquals("previous XML", Files.readString(dir.resolve("before.xml")));
	}

	@Test void missingOutputSchemaFailsAndPreservesXml() throws Exception {
		Files.writeString(dir.resolve("before.xml"), "previous XML");
		Files.writeString(sql.resolve("1_create.sql"), "CREATE TABLE T(ID INT);");
		var command = command();
		command.setIncludeSchemas(List.of("MISSING"));
		var failure = assertThrows(RuntimeException.class, command::run);
		assertTrue(failure.getMessage().contains("MISSING"), failure.getMessage());
		assertEquals("previous XML", Files.readString(dir.resolve("before.xml")));
		assertEquals(0, publicTables());
	}

	@Test void defaultSchemaRootRequiresExplicitCatalogForMultipleSchemas() throws Exception {
		Files.writeString(dir.resolve("before.xml"), "previous XML");
		Files.writeString(sql.resolve("1_create.sql"), "CREATE SCHEMA APP AUTHORIZATION DBA; CREATE TABLE APP.T(ID INT);");
		var command = command();
		command.setTarget(new ReplayMigrationsCommand().getTarget());
		var failure = assertThrows(RuntimeException.class, command::run);
		assertTrue(failure.getMessage().contains("target = catalog"), failure.getMessage());
		assertEquals("previous XML", Files.readString(dir.resolve("before.xml")));
		assertEquals(0, publicTables());
		assertEquals(0, count("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SCHEMATA WHERE SCHEMA_NAME='APP'"));
	}

	@Test void currentSchemaComesFromDialectReaderWhenJdbcSchemaIsNull() throws Exception {
		Files.writeString(sql.resolve("1_create.sql"), "CREATE TABLE T(ID INT);");
		var first = new java.util.concurrent.atomic.AtomicBoolean(true);
		var lookups = new java.util.concurrent.atomic.AtomicInteger();
		JDBCDataSource wrapped = new JDBCDataSource() {
			@Override public Connection getConnection() throws SQLException {
				Connection delegate = super.getConnection();
				if (!first.getAndSet(false)) return delegate;
				return (Connection) java.lang.reflect.Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
						(proxy, method, args) -> {
							if (method.getName().equals("getSchema")) return null;
							try { return method.invoke(delegate, args); }
							catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
						});
			}
		};
		wrapped.setUrl(ds.getUrl()); wrapped.setUser("SA"); wrapped.setPassword("");
		var dialect = new dev.sqlapp.data.db.dialect.hsql.Hsql(null) {
			@Override public dev.sqlapp.data.db.metadata.CatalogReader getCatalogReader() {
				return new dev.sqlapp.data.db.dialect.hsql.metadata.HsqlCatalogReader(this) {
					@Override protected dev.sqlapp.data.db.metadata.SchemaReader newSchemaReader() {
						return new dev.sqlapp.data.db.dialect.hsql.metadata.HsqlSchemaReader(getDialect()) {
							@Override public String getCurrentSchemaName(Connection connection) throws SQLException {
								assertNull(connection.getSchema());
								lookups.incrementAndGet();
								return "PUBLIC";
							}
						};
					}
				};
			}
		};
		var command = configure(new ReplayMigrationsCommand() {
			@Override public dev.sqlapp.data.db.dialect.Dialect getDialect(Connection connection) { return dialect; }
		});
		command.setDataSource(wrapped);
		command.run();
		assertEquals(1, lookups.get());
		assertEquals(1, output().getSchemas().get("PUBLIC").getTables().size());
	}
}
