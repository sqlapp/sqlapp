/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.javaschema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.command.diagnostics.DiagnoseDdlRiskCommand;
import dev.sqlapp.data.db.command.generator.GenerateDataConfigCommand;
import dev.sqlapp.data.db.command.generator.GenerateDataInsertCommand;
import dev.sqlapp.data.db.command.html.GenerateHtmlDocsCommand;
import dev.sqlapp.data.db.command.migration.schema.MigrationCommand;
import dev.sqlapp.data.db.command.migration.schema.MigrationPlanCommand;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.jdbc.client.DbColumn;
import dev.sqlapp.jdbc.client.DbForeignKey;
import dev.sqlapp.jdbc.client.DbGenerated;
import dev.sqlapp.jdbc.client.DbId;
import dev.sqlapp.jdbc.client.DbIndex;
import dev.sqlapp.jdbc.client.DbNullability;
import dev.sqlapp.jdbc.client.DbTable;
import dev.sqlapp.jdbc.client.ManagedScope;
import dev.sqlapp.jdbc.client.SchemaDeclarationException;
import dev.sqlapp.jdbc.client.SqlappJdbcClient;

class GenerateJavaSchemaCommandTest {
	@DbTable("EVENTS")
	@dev.sqlapp.jdbc.client.DbPartitioning(property = "createdAt", timeZone = "Asia/Tokyo", ahead = 3, retention = 12)
	public record PartitionedEvent(@DbId long id, @DbId @DbColumn(value = "EVENT_TIME", scale = 6) java.time.LocalDateTime createdAt) {}

	@DbTable("EVENTS")
	@dev.sqlapp.jdbc.client.DbPartitioning(property = "createdAt", timeZone = "UTC",
		subpartitionBy = @dev.sqlapp.jdbc.client.DbSubpartitioning(property = "tenantId", count = 8))
	public record SubpartitionedEvent(@DbId long id,
		@DbId @DbColumn(value = "EVENT_TIME", scale = 6) java.time.LocalDateTime createdAt,
		@DbId @DbColumn("TENANT_KEY") int tenantId) {}

	@Test
	void generatesReloadableHashSubpartitionPolicy() throws Exception {
		var command = command("subpartitions", SubpartitionedEvent.class);
		command.setDatabaseProduct("PostgreSQL");
		command.setDatabaseVersion("17");
		command.run();
		var file = directory.resolve("subpartitions/maintenance.yaml");
		var text = Files.readString(file);
		var policies = dev.sqlapp.data.db.command.maintenance.MaintenancePolicyFile.read(file.toFile()).partitions();
		assertEquals(command.getResult().partitionPolicies(), policies);
		assertEquals("TENANT_KEY", policies.getFirst().subpartitionBy().column());
		assertEquals(8, policies.getFirst().subpartitionBy().count());
		command.run();
		assertEquals(text, Files.readString(file));
	}

	@DbTable("EVENTS")
	@dev.sqlapp.jdbc.client.DbPartitioning(property = "day", timeZone = "UTC",
		subpartitionBy = @dev.sqlapp.jdbc.client.DbSubpartitioning(property = "tenantId", count = 8))
	public record TextSubpartitionedEvent(@DbId long id, @DbId java.time.LocalDate day,
		@DbId @DbColumn(value = "TenantKey", length = 36) String tenantId) {}

	@Test
	void generatedHashPolicyPlansMysqlKeySubpartitionsForMappedTextColumn() throws Exception {
		var command = command("text-subpartitions", TextSubpartitionedEvent.class);
		command.setDatabaseProduct("MySQL");
		command.setDatabaseVersion("8.0");
		command.run();
		var policies = dev.sqlapp.data.db.command.maintenance.MaintenancePolicyFile
				.read(directory.resolve("text-subpartitions/maintenance.yaml").toFile()).partitions();
		assertEquals(command.getResult().partitionPolicies(), policies);
		assertEquals("TenantKey", policies.getFirst().subpartitionBy().column());
		assertEquals(dev.sqlapp.data.db.maintenance.partition.SubpartitionPolicy.Type.HASH,
				policies.getFirst().subpartitionBy().type());
		var dialect = dev.sqlapp.data.db.dialect.DialectResolver.getInstance().getDialect("MySQL", 8, 0);
		var options = new dev.sqlapp.data.db.maintenance.partition.PartitionPlanOptions(dialect,
				new dev.sqlapp.data.db.maintenance.partition.PartitionEnvironment("MySQL", "8.0",
						dev.sqlapp.data.db.maintenance.partition.IdentifierLimit.characters(64)),
				java.time.Instant.parse("2026-06-15T00:00:00Z"), null, null,
				table -> dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport.EmptyTableCheck.ofEmpty());
		var result = dev.sqlapp.data.db.maintenance.partition.PartitionMaintenance.plan(
				(dev.sqlapp.data.schemas.Catalog) command.getResult().candidate(), policies, options).results().getFirst();
		assertEquals(dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult.Status.CHANGES,
				result.status(), () -> result.issues().toString());
		assertTrue(result.plan().initialization().sql().stream().anyMatch(operation ->
				operation.getSqlText().contains("SUBPARTITION BY KEY (`TenantKey`) SUBPARTITIONS 8")));
	}

	@Test
	void generatesReloadableMaintenanceAndRemovesObsoletePolicies() throws Exception {
		var command = command("partitions", PartitionedEvent.class);
		command.setDatabaseProduct("PostgreSQL");
		command.setDatabaseVersion("17");
		command.run();
		var file = directory.resolve("partitions/maintenance.yaml");
		var text = Files.readString(file);
		var policies = dev.sqlapp.data.db.command.maintenance.MaintenancePolicyFile.read(file.toFile()).partitions();
		assertEquals(command.getResult().partitionPolicies(), policies);
		assertEquals("EVENT_TIME", policies.getFirst().partitionBy());
		assertNull(policies.getFirst().expiry());
		command.run();
		assertEquals(text, Files.readString(file));
		var ordinary = command("partitions", Department.class);
		ordinary.setDatabaseProduct("PostgreSQL");
		ordinary.setDatabaseVersion("17");
		ordinary.run();
		assertFalse(Files.exists(file));
		command.run();
		var invalid = command("partitions", InvalidVirtualInput.class);
		assertThrows(SchemaDeclarationException.class, invalid::run);
		assertFalse(Files.exists(file));
	}

	@DbTable("VIRTUAL_EMP")
	@DbForeignKey(name = "FK_VIRTUAL_DEPT", properties = "deptId", references = Department.class, virtual = true)
	public record VirtualEmployee(@DbId int id, int deptId) {}

	@DbTable("VIRTUAL_EMP")
	@DbForeignKey(name = "FK_VIRTUAL_DEPT", properties = "deptId", references = Department.class)
	public record PhysicalEmployee(@DbId int id, int deptId) {}

	@DbTable("INVALID")
	public record InvalidVirtualInput(@DbId int id, String missingLength) {}

	@Test
	void switchingPhysicalAndVirtualKeysGeneratesOnlyTheRequiredDdl() throws Exception {
		final var physical = command("physical", Department.class, PhysicalEmployee.class);
		physical.setDatabaseProduct("HSQL Database Engine");
		physical.setDatabaseVersion("2.7");
		physical.run();
		final var virtual = command("logical", Department.class, VirtualEmployee.class);
		virtual.setBaselineFile(file("physical/candidate-schema.xml"));
		virtual.setManagedScopeFile(file("physical/managed-scope.yaml"));
		virtual.run();
		final String drop = Files.readString(directory.resolve("logical/schema-changes.sql")).toUpperCase();
		assertTrue(drop.contains("DROP CONSTRAINT"), drop);
		assertFalse(drop.contains("ADD CONSTRAINT"), drop);
		final var restored = command("restored", Department.class, PhysicalEmployee.class);
		restored.setBaselineFile(file("logical/candidate-schema.xml"));
		restored.setManagedScopeFile(file("logical/managed-scope.yaml"));
		restored.run();
		final String add = Files.readString(directory.resolve("restored/schema-changes.sql")).toUpperCase();
		assertTrue(add.contains("FOREIGN KEY"), add);
		assertFalse(add.contains("DROP CONSTRAINT"), add);
	}

	@Test
	void virtualRelationshipsGenerateIndexesAndReloadableDefinitions() throws Exception {
		final var command = command("virtual", Department.class, VirtualEmployee.class);
		command.setDatabaseProduct("HSQL Database Engine");
		command.setDatabaseVersion("2.7");
		command.run();
		final String sql = Files.readString(directory.resolve("virtual/schema-changes.sql"));
		assertFalse(sql.toUpperCase().contains("FOREIGN KEY"), sql);
		assertTrue(sql.toUpperCase().contains("CREATE INDEX"), sql);
		final Path relationships = directory.resolve("virtual/foreignkey/java-schema.txt");
		assertEquals("PUBLIC.VIRTUAL_EMP(DEPT_ID) -> PUBLIC.DEPT(ID)\n", Files.readString(relationships));
		final var candidate = (dev.sqlapp.data.schemas.Catalog) command.getResult().candidate();
		final var employee = candidate.getSchemas().get("PUBLIC").getTables().get("VIRTUAL_EMP");
		assertTrue(employee.getConstraints().getForeignKeyConstraints().get(0).isVirtual());
		employee.getConstraints().removeIf(c -> c instanceof dev.sqlapp.data.schemas.ForeignKeyConstraint);
		new dev.sqlapp.data.schemas.VirtualForeignKeyLoader().load(candidate, relationships.getParent().toFile());
		final var loaded = employee.getConstraints().getForeignKeyConstraints().get(0);
		assertEquals("DEPT_ID", loaded.getColumns().get(0).getName());
		assertEquals("ID", loaded.getRelatedColumns().get(0).getName());
		assertTrue(loaded.isVirtual());
		final var repeat = command("repeat", Department.class, VirtualEmployee.class);
		repeat.setBaselineFile(file("virtual/candidate-schema.xml"));
		repeat.setManagedScopeFile(file("virtual/managed-scope.yaml"));
		repeat.run();
		assertTrue(Files.readString(directory.resolve("repeat/schema-changes.sql")).isBlank());
		assertEquals(Files.readString(relationships), Files.readString(directory.resolve("repeat/foreignkey/java-schema.txt")));
		// Reusing an output directory must not leave obsolete virtual relationships.
		final var physical = first("virtual");
		physical.run();
		assertEquals("", Files.readString(relationships));
		command.run();
		final var invalid = command("virtual", InvalidVirtualInput.class);
		assertThrows(SchemaDeclarationException.class, invalid::run);
		assertFalse(Files.exists(relationships));
	}

	@DbTable("DEPT")
	public record Department(@DbId int id, @DbColumn(length = 30, nullable = DbNullability.NOT_NULL) String name) {
	}

	@DbTable("EMP")
	@DbIndex(name = "IX_EMP_NAME", properties = "name")
	@DbForeignKey(name = "FK_EMP_DEPT", properties = "deptId", references = Department.class, onDelete = CascadeRule.Cascade)
	public record Employee(@DbId @DbGenerated(identity = true) Long id,
			@DbColumn(length = 20, nullable = DbNullability.NOT_NULL) String name, Integer deptId,
			@DbColumn(length = 10) String oldCode) {
	}

	@DbTable("EMP")
	@DbIndex(name = "IX_EMP_NAME", properties = "fullName")
	@DbForeignKey(name = "FK_EMP_DEPT", properties = "deptId", references = Department.class, onDelete = CascadeRule.Cascade)
	public record Employee2(@DbId @DbGenerated(identity = true) Long id,
			@DbColumn(length = 20, nullable = DbNullability.NOT_NULL) String fullName, Integer deptId,
			@DbColumn(length = 50) String email) {
	}

	@DbTable("ACCT")
	public record Account(@DbId int id, @DbColumn(length = 10, scale = 2) java.math.BigDecimal balance) {
	}

	@DbTable("ACCT")
	@dev.sqlapp.jdbc.client.DbCheck(name = "CK_ACCT_BALANCE", expression = "BALANCE >= 0")
	public record CheckedAccount(@DbId int id, @DbColumn(length = 10, scale = 2) java.math.BigDecimal balance) {
	}

	@DbTable("ACCT")
	@dev.sqlapp.jdbc.client.DbCheck(name = "CK_ACCT_BALANCE", expression = "BALANCE > 0")
	public record ChangedAccount(@DbId int id, @DbColumn(length = 10, scale = 2) java.math.BigDecimal balance) {
	}

	@DbTable("LOG")
	public record PlainLog(@DbId int id, @DbColumn(scale = 6) java.time.LocalDateTime createdAt,
			@DbColumn(length = 20) String updatedBy) {
	}

	@DbTable("LOG")
	public record AuditedLog(@DbId int id,
			@dev.sqlapp.jdbc.client.DbCreatedAt(source = dev.sqlapp.jdbc.client.AuditSource.DATABASE)
			@DbColumn(scale = 6) java.time.LocalDateTime createdAt,
			@dev.sqlapp.jdbc.client.DbUpdatedBy @DbColumn(length = 20) String updatedBy) {
	}

	@TempDir
	private Path directory;

	private GenerateJavaSchemaCommand command(final String output, final Class<?>... types) {
		final GenerateJavaSchemaCommand command = new GenerateJavaSchemaCommand();
		command.setClassNames(java.util.Arrays.stream(types).map(Class::getName).toList());
		command.setOutputDirectory(directory.resolve(output).toFile());
		command.setNameCase("upper");
		command.setDefaultSchema("PUBLIC");
		return command;
	}

	private GenerateJavaSchemaCommand first(final String output) {
		final GenerateJavaSchemaCommand command = command(output, Department.class, Employee.class);
		command.setDatabaseProduct("HSQL Database Engine");
		command.setDatabaseVersion("2.7");
		return command;
	}

	private File file(final String name) {
		return directory.resolve(name).toFile();
	}

	private Path write(final String name, final String text) throws IOException {
		return Files.writeString(directory.resolve(name), text);
	}

	@Test
	void tableRenamesAreAnError() throws IOException {
		final GenerateJavaSchemaCommand command = command("v1", Department.class);
		command.setRenamesFile(write("renames.yaml", """
				formatVersion: 1
				tables:
				  - {schema: PUBLIC, from: DEPARTMENT, to: DEPT}
				""").toFile());
		final Exception e = org.junit.jupiter.api.Assertions.assertThrows(Exception.class, command::run);
		assertTrue(e.toString().contains("does not support table renames"), e.toString());
	}

	private GenerateJavaSchemaCommand second(final String output) throws IOException {
		final GenerateJavaSchemaCommand command = command(output, Department.class, Employee2.class);
		command.setBaselineFile(file("v1/" + GenerateJavaSchemaCommand.CANDIDATE_FILE));
		command.setManagedScopeFile(file("v1/" + GenerateJavaSchemaCommand.SCOPE_FILE));
		command.setRenamesFile(write("renames.yaml", """
				formatVersion: 1
				columns:
				  - table: {schema: PUBLIC, name: EMP}
				    from: NAME
				    to: FULL_NAME
				""").toFile());
		command.setDropsFile(write("drops.yaml", """
				formatVersion: 1
				drops:
				  - {kind: COLUMN, schema: PUBLIC, table: EMP, name: OLD_CODE}
				""").toFile());
		return command;
	}

	@Test
	void declarationsFlowThroughTheExistingTools() throws Exception {
		first("v1").run();
		second("v2").run();
		final Path sql = Files.createDirectory(directory.resolve("up"));
		Files.copy(directory.resolve("v1/schema-changes.sql"), sql.resolve("1_create.sql"));
		Files.copy(directory.resolve("v2/schema-changes.sql"), sql.resolve("2_change.sql"));
		final JDBCDataSource dataSource = new JDBCDataSource();
		dataSource.setUrl("jdbc:hsqldb:mem:java_schema_" + UUID.randomUUID());
		dataSource.setUser("SA");
		dataSource.setPassword("");
		final MigrationPlanCommand plan = new MigrationPlanCommand();
		plan.setDataSource(dataSource);
		plan.setCloseDataSource(false);
		plan.setSqlDirectory(sql.toFile());
		plan.run();
		assertEquals(2, plan.getPlan().pending().size());
		assertFalse(plan.getPlan().hasBlockers());
		final MigrationCommand migration = new MigrationCommand();
		migration.setDataSource(dataSource);
		migration.setCloseDataSource(false);
		migration.setSqlDirectory(sql.toFile());
		migration.run();

		// Generated fixtures are read back through the same classes.
		final File generator = file("generator");
		generator.mkdirs();
		final GenerateDataConfigCommand config = new GenerateDataConfigCommand();
		config.setDataSource(dataSource);
		config.setCloseDataSource(false);
		config.setIncludeSchemas("PUBLIC");
		config.setIncludeTables("DEPT", "EMP");
		config.setOutputDirectory(generator);
		config.run();
		final GenerateDataInsertCommand insert = new GenerateDataInsertCommand();
		insert.setDataSource(dataSource);
		insert.setCloseDataSource(false);
		insert.setIncludeSchemas("PUBLIC");
		insert.setIncludeTables("DEPT", "EMP");
		insert.setDirectory(generator);
		insert.setRandomSeed(1L);
		insert.run();
		final SqlappJdbcClient client = SqlappJdbcClient.builder(dataSource)
				.schema(dev.sqlapp.data.schemas.SchemaUtils.<dev.sqlapp.data.schemas.Catalog>readXml(
						file("v2/candidate-schema.xml")))
				.register(Department.class, Employee2.class).build();
		assertFalse(client.sql("SELECT * FROM EMP").query(Employee2.class).list().isEmpty());

		final DiagnoseDdlRiskCommand risk = new DiagnoseDdlRiskCommand();
		risk.setBeforeSchemaFile(file("v1/candidate-schema.xml"));
		risk.setAfterSchemaFile(file("v2/candidate-schema.xml"));
		risk.setRenameDetection("EXPLICIT");
		risk.setRenamesFile(file("renames.yaml"));
		risk.setFailOnSeverity("NONE");
		risk.run();
		assertFalse(risk.getResult().findings().isEmpty(), "The dropped column is a finding");

		final GenerateHtmlDocsCommand html = new GenerateHtmlDocsCommand();
		html.setTargetFile(file("v2/candidate-schema.xml"));
		html.setOutputDirectory(file("html"));
		html.run();
		try (var files = Files.walk(directory.resolve("html"))) {
			assertTrue(files.anyMatch(path -> {
				try {
					return path.toString().endsWith(".svg") && Files.readString(path).contains("FULL_NAME");
				} catch (final IOException e) {
					throw new java.io.UncheckedIOException(e);
				}
			}), "The ER diagram shows the declared column");
		}
	}

	@Test
	void sqlRenamesAddsAndDropsOnlyAsDeclared() throws Exception {
		first("v1").run();
		second("v2").run();
		final String sql = Files.readString(directory.resolve("v2/schema-changes.sql")).toUpperCase();
		assertTrue(sql.contains("RENAME"), sql);
		assertTrue(sql.contains("EMAIL"), sql);
		assertTrue(sql.contains("OLD_CODE"), sql);
		assertFalse(sql.contains("CREATE TABLE") || sql.contains("DROP TABLE"), sql);
		final String report = Files.readString(directory.resolve("v2/java-schema-report.json"));
		assertTrue(report.contains("\"class\" : \"" + Employee2.class.getName() + "\""), report);
		assertTrue(report.contains("\"fullName\" : \"FULL_NAME\""), report);
		assertTrue(report.contains("\"structuralFingerprint\" : \"sha256:"), report);
		assertTrue(report.contains("\"fingerprintVersion\" : 2"), report);
		// The reviewed state compiles to no change.
		final GenerateJavaSchemaCommand again = command("v3", Department.class, Employee2.class);
		again.setBaselineFile(file("v2/candidate-schema.xml"));
		again.setManagedScopeFile(file("v2/managed-scope.yaml"));
		again.run();
		assertEquals("", Files.readString(directory.resolve("v3/schema-changes.sql")));
		assertEquals(Files.readString(directory.resolve("v2/managed-scope.yaml")),
				Files.readString(directory.resolve("v3/managed-scope.yaml")));
	}

	@Test
	void auditRolesAreReportedButGenerateNoSql() throws Exception {
		for (final var entry : java.util.Map.of("plain", PlainLog.class, "audited", AuditedLog.class).entrySet()) {
			final GenerateJavaSchemaCommand command = command(entry.getKey(), entry.getValue());
			command.setDatabaseProduct("HSQL Database Engine");
			command.setDatabaseVersion("2.7");
			command.run();
		}
		assertEquals(Files.readString(directory.resolve("plain/schema-changes.sql")),
				Files.readString(directory.resolve("audited/schema-changes.sql")));
		final String report = Files.readString(directory.resolve("audited/java-schema-report.json"));
		assertTrue(report.contains("DATABASE_AUDIT_VALUE"), report);
		assertFalse(Files.readString(directory.resolve("plain/java-schema-report.json"))
				.contains("DATABASE_AUDIT_VALUE"));
	}

	@Test
	void outputIsDeterministic() throws Exception {
		first("a").run();
		first("b").run();
		for (final String name : List.of("candidate-schema.xml", "managed-scope.yaml", "schema-changes.sql",
				"java-schema-report.json")) {
			final String text = Files.readString(directory.resolve("a").resolve(name));
			assertEquals(text, Files.readString(directory.resolve("b").resolve(name)));
			assertFalse(text.isEmpty());
			assertFalse(text.contains("\r"));
		}
	}

	@Test
	void invalidConfigurationWritesNothing() throws Exception {
		final GenerateJavaSchemaCommand noDatabase = command("x", Department.class);
		assertTrue(assertThrows(CommandException.class, noDatabase::run).getMessage().contains("databaseProduct"));
		final GenerateJavaSchemaCommand unknown = first("x");
		unknown.setClassNames(List.of("com.example.Missing"));
		assertTrue(assertThrows(CommandException.class, unknown::run).getMessage().contains("com.example.Missing"));
		final GenerateJavaSchemaCommand missing = first("x");
		missing.setManagedScopeFile(file("none.yaml"));
		assertThrows(java.io.UncheckedIOException.class, missing::run);
		assertFalse(file("x").exists());
	}

	@Test
	void failedRunLeavesOnlyAFailureReport() throws Exception {
		accounts("v1", Account.class, null).run();
		accounts("v2", CheckedAccount.class, "v1").run();
		// The CHECK changes against an exported baseline: indeterminate, so the run fails.
		accounts("out", Account.class, null).run();
		final Path out = directory.resolve("out");
		final GenerateJavaSchemaCommand changed = accounts("out", ChangedAccount.class, "v2");
		final SchemaDeclarationException failure = assertThrows(SchemaDeclarationException.class, changed::run);
		assertTrue(failure.getErrors().get(0).contains("differs from the baseline"), failure::getMessage);
		assertNotNull(failure.getPartialCandidate());

		for (final String earlier : List.of(GenerateJavaSchemaCommand.CANDIDATE_FILE,
				GenerateJavaSchemaCommand.SCOPE_FILE, GenerateJavaSchemaCommand.SQL_FILE)) {
			assertFalse(Files.exists(out.resolve(earlier)), earlier);
		}
		final String report = Files.readString(out.resolve(GenerateJavaSchemaCommand.REPORT_FILE));
		assertTrue(report.contains("\"status\" : \"FAILED\""), report);
		assertTrue(report.contains("\"executablePlan\" : false"), report);
		assertTrue(report.contains("\"stage\" : \"COMPILE\""), report);
		assertTrue(report.contains("differs from the baseline"), report);
		assertTrue(report.contains("EXPRESSION_AS_WRITTEN"), "Notes found before the failure: " + report);
		assertTrue(report.contains("\"product\" : \"HSQL\""), report);
		final String partial = Files.readString(out.resolve(GenerateJavaSchemaCommand.PARTIAL_CANDIDATE_FILE));
		assertTrue(partial.contains("ACCT"), partial);
		assertTrue(report.contains("\"" + GenerateJavaSchemaCommand.PARTIAL_CANDIDATE_FILE + "\" : \"sha256:"), report);

		// A failed report is no provenance, and a later success clears the partial candidate.
		final GenerateJavaSchemaCommand fromFailure = accounts("y", ChangedAccount.class, "v2");
		fromFailure.setBaselineReportFile(out.resolve(GenerateJavaSchemaCommand.REPORT_FILE).toFile());
		assertTrue(assertThrows(CommandException.class, fromFailure::run).getMessage().contains("status FAILED"));
		accounts("out", CheckedAccount.class, "v1").run();
		assertFalse(Files.exists(out.resolve(GenerateJavaSchemaCommand.PARTIAL_CANDIDATE_FILE)));
		assertTrue(Files.readString(out.resolve(GenerateJavaSchemaCommand.REPORT_FILE))
				.contains("\"status\" : \"SUCCEEDED\""));
	}

	@Test
	void unresolvedReferenceWritesAFailureReport() throws Exception {
		final GenerateJavaSchemaCommand incomplete = first("x");
		incomplete.setClassNames(List.of(Employee.class.getName()));
		assertThrows(SchemaDeclarationException.class, incomplete::run);
		final String report = Files.readString(directory.resolve("x/" + GenerateJavaSchemaCommand.REPORT_FILE));
		assertTrue(report.contains("\"status\" : \"FAILED\""), report);
	}

	@Test
	void outputNeverReplacesAnInput() throws Exception {
		first("v1").run();
		final GenerateJavaSchemaCommand command = first("v1");
		command.setManagedScopeFile(file("v1/managed-scope.yaml"));
		assertTrue(assertThrows(CommandException.class, command::run).getMessage().contains("would replace an input"));
	}

	@Test
	void yamlFilesAreStrict() throws Exception {
		final ManagedScope scope = new ManagedScope(List.of(new ManagedScope.ManagedTable(null, "null", "yes",
				List.of("1", "a: b", "日本"), List.of(), List.of("true"))));
		assertEquals(scope, JavaSchemaFiles.readScope(write("scope.yaml", JavaSchemaFiles.toYaml(scope)).toFile()));
		final File drops = write("bad.yaml", """
				formatVersion: 1
				drops:
				  - {kind: TABLE, table: A, name: B}
				  - {kind: COLUMN, table: A, column: B}
				""").toFile();
		final String message = assertThrows(CommandException.class, () -> JavaSchemaFiles.readDrops(drops))
				.getMessage();
		assertTrue(message.contains("drops[0]") && message.contains("drops[1].column: unknown key"), message);
	}

	private GenerateJavaSchemaCommand accounts(final String output, final Class<?> type, final String baseline) {
		final GenerateJavaSchemaCommand command = command(output, type);
		command.setDatabaseProduct("HSQL Database Engine");
		command.setDatabaseVersion("2.7");
		if (baseline != null) {
			command.setBaselineFile(file(baseline + "/" + GenerateJavaSchemaCommand.CANDIDATE_FILE));
			command.setManagedScopeFile(file(baseline + "/" + GenerateJavaSchemaCommand.SCOPE_FILE));
		}
		return command;
	}

	@Test
	void checkDeclarationsReachTheSqlAndTheReport() throws Exception {
		accounts("v1", Account.class, null).run();
		accounts("v2", CheckedAccount.class, "v1").run();
		final String added = Files.readString(directory.resolve("v2/schema-changes.sql")).toUpperCase();
		assertTrue(added.contains("CK_ACCT_BALANCE") && added.contains("CHECK") && added.contains("BALANCE >= 0"),
				added);
		assertFalse(added.contains("CREATE TABLE"), added);
		final String report = Files.readString(directory.resolve("v2/java-schema-report.json"));
		assertTrue(report.contains("EXPRESSION_AS_WRITTEN"), report);
		assertTrue(Files.readString(directory.resolve("v2/managed-scope.yaml")).contains("CK_ACCT_BALANCE"));

		// The reviewed candidate as the baseline gives no change.
		accounts("v3", CheckedAccount.class, "v2").run();
		assertEquals("", Files.readString(directory.resolve("v3/schema-changes.sql")));

		// Text that the database may have rewritten is not turned into change SQL.
		final Path rewritten = directory.resolve("v2/" + GenerateJavaSchemaCommand.CANDIDATE_FILE);
		final String xml = Files.readString(rewritten);
		assertTrue(xml.contains("BALANCE &gt;= 0") || xml.contains("BALANCE >= 0"), xml);
		Files.writeString(directory.resolve("rewritten.xml"),
				xml.replace("BALANCE &gt;= 0", "(&quot;BALANCE&quot;&gt;=(0))").replace("BALANCE >= 0",
						"(&quot;BALANCE&quot;>=(0))"));
		final GenerateJavaSchemaCommand conflict = accounts("v4", CheckedAccount.class, "v2");
		conflict.setBaselineFile(file("rewritten.xml"));
		final SchemaDeclarationException e = assertThrows(SchemaDeclarationException.class, conflict::run);
		assertTrue(e.getMessage().contains("differs from the baseline"), e.getMessage());
		assertFalse(file("v4/" + GenerateJavaSchemaCommand.SQL_FILE).exists(), "No plan is published");
	}

	@Test
	void baselineReportAllowsIntendedExpressionChanges() throws Exception {
		accounts("v1", Account.class, null).run();
		accounts("v2", CheckedAccount.class, "v1").run();

		final GenerateJavaSchemaCommand exported = accounts("x", ChangedAccount.class, "v2");
		assertTrue(assertThrows(SchemaDeclarationException.class, exported::run).getMessage()
				.contains("baselineReportFile"));

		final GenerateJavaSchemaCommand changed = accounts("v3", ChangedAccount.class, "v2");
		changed.setBaselineReportFile(file("v2/" + GenerateJavaSchemaCommand.REPORT_FILE));
		changed.run();
		final String sql = Files.readString(directory.resolve("v3/schema-changes.sql")).toUpperCase();
		assertTrue(sql.contains("DROP CONSTRAINT") && sql.contains("CK_ACCT_BALANCE") && sql.contains("BALANCE > 0"),
				sql);
		final String report = Files.readString(directory.resolve("v3/java-schema-report.json"));
		assertTrue(report.contains("\"baselineProvenance\" : \"DECLARATION_CANDIDATE\""), report);
		assertTrue(report.contains("EXPRESSION_REPLACED"), report);
		assertTrue(report.contains("\"baselineReportSha256\" : \"sha256:"), report);
		assertTrue(Files.readString(directory.resolve("v2/java-schema-report.json"))
				.contains("\"baselineProvenance\" : \"EXPORTED_OR_UNKNOWN\""));
		assertTrue(Files.readString(directory.resolve("v1/java-schema-report.json"))
				.contains("\"baselineProvenance\" : \"NONE\""));

		// A checkout with CRLF line ends is the same candidate.
		final Path crlf = directory.resolve("crlf-candidate.xml");
		Files.writeString(crlf, Files.readString(directory.resolve("v2/" + GenerateJavaSchemaCommand.CANDIDATE_FILE))
				.replace("\n", "\r\n"));
		final GenerateJavaSchemaCommand checkedOut = accounts("v3b", ChangedAccount.class, "v2");
		checkedOut.setBaselineFile(crlf.toFile());
		checkedOut.setBaselineReportFile(file("v2/" + GenerateJavaSchemaCommand.REPORT_FILE));
		checkedOut.run();
		assertEquals(Files.readString(directory.resolve("v3/schema-changes.sql")),
				Files.readString(directory.resolve("v3b/schema-changes.sql")));
	}

	@Test
	void baselineReportMustDescribeTheBaseline() throws Exception {
		accounts("v1", Account.class, null).run();
		accounts("v2", CheckedAccount.class, "v1").run();
		final GenerateJavaSchemaCommand other = accounts("x", ChangedAccount.class, "v2");
		other.setBaselineReportFile(file("v1/" + GenerateJavaSchemaCommand.REPORT_FILE));
		assertTrue(assertThrows(CommandException.class, other::run).getMessage().contains("is not the"));
		final GenerateJavaSchemaCommand wrongType = accounts("x", ChangedAccount.class, "v2");
		wrongType.setBaselineReportFile(write("other.json", "{\"artifactType\": \"other\"}").toFile());
		assertTrue(assertThrows(CommandException.class, wrongType::run).getMessage().contains("is not a"));
		final GenerateJavaSchemaCommand newer = accounts("x", ChangedAccount.class, "v2");
		newer.setBaselineReportFile(write("newer.json",
				"{\"artifactType\": \"" + GenerateJavaSchemaCommand.ARTIFACT_TYPE + "\", \"formatVersion\": 3}")
				.toFile());
		assertTrue(assertThrows(CommandException.class, newer::run).getMessage().contains("formatVersion"));
		final GenerateJavaSchemaCommand noBaseline = accounts("x", ChangedAccount.class, null);
		noBaseline.setBaselineReportFile(file("v2/" + GenerateJavaSchemaCommand.REPORT_FILE));
		assertTrue(
				assertThrows(CommandException.class, noBaseline::run).getMessage().contains("needs the baselineFile"));
		assertFalse(file("x").exists());
	}

	@DbTable("ORDERS")
	@dev.sqlapp.jdbc.client.DbSequence(name = "ORDER_NO_SEQ", start = 1000, startSpecified = true)
	public record Order(@DbId int id, @DbColumn(defaultValue = "NEXT VALUE FOR ORDER_NO_SEQ") Long no) {
	}

	@DbTable("ORDERS")
	@dev.sqlapp.jdbc.client.DbSequence(name = "ORDER_NO_SEQ", start = 1000, startSpecified = true)
	public record OrderWithoutNo(@DbId int id) {
	}

	@DbTable("ORDERS")
	public record OrderWithoutSequence(@DbId int id) {
	}

	@Test
	void sequencesAreCreatedManagedAndDroppedInTwoSteps() throws Exception {
		accounts("v1", Order.class, null).run();
		final List<String> created = Files.readAllLines(directory.resolve("v1/schema-changes.sql"));
		final String sql = String.join("\n", created).toUpperCase();
		assertTrue(sql.indexOf("CREATE SEQUENCE") >= 0 && sql.indexOf("CREATE SEQUENCE") < sql.indexOf("CREATE TABLE"),
				sql);
		assertTrue(sql.contains("START WITH 1000"), sql);
		final String scope = Files.readString(directory.resolve("v1/managed-scope.yaml"));
		assertTrue(scope.startsWith("---\nformatVersion: 2") || scope.startsWith("formatVersion: 2"), scope);
		assertTrue(scope.contains("sequences:") && scope.contains("ORDER_NO_SEQ"), scope);

		// The column goes first; the sequence, with completeScope, in the next run.
		final GenerateJavaSchemaCommand column = accounts("v2", OrderWithoutNo.class, "v1");
		column.setCompleteScope(true);
		column.run();
		assertTrue(Files.readString(directory.resolve("v2/schema-changes.sql")).toUpperCase().contains("DROP COLUMN"));
		final GenerateJavaSchemaCommand sequence = accounts("v3", OrderWithoutSequence.class, "v2");
		sequence.setCompleteScope(true);
		sequence.run();
		final String dropped = Files.readString(directory.resolve("v3/schema-changes.sql")).toUpperCase();
		assertTrue(dropped.contains("DROP SEQUENCE") && dropped.contains("ORDER_NO_SEQ"), dropped);
		assertFalse(Files.readString(directory.resolve("v3/managed-scope.yaml")).contains("ORDER_NO_SEQ"));

		// Both at once could drop the sequence before the column that uses it.
		final GenerateJavaSchemaCommand both = accounts("v4", OrderWithoutSequence.class, "v1");
		both.setCompleteScope(true);
		assertTrue(assertThrows(SchemaDeclarationException.class, both::run).getMessage()
				.contains("in the same run that stops"));
	}

	@Test
	void formatVersionOneFilesStayReadable() throws Exception {
		final ManagedScope old = JavaSchemaFiles.readScope(write("v1-scope.yaml", """
				formatVersion: 1
				tables:
				  - {schema: PUBLIC, name: EMP, columns: [ID], constraints: [], indexes: []}
				""").toFile());
		assertEquals(1, old.tables().size());
		assertTrue(old.sequences().isEmpty());
		final ManagedScope scope = new ManagedScope(old.tables(),
				List.of(new ManagedScope.ManagedSequence(null, "PUBLIC", "EMP_NO_SEQ")));
		assertEquals(scope, JavaSchemaFiles.readScope(write("v2-scope.yaml", JavaSchemaFiles.toYaml(scope)).toFile()));
		for (final String text : List.of("""
				formatVersion: 1
				tables: []
				sequences: [{name: S}]
				""", """
				formatVersion: 3
				tables: []
				""", """
				formatVersion: 2
				tables: []
				""")) {
			assertThrows(CommandException.class, () -> JavaSchemaFiles.readScope(write("bad-scope.yaml", text).toFile()),
					text);
		}

		assertEquals(List.of(dev.sqlapp.jdbc.client.SchemaDrop.column("EMP", "STATUS")),
				JavaSchemaFiles.readDrops(write("v1-drops.yaml", """
						formatVersion: 1
						drops:
						  - {kind: COLUMN, table: EMP, name: STATUS}
						""").toFile()));
		assertEquals(List.of(dev.sqlapp.jdbc.client.SchemaDrop.sequence("EMP_NO_SEQ").inSchema("PUBLIC"),
				dev.sqlapp.jdbc.client.SchemaDrop.table("OLD")), JavaSchemaFiles.readDrops(write("v2-drops.yaml", """
						formatVersion: 2
						drops:
						  - {kind: SEQUENCE, schema: PUBLIC, name: EMP_NO_SEQ}
						  - {kind: TABLE, table: OLD}
						""").toFile()));
		final String message = assertThrows(CommandException.class,
				() -> JavaSchemaFiles.readDrops(write("bad-drops.yaml", """
						formatVersion: 1
						drops:
						  - {kind: SEQUENCE, name: S}
						""").toFile())).getMessage();
		assertTrue(message.contains("drops[0]: kind SEQUENCE needs formatVersion: 2"), message);
		final String withTable = assertThrows(CommandException.class,
				() -> JavaSchemaFiles.readDrops(write("bad-drops.yaml", """
						formatVersion: 2
						drops:
						  - {kind: SEQUENCE, table: T, name: S}
						  - {kind: SEQUENCE}
						""").toFile())).getMessage();
		assertTrue(withTable.contains("drops[0]: a SEQUENCE drop has a name and no table")
				&& withTable.contains("drops[1]: a SEQUENCE drop has a name and no table"), withTable);
	}
}
