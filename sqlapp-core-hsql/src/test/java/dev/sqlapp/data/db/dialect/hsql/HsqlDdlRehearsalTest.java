/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.hsql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.diagnostics.DiagnosticConfigurationException;
import dev.sqlapp.data.diagnostics.EvidenceMethod;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.CharacterSemantics;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.TableSpace;
import dev.sqlapp.data.schemas.View;
import dev.sqlapp.data.schemas.diagnostics.DdlRehearsal;
import dev.sqlapp.data.schemas.diagnostics.DdlRehearsalOptions;
import dev.sqlapp.data.schemas.diagnostics.DdlRehearsalOptions.RehearsalStatement;
import dev.sqlapp.data.schemas.diagnostics.DdlRehearsalResult;
import dev.sqlapp.data.schemas.diagnostics.DdlRehearsalResult.Cleanup;
import dev.sqlapp.data.schemas.diagnostics.DdlRehearsalResult.StatementOutcome;
import dev.sqlapp.data.schemas.diagnostics.DdlRehearsalResult.Status;

/**
 * DDL rehearsal against a disposable in-memory HSQLDB database.
 */
class HsqlDdlRehearsalTest {

	private JDBCDataSource dataSource;

	@BeforeEach
	void createDatabase() {
		dataSource = new JDBCDataSource();
		dataSource.setUrl("jdbc:hsqldb:mem:rehearsal" + UUID.randomUUID().toString().replace("-", ""));
		dataSource.setUser("SA");
		dataSource.setPassword("");
	}

	@AfterEach
	void dropDatabase() throws SQLException {
		execute("SHUTDOWN");
	}

	private void execute(final String... sqls) throws SQLException {
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			for (final String sql : sqls) {
				statement.execute(sql);
			}
		}
	}

	private long count(final String sql) throws SQLException {
		try (Connection connection = dataSource.getConnection();
				Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery(sql)) {
			rs.next();
			return rs.getLong(1);
		}
	}

	private long userTables() throws SQLException {
		return count("SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA NOT IN "
				+ "('INFORMATION_SCHEMA', 'SYSTEM_LOBS')");
	}

	private long schemas(final String name) throws SQLException {
		return count("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SCHEMATA WHERE SCHEMA_NAME = '" + name + "'");
	}

	static Catalog catalog(final String schemaName, final Consumer<Table> customizer) {
		final Catalog catalog = new Catalog("PUBLIC");
		catalog.setProductName("HSQL Database Engine");
		catalog.setProductMajorVersion(2);
		catalog.setProductMinorVersion(7);
		final Schema schema = new Schema(schemaName);
		catalog.getSchemas().add(schema);
		final Table table = new Table("CUSTOMER");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("NAME").setDataType(DataType.VARCHAR).setLength(100));
		table.setPrimaryKey(table.getColumns().get("ID"));
		schema.getTables().add(table);
		customizer.accept(table);
		return catalog;
	}

	static Catalog catalog(final Consumer<Table> customizer) {
		return catalog("PUBLIC", customizer);
	}

	private static final Consumer<Table> NONE = t -> {
	};

	private static final Consumer<Table> ADD_COLUMN = t -> t.getColumns()
			.add(new Column("EMAIL").setDataType(DataType.VARCHAR).setLength(200));

	@Test
	void generatedDiffPassesAndIsCleanedUp() throws SQLException {
		final DdlRehearsalResult result = DdlRehearsal.run(catalog(NONE), catalog(ADD_COLUMN),
				DdlRehearsalOptions.of(dataSource));
		assertEquals(Status.PASSED, result.status(), () -> result.reason() + " " + result.drift());
		assertTrue(result.policyPassed());
		assertEquals(EvidenceMethod.REHEARSAL, result.evidence());
		assertFalse(result.setup().isEmpty());
		assertFalse(result.statements().isEmpty());
		assertTrue(result.statements().stream()
				.allMatch(s -> s.outcome() == StatementOutcome.SUCCEEDED && DdlRehearsal.GENERATED.equals(s.source())));
		assertTrue(result.statements().getFirst().sql().contains("EMAIL"), result.statements().toString());
		assertNotNull(result.drift());
		assertNotNull(result.normalized());
		assertEquals(Cleanup.DROPPED, result.cleanup(), result.cleanupMessage());
		assertEquals(0, userTables());
		assertTrue(result.createdSchemas().isEmpty());
	}

	/** Reads the database as exportSchemaXml does for PUBLIC, then leaves it empty. */
	private Catalog exportedCatalog() throws SQLException {
		execute("CREATE TABLE CUSTOMER (ID INT NOT NULL PRIMARY KEY, NAME VARCHAR(100))");
		try (Connection connection = dataSource.getConnection()) {
			final Catalog catalog = DialectResolver.getInstance().getDialect(connection).getCatalogReader()
					.getAllFull(connection).getFirst();
			catalog.getSchemas().removeIf(schema -> !"PUBLIC".equals(schema.getName()));
			return catalog;
		} finally {
			execute("DROP TABLE CUSTOMER");
		}
	}

	@Test
	void exportedCatalogIsRehearsedWithoutServerObjects(@TempDir final File directory) throws Exception {
		final Catalog exported = exportedCatalog();
		exported.getTableSpaces().add(new TableSpace("pg_default"));
		final File file = new File(directory, "before.xml");
		exported.writeXml(file);
		final Catalog before = SchemaUtils.readXml(file);
		assertFalse(before.getRoles().isEmpty());
		assertFalse(before.getColumnPrivileges().isEmpty());
		final int roles = before.getRoles().size();
		final Catalog after = SchemaUtils.readXml(file);
		ADD_COLUMN.accept(after.getSchemas().get("PUBLIC").getTables().get("CUSTOMER"));
		final DdlRehearsalResult result = DdlRehearsal.run(before, after, DdlRehearsalOptions.of(dataSource));
		assertEquals(Status.PASSED, result.status(), () -> result.reason() + " " + result.setup());
		assertEquals(List.of(), result.database().warnings());
		assertEquals(1, result.statements().size(), result.statements().toString());
		assertEquals(Cleanup.DROPPED, result.cleanup(), result.cleanupMessage());
		assertEquals(roles, before.getRoles().size(), "the input is unchanged");
	}

	@Test
	void changedRolesAreReportedAsNotRehearsed() throws SQLException {
		final Catalog after = catalog(ADD_COLUMN);
		after.getRoles().add(new Role("REPORTING"));
		final DdlRehearsalResult result = DdlRehearsal.run(catalog(NONE), after, DdlRehearsalOptions.of(dataSource));
		assertEquals(Status.PASSED, result.status(), () -> result.reason() + " " + result.statements());
		assertEquals(1, result.database().warnings().size());
		assertTrue(result.database().warnings().getFirst().contains("roles are not rehearsed"),
				result.database().warnings().toString());
		assertEquals(0,
				count("SELECT COUNT(*) FROM INFORMATION_SCHEMA.APPLICABLE_ROLES WHERE ROLE_NAME = 'REPORTING'"));
	}

	@Test
	void exportedSchemaIsRehearsed() throws SQLException {
		final Schema before = exportedCatalog().getSchemas().get("PUBLIC").clone();
		before.setProductName("HSQL Database Engine");
		before.setProductMajorVersion(2);
		before.setCharacterSemantics(CharacterSemantics.Char);
		final Schema after = before.clone();
		ADD_COLUMN.accept(after.getTables().get("CUSTOMER"));
		final DdlRehearsalResult result = DdlRehearsal.run(before, after, DdlRehearsalOptions.of(dataSource));
		assertEquals(Status.PASSED, result.status(), () -> result.reason() + " " + result.setup());
		assertEquals(Cleanup.DROPPED, result.cleanup(), result.cleanupMessage());
	}

	@Test
	void failingStatementStopsTheMigration() throws SQLException {
		final DdlRehearsalResult result = DdlRehearsal.run(catalog(NONE), catalog(ADD_COLUMN),
				DdlRehearsalOptions.of(dataSource)
						.withStatements(List.of(
								new RehearsalStatement("V2.sql:1",
										"ALTER TABLE CUSTOMER ADD COLUMN EMAIL VARCHAR(200)"),
								new RehearsalStatement("V2.sql:2", "ALTER TABLE NO_SUCH_TABLE ADD COLUMN X INT"),
								new RehearsalStatement("V2.sql:3", "CREATE INDEX IX_NAME ON CUSTOMER (NAME)"))));
		assertEquals(Status.FAILED, result.status());
		assertFalse(result.policyPassed());
		assertEquals(List.of(StatementOutcome.SUCCEEDED, StatementOutcome.FAILED, StatementOutcome.NOT_RUN),
				result.statements().stream().map(s -> s.outcome()).toList());
		assertEquals("V2.sql:2", result.firstFailure().source());
		assertNotNull(result.firstFailure().sqlState());
		assertNull(result.drift());
		assertEquals(Cleanup.DROPPED, result.cleanup(), result.cleanupMessage());
		assertEquals(0, userTables());
	}

	@Test
	void handWrittenStatementsThatMissAChangeAreDrift() throws SQLException {
		final DdlRehearsalResult result = DdlRehearsal.run(catalog(NONE), catalog(ADD_COLUMN),
				DdlRehearsalOptions.of(dataSource).withStatements(
						List.of(new RehearsalStatement("V2.sql:1", "CREATE INDEX IX_NAME ON CUSTOMER (NAME)"))));
		assertEquals(Status.FAILED, result.status(), result.reason());
		assertNotNull(result.drift());
		assertFalse(result.drift().policyPassed());
		assertTrue(result.drift().findings().stream().anyMatch(f -> f.target().name().equals("EMAIL")),
				result.drift().findings().toString());
		assertEquals(0, userTables());
	}

	@Test
	void nonEmptyTargetIsRejectedAndLeftAlone() throws SQLException {
		execute("CREATE TABLE OTHER (ID INT)");
		final DiagnosticConfigurationException e = assertThrows(DiagnosticConfigurationException.class,
				() -> DdlRehearsal.run(catalog(NONE), catalog(ADD_COLUMN), DdlRehearsalOptions.of(dataSource)));
		assertTrue(e.getMessage().contains("OTHER"), e.getMessage());
		assertEquals(1, userTables());
	}

	@Test
	void missingSchemaIsCreatedAndDropped() throws SQLException {
		final DdlRehearsalResult result = DdlRehearsal.run(catalog("REH", NONE), catalog("REH", ADD_COLUMN),
				DdlRehearsalOptions.of(dataSource));
		assertEquals(Status.PASSED, result.status(), () -> result.reason() + " " + result.drift());
		assertEquals(List.of("REH"), result.createdSchemas());
		assertEquals(Cleanup.DROPPED, result.cleanup(), result.cleanupMessage());
		assertEquals(0, schemas("REH"));
		assertEquals(0, userTables());
	}

	@Test
	void keepObjectsLeavesTheSchemaForInspection() throws SQLException {
		final DdlRehearsalResult result = DdlRehearsal.run(catalog(NONE), catalog(ADD_COLUMN),
				DdlRehearsalOptions.of(dataSource).withKeepObjects(true));
		assertEquals(Cleanup.KEPT, result.cleanup());
		assertEquals(1, userTables());
	}

	@Test
	void setupFailureIsIndeterminate() throws SQLException {
		final Consumer<Table> badView = t -> t.getSchema().getViews()
				.add(new View("V_BAD").setStatement("SELECT * FROM NO_SUCH_TABLE"));
		final DdlRehearsalResult result = DdlRehearsal.run(catalog(badView), catalog(badView.andThen(ADD_COLUMN)),
				DdlRehearsalOptions.of(dataSource));
		assertEquals(Status.INDETERMINATE, result.status(), result.reason());
		assertTrue(result.policyPassed());
		assertTrue(result.statements().isEmpty());
		assertFalse(DdlRehearsal.run(catalog(badView), catalog(badView.andThen(ADD_COLUMN)),
				DdlRehearsalOptions.of(dataSource).withFailOnIndeterminate(true)).policyPassed());
		assertEquals(0, userTables());
	}

	@Test
	void anotherProductIsAConfigurationError() {
		final Catalog before = catalog(NONE);
		before.setProductName("PostgreSQL");
		final Catalog after = catalog(ADD_COLUMN);
		after.setProductName("PostgreSQL");
		assertThrows(DiagnosticConfigurationException.class,
				() -> DdlRehearsal.run(before, after, DdlRehearsalOptions.of(dataSource)));
	}
}
