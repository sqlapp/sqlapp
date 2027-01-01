/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.cockroach;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.health.DatabaseHealthCheck;
import dev.sqlapp.data.db.health.HealthCheckOptions;
import dev.sqlapp.data.db.health.HealthCheckRules;
import dev.sqlapp.data.db.indexusage.IndexInfo;
import dev.sqlapp.data.db.indexusage.IndexUsageAnalysis;
import dev.sqlapp.data.db.indexusage.IndexUsageOptions;
import dev.sqlapp.data.db.slowquery.SlowQueryReadOptions;
import dev.sqlapp.data.db.slowquery.SlowQuerySource;
import dev.sqlapp.data.db.slowquery.StatementTextMode;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.db.sql.TableRenameSql;
import dev.sqlapp.data.schemas.*;
import dev.sqlapp.data.schemas.migration.MigrationSnapshotDefinition;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotResolver;

/**
 * Verifies CockroachDB extended dialect features on disposable single-node
 * containers: table rename, SQL ops, SCD2 snapshot, security/settings,
 * procedures, triggers, partition definitions, health check, index usage, and
 * slow query reporting.
 */
class CockroachExtendedFeaturesDockerTest {

	private static final GenericContainer<?> DB = new GenericContainer<>(
			DockerImageName.parse(System.getProperty("sqlapp.test.cockroach.image", "cockroachdb/cockroach:v25.4.24")))
			.withCreateContainerCmdModifier(cmd -> cmd.withEntrypoint("/cockroach/cockroach")).withExposedPorts(26257)
			.withCommand("start-single-node", "--insecure", "--listen-addr=0.0.0.0:26257",
					"--locality=region=sqlapp-region,zone=sqlapp-zone", "--store=type=mem,size=0.25", "--cache=64MiB",
					"--max-sql-memory=512MiB")
			.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(2)));

	@BeforeAll
	static void start() {
		DB.start();
	}

	@AfterAll
	static void stop() {
		DB.stop();
	}

	private static Connection connect() throws SQLException {
		return DriverManager.getConnection("jdbc:postgresql://" + DB.getHost() + ":" + DB.getMappedPort(26257)
				+ "/defaultdb?sslmode=disable&connectTimeout=5&socketTimeout=120", "root", "");
	}

	private static String schemaName() {
		return "crdb_ext_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
	}

	private static void exec(final Statement st, final List<SqlOperation> ops) throws SQLException {
		for (final SqlOperation op : ops) {
			st.execute(op.getSqlText());
		}
	}

	@Test
	void renamesTableAndExecutesLockAndAnalyze() throws Exception {
		final String schema = schemaName();
		try (Connection c = connect(); Statement st = c.createStatement()) {
			st.execute("CREATE SCHEMA " + schema);
			try {
				final Dialect dialect = DialectResolver.getInstance().getDialect(c);
				st.execute("CREATE TABLE " + schema + ".old_orders (id INT PRIMARY KEY, code TEXT)");
				st.execute("INSERT INTO " + schema + ".old_orders VALUES (1, 'A'), (2, 'B')");

				final var registry = dialect.createSqlFactoryRegistry();
				registry.getOptions().setDecorateSchemaName(true);
				final Table tRef = new Table("old_orders").setSchemaName(schema);
				try (var rs = st.executeQuery(registry.createSqlRequired(tRef, SqlType.LOCK).getFirst().getSqlText())) {
					assertTrue(rs.next());
				}
				st.execute("ANALYZE " + schema + ".old_orders");

				final Schema before = new Schema(schema);
				before.setDialect(dialect);
				final Table tBefore = new Table("old_orders");
				tBefore.getColumns().add(new Column("id").setDataType(DataType.INT));
				before.getTables().add(tBefore);
				final Schema after = new Schema(schema);
				after.setDialect(dialect);
				final Table tAfter = new Table("new_orders");
				tAfter.getColumns().add(new Column("id").setDataType(DataType.INT));
				after.getTables().add(tAfter);

				final TableRenames renames = TableRenames.apply(before, after,
						new DefaultSchemaEqualsHandler().setRenameDetection(RenameDetection.EXPLICIT)
								.setTableRenameDeclarations(TableRenameDeclarations.of(List.of(
										new TableRenameDeclaration(null, schema, "old_orders", "new_orders", null)))));
				exec(st, TableRenameSql.create(registry, renames));

				try (var rs = st.executeQuery("SELECT COUNT(*) FROM " + schema + ".new_orders")) {
					assertTrue(rs.next());
					assertEquals(2, rs.getInt(1));
				}
			} finally {
				st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
			}
		}
	}

	@Test
	void executesScd2SnapshotLifecycle() throws Exception {
		final String schema = schemaName();
		try (Connection c = connect(); Statement st = c.createStatement()) {
			st.execute("CREATE SCHEMA " + schema);
			try {
				st.execute("CREATE TABLE " + schema
						+ ".dim_customer (id INT NOT NULL, name TEXT, valid_from TIMESTAMPTZ NOT NULL, "
						+ "valid_to TIMESTAMPTZ, is_current BOOLEAN NOT NULL, PRIMARY KEY (id, valid_from))");
				final Dialect dialect = DialectResolver.getInstance().getDialect(c);
				final var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
				reader.setSchemaName(schema);
				reader.setObjectName("dim_customer");
				final Table table = reader.getAllFull(c).getFirst();

				final var def = new MigrationSnapshotDefinition("snap-customer", schema + ".dim_customer",
						List.of("id"), List.of("name"), "valid_from", "valid_to", "is_current", true);
				final var executor = SetBasedMigrationSnapshotResolver.resolve(c);
				assertFalse(executor.supportsCallerTransactionAtomicity());

				final Instant t1 = Instant.parse("2026-01-01T00:00:00Z");
				final var r1 = executor.execute(c, table, def, t1,
						List.of(Map.of("id", 1, "name", "Alice"), Map.of("id", 2, "name", "Bob")), 10);
				assertEquals(0, r1.expiredRows());
				assertEquals(2, r1.insertedRows());
				assertEquals(0, r1.unchangedRows());

				final Instant t2 = Instant.parse("2026-02-01T00:00:00Z");
				final var r2 = executor.execute(c, table, def, t2,
						List.of(Map.of("id", 1, "name", "Alice"), Map.of("id", 2, "name", "Bobby")), 10);
				assertEquals(1, r2.expiredRows());
				assertEquals(1, r2.insertedRows());
				assertEquals(1, r2.unchangedRows());
			} finally {
				st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
			}
		}
	}

	@Test
	void readsAndGeneratesSecurityPrivilegesAndSettings() throws Exception {
		final String schema = schemaName();
		final String roleName = "r_" + schema;
		final String userName = "u_" + schema;
		try (Connection c = connect(); Statement st = c.createStatement()) {
			st.execute("CREATE SCHEMA " + schema);
			try {
				final Dialect dialect = DialectResolver.getInstance().getDialect(c);
				final var registry = dialect.createSqlFactoryRegistry();
				registry.getOptions().setDecorateSchemaName(true);

				st.execute("CREATE TABLE " + schema + ".items (id INT PRIMARY KEY, v INT)");
				st.execute("CREATE FUNCTION " + schema + ".fn_inc(x INT) RETURNS INT LANGUAGE SQL AS $$ SELECT x + 1; $$");
				st.execute("CREATE PROCEDURE " + schema + ".pr_noop(x INT) LANGUAGE SQL AS $$ SELECT x; $$");

				final Role role = new Role(roleName);
				exec(st, registry.createSqlRequired(role, SqlType.CREATE));
				final User user = new User(userName);
				exec(st, registry.createSqlRequired(user, SqlType.CREATE));

				final RoleMember member = new RoleMember();
				member.setMemberRoleName(roleName);
				member.setGranteeName(userName);
				member.setAdmin(true);
				exec(st, registry.createSqlRequired(member, SqlType.GRANT));

				final ObjectPrivilege objPriv = new ObjectPrivilege();
				objPriv.setSchemaName(schema);
				objPriv.setObjectName("items");
				objPriv.setGranteeName(roleName);
				objPriv.setPrivilege("SELECT");
				objPriv.setGrantable(true);
				exec(st, registry.createSqlRequired(objPriv, SqlType.GRANT));

				final RoutinePrivilege fnPriv = new RoutinePrivilege();
				fnPriv.setSchemaName(schema);
				fnPriv.setObjectName("fn_inc");
				fnPriv.setSpecificName("fn_inc(int8)");
				fnPriv.setGranteeName(roleName);
				fnPriv.setPrivilege("EXECUTE");
				fnPriv.getSpecifics().put("ROUTINE_KIND", "FUNCTION");
				exec(st, registry.createSqlRequired(fnPriv, SqlType.GRANT));

				final RoutinePrivilege prPriv = new RoutinePrivilege();
				prPriv.setSchemaName(schema);
				prPriv.setObjectName("pr_noop");
				prPriv.setSpecificName("pr_noop(int8)");
				prPriv.setGranteeName(roleName);
				prPriv.setPrivilege("EXECUTE");
				prPriv.getSpecifics().put("ROUTINE_KIND", "PROCEDURE");
				exec(st, registry.createSqlRequired(prPriv, SqlType.GRANT));

				final var catReader = dialect.getCatalogReader();
				assertTrue(catReader.getSettingReader().getAll(c).size() > 50);

				final var roleReader = catReader.getRoleReader();
				roleReader.setObjectName(roleName);
				assertEquals(1, roleReader.getAll(c).size());

				final var userReader = catReader.getUserReader();
				userReader.setObjectName(userName);
				assertEquals(1, userReader.getAll(c).size());

				final var memberReader = catReader.getRoleMemberReader();
				final var members = memberReader.getAll(c);
				assertTrue(members.stream().anyMatch(m -> roleName.equals(m.getMemberRoleName())
						&& userName.equals(m.getGranteeName()) && m.isAdmin()));

				final var objPrivReader = catReader.getObjectPrivilegeReader();
				objPrivReader.setSchemaName(schema);
				final var readObjPrivs = objPrivReader.getAll(c);
				assertTrue(readObjPrivs.stream().anyMatch(p -> "items".equals(p.getObjectName())
						&& roleName.equals(p.getGranteeName()) && "SELECT".equals(p.getPrivilege()) && p.isGrantable()));

				final var routinePrivReader = catReader.getRoutinePrivilegeReader();
				final var readRoutinePrivs = routinePrivReader.getAll(c).stream()
						.filter(p -> schema.equals(p.getSchemaName())).toList();
				assertTrue(readRoutinePrivs.stream()
						.anyMatch(p -> "fn_inc".equals(p.getObjectName()) && roleName.equals(p.getGranteeName())
								&& "FUNCTION".equals(p.getSpecifics().get("ROUTINE_KIND"))));
				assertTrue(readRoutinePrivs.stream()
						.anyMatch(p -> "pr_noop".equals(p.getObjectName()) && roleName.equals(p.getGranteeName())
								&& "PROCEDURE".equals(p.getSpecifics().get("ROUTINE_KIND"))));

				exec(st, registry.createSqlRequired(fnPriv, SqlType.REVOKE));
				exec(st, registry.createSqlRequired(prPriv, SqlType.REVOKE));
				exec(st, registry.createSqlRequired(objPriv, SqlType.REVOKE));
				exec(st, registry.createSqlRequired(member, SqlType.REVOKE));
				exec(st, registry.createSqlRequired(user, SqlType.DROP));
				exec(st, registry.createSqlRequired(role, SqlType.DROP));
			} finally {
				st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
				st.execute("DROP USER IF EXISTS " + userName);
				st.execute("DROP ROLE IF EXISTS " + roleName);
			}
		}
	}

	@Test
	void roundTripsProceduresTriggersAndPartitions() throws Exception {
		final String schema = schemaName();
		try (Connection c = connect(); Statement st = c.createStatement()) {
			st.execute("CREATE SCHEMA " + schema);
			try {
				final Dialect dialect = DialectResolver.getInstance().getDialect(c);
				final var registry = dialect.createSqlFactoryRegistry();
				registry.getOptions().setDecorateSchemaName(true);

				st.execute("CREATE TABLE " + schema + ".audit_log (msg TEXT)");
				st.execute("CREATE TABLE " + schema + ".orders (id INT PRIMARY KEY, amount INT)");
				st.execute("CREATE PROCEDURE " + schema + ".record_order(v INT) LANGUAGE SQL AS $$ INSERT INTO "
						+ schema + ".audit_log VALUES ('p:' || v::TEXT); $$");
				st.execute("CREATE FUNCTION " + schema
						+ ".trg_fn() RETURNS TRIGGER LANGUAGE PLpgSQL AS $$ BEGIN INSERT INTO " + schema
						+ ".audit_log VALUES ('t'); RETURN NEW; END; $$");
				st.execute("CREATE TRIGGER trg_orders AFTER INSERT ON " + schema
						+ ".orders FOR EACH ROW EXECUTE FUNCTION " + schema + ".trg_fn()");
				st.execute("CREATE TABLE " + schema
						+ ".part_events (region TEXT NOT NULL, id INT NOT NULL, PRIMARY KEY (region, id)) "
						+ "PARTITION BY LIST (region) (PARTITION p_east VALUES IN ('east'), PARTITION p_default VALUES IN (DEFAULT))");

				final var schemaReader = dialect.getCatalogReader().getSchemaReader();
				schemaReader.setSchemaName(schema);
				final Schema readSchema = schemaReader.getAllFull(c).getFirst();

				// Procedure
				final Function proc = readSchema.getFunctions().stream()
						.filter(f -> "record_order".equals(f.getName())).findFirst().orElseThrow();
				assertEquals("PROCEDURE", proc.getSpecifics().get("ROUTINE_KIND"));
				assertTrue(String.join("\n", proc.getDefinition()).toUpperCase().contains("CREATE PROCEDURE"));
				exec(st, registry.createSqlRequired(proc, SqlType.DROP));
				exec(st, registry.createSqlRequired(proc, SqlType.CREATE));
				st.execute("CALL " + schema + ".record_order(42)");

				// Trigger: CockroachDB 25.4+ populates pg_catalog.pg_trigger; 24.3 leaves it empty.
				boolean hasTriggerCatalog = true;
				try (var rs = st.executeQuery("SELECT version()")) {
					if (rs.next() && rs.getString(1).contains("v24.")) {
						hasTriggerCatalog = false;
					}
				}
				if (hasTriggerCatalog) {
					final Trigger trigger = readSchema.getTriggers().get("trg_orders");
					assertNotNull(trigger);
					assertEquals("AFTER", trigger.getActionTiming());
					assertEquals("ROW", trigger.getActionOrientation());
					assertTrue(trigger.getEventManipulation().contains("INSERT"));
					exec(st, registry.createSqlRequired(trigger, SqlType.DROP));
					exec(st, registry.createSqlRequired(trigger, SqlType.CREATE));
					st.execute("INSERT INTO " + schema + ".orders VALUES (1, 100)");
					try (var rs = st.executeQuery("SELECT COUNT(*) FROM " + schema + ".audit_log WHERE msg = 't'")) {
						assertTrue(rs.next());
						assertEquals(1, rs.getInt(1));
					}
				} else {
					assertTrue(readSchema.getTriggers().isEmpty());
				}

				// Partition definition (recreate from modeled Partitioning without saved definition)
				final Table partTable = readSchema.getTables().get("part_events");
				assertNotNull(partTable.getPartitioning());
				assertEquals(PartitioningType.List, partTable.getPartitioning().getPartitioningType());
				assertEquals(2, partTable.getPartitioning().getPartitions().size());
				final Table modeled = partTable.clone();
				modeled.setDefinition((List<String>) null);
				modeled.setName("part_events_copy");
				modeled.getConstraints().getPrimaryKeyConstraint().setName("part_events_copy_pkey");
				exec(st, registry.createSqlRequired(modeled, SqlType.CREATE));
				st.execute("INSERT INTO " + schema + ".part_events_copy VALUES ('east', 1), ('other', 2)");
			} finally {
				st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
			}
		}
	}

	@Test
	void readsOverloadedProceduresWithIdenticalBodies() throws Exception {
		final String schema = schemaName();
		try (Connection c = connect(); Statement st = c.createStatement()) {
			st.execute("CREATE SCHEMA " + schema);
			try {
				st.execute("CREATE PROCEDURE " + schema + ".p_same(x INT) LANGUAGE SQL AS $$ SELECT 1; $$");
				st.execute("CREATE PROCEDURE " + schema + ".p_same(x TEXT) LANGUAGE SQL AS $$ SELECT 1; $$");
				final var dialect = DialectResolver.getInstance().getDialect(c);
				final var reader = dialect.getCatalogReader().getSchemaReader().getFunctionReader();
				reader.setSchemaName(schema);
				final var procedures = reader.getAll(c);
				assertEquals(2, procedures.size());
				final var registry = dialect.createSqlFactoryRegistry();
				registry.getOptions().setDecorateSchemaName(true);
				for (final var procedure : procedures) {
					exec(st, registry.createSqlRequired(procedure, SqlType.DROP));
				}
				for (final var procedure : procedures) {
					exec(st, registry.createSqlRequired(procedure, SqlType.CREATE));
				}
				assertEquals(2, reader.getAll(c).size());
				st.execute("CALL " + schema + ".p_same(1::INT)");
				st.execute("CALL " + schema + ".p_same('one'::TEXT)");
			} finally {
				st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
			}
		}
	}

	@Test
	void preservesIndexKeyOrderAndStoredColumns() throws Exception {
		final String schema = schemaName();
		try (Connection c = connect(); Statement st = c.createStatement()) {
			st.execute("CREATE SCHEMA " + schema);
			try {
				st.execute("CREATE TABLE " + schema + ".indexed (a INT PRIMARY KEY, b INT, c INT, d INT)");
				st.execute("CREATE INDEX idx_cb ON " + schema + ".indexed (c DESC, b) STORING (d)");
				st.execute("CREATE INDEX idx_bc ON " + schema + ".indexed (b, c)");
				final var read = DialectResolver.getInstance().getDialect(c).createIndexUsageReader().read(c, 30);
				final var cb = read.indexes().stream()
						.filter(i -> schema.equals(i.target().schema()) && "idx_cb".equals(i.target().name()))
						.findFirst().orElseThrow();
				assertEquals(List.of(new IndexInfo.Key("c", "c DESC"), new IndexInfo.Key("b", "b")), cb.keys());
				assertEquals(List.of("d"), cb.included());
				final var bc = read.indexes().stream()
						.filter(i -> schema.equals(i.target().schema()) && "idx_bc".equals(i.target().name()))
						.findFirst().orElseThrow();
				assertEquals(List.of("b", "c"), bc.keys().stream().map(IndexInfo.Key::column).toList());
			} finally {
				st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
			}
		}
	}

	@Test
	void readsPartitionsAfterPrimaryKeyReplacement() throws Exception {
		final String schema = schemaName();
		try (Connection c = connect(); Statement st = c.createStatement()) {
			st.execute("CREATE SCHEMA " + schema);
			try {
				st.execute("CREATE TABLE " + schema + ".rekeyed (a INT PRIMARY KEY, b INT NOT NULL)");
				st.execute("ALTER TABLE " + schema + ".rekeyed ALTER PRIMARY KEY USING COLUMNS (b)");
				st.execute("ALTER TABLE " + schema + ".rekeyed PARTITION BY LIST (b) (PARTITION p_one VALUES IN (1))");
				final var reader = DialectResolver.getInstance().getDialect(c).getCatalogReader().getSchemaReader()
						.getTableReader();
				reader.setSchemaName(schema);
				reader.setObjectName("rekeyed");
				final var table = reader.getAllFull(c).getFirst();
				assertNotNull(table.getPartitioning());
				assertEquals(PartitioningType.List, table.getPartitioning().getPartitioningType());
				assertEquals(List.of("b"), table.getPartitioning().getPartitioningColumns().stream()
						.map(column -> column.getName()).toList());
				assertEquals("p_one", table.getPartitioning().getPartitions().getFirst().getName());
			} finally {
				st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
			}
		}
	}

	@Test
	void recreatesRangePartitionsWithQuotedSeparators() throws Exception {
		final String schema = schemaName();
		try (Connection c = connect(); Statement st = c.createStatement()) {
			st.execute("CREATE SCHEMA " + schema);
			try {
				st.execute("CREATE TABLE " + schema + ".ranged (v TEXT PRIMARY KEY) "
						+ "PARTITION BY RANGE (v) (PARTITION p_text VALUES FROM ('A TO B') TO ('Z'))");
				final var dialect = DialectResolver.getInstance().getDialect(c);
				final var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
				reader.setSchemaName(schema);
				reader.setObjectName("ranged");
				final var table = reader.getAllFull(c).getFirst();
				final var partition = table.getPartitioning().getPartitions().getFirst();
				assertEquals("('A TO B')", partition.getLowValue());
				assertEquals("('Z')", partition.getHighValue());
				table.setDefinition((List<String>) null);
				table.setName("ranged_copy");
				table.getConstraints().getPrimaryKeyConstraint().setName("ranged_copy_pkey");
				final var registry = dialect.createSqlFactoryRegistry();
				registry.getOptions().setDecorateSchemaName(true);
				exec(st, registry.createSqlRequired(table, SqlType.CREATE));
				st.execute("INSERT INTO " + schema + ".ranged_copy VALUES ('A TO B'), ('M')");
			} finally {
				st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
			}
		}
	}

	@Test
	void runsHealthCheckIndexUsageAndSlowQueryReports() throws Exception {
		final String schema = schemaName();
		try (Connection c = connect(); Statement st = c.createStatement()) {
			st.execute("CREATE SCHEMA " + schema);
			try {
				final Dialect dialect = DialectResolver.getInstance().getDialect(c);
				st.execute("CREATE SEQUENCE " + schema + ".s_health MINVALUE 1 MAXVALUE 10 START 1");
				for (int i = 0; i < 9; i++) {
					st.execute("SELECT nextval('" + schema + ".s_health')");
				}
				st.execute("CREATE TABLE " + schema + ".t_diag (id INT PRIMARY KEY, v INT)");
				st.execute("CREATE INDEX idx_diag_v ON " + schema + ".t_diag (v)");
				st.execute("INSERT INTO " + schema + ".t_diag VALUES (1, 10), (2, 20)");
				st.execute("ALTER TABLE " + schema + ".t_diag ADD CONSTRAINT chk_v CHECK (v > 0) NOT VALID");
				try (var rs = st.executeQuery("SELECT id FROM " + schema + ".t_diag WHERE v = 10")) {
					assertTrue(rs.next());
				}

				// Health check
				final var defaults = HealthCheckOptions.DEFAULT;
				final var healthReport = DatabaseHealthCheck.check(c, dialect,
						new HealthCheckOptions(List.of(), List.of(schema), List.of(), defaults.warnAtPercent(),
								defaults.errorAtPercent(), defaults.wraparoundWarnAtPercent(),
								defaults.wraparoundErrorAtPercent(), defaults.statementTimeout(), defaults.policy()));
				assertTrue(healthReport.findings().stream()
						.anyMatch(f -> HealthCheckRules.SEQUENCE_USAGE_WARNING.id().equals(f.ruleId())
								|| HealthCheckRules.SEQUENCE_USAGE_ERROR.id().equals(f.ruleId())));
				assertTrue(healthReport.findings().stream()
						.anyMatch(f -> HealthCheckRules.CONSTRAINT_NOT_VALIDATED.id().equals(f.ruleId())
								&& "chk_v".equals(f.target().name())));

				// Index usage
				final var usageRead = dialect.createIndexUsageReader().read(c, 30);
				final IndexInfo idx = usageRead.indexes().stream()
						.filter(i -> schema.equals(i.target().schema()) && "idx_diag_v".equals(i.target().name()))
						.findFirst().orElseThrow();
				assertNotNull(idx.reads());
				assertTrue(idx.reads() >= 1, "Expected reads >= 1, got " + idx.reads());
				assertNotNull(idx.lastRead());
				assertNull(idx.writes());
				assertNull(idx.sizeBytes());
				final var usageReport = IndexUsageAnalysis.report(c, dialect,
						new IndexUsageOptions(List.of(schema), List.of(), Duration.ZERO, Duration.ofSeconds(60)));
				assertNotNull(usageReport);

				// Slow query
				final var slowReport = dialect.createSlowQueryReader().read(c,
						new SlowQueryReadOptions(Duration.ofHours(2), 50, StatementTextMode.MASKED,
								Duration.ofSeconds(30)));
				assertEquals(SlowQuerySource.CRDB_STATEMENT_STATISTICS, slowReport.source());
				assertFalse(slowReport.statements().isEmpty());
				assertTrue(slowReport.statements().stream().anyMatch(s -> s.executions() >= 1 && s.maskedText() != null));
			} finally {
				st.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
			}
		}
	}
}
