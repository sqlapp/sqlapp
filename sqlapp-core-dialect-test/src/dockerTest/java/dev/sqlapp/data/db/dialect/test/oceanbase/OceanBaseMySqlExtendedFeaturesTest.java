/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oceanbase;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigInteger;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql42;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.bulk.OceanBaseMySqlGeneratedKeyCounterProvider;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.bulk.OceanBaseMySqlSetBasedMigrationSnapshotExecutor;
import dev.sqlapp.data.db.slowquery.SlowQueryReadOptions;
import dev.sqlapp.data.db.slowquery.SlowQuerySource;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.MaterializedView;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.RoleMember;
import dev.sqlapp.data.schemas.SchemaPrivilege;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModel.Materialization;
import dev.sqlapp.data.schemas.migration.MigrationSnapshotDefinition;
import dev.sqlapp.jdbc.bulk.BulkUpsertOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertResolver;
import dev.sqlapp.jdbc.bulk.GeneratedKeyCounterProvider;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotResolver;
import dev.sqlapp.jdbc.sql.SequenceGenerator;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;

/**
 * Real-engine verification for OceanBase MySQL-mode extended features:
 * sequence batch fetch and counter restart, slow query audit report,
 * SCD2 set-based snapshot, TIMESTAMP bulk upsert, materialized views (4.3+),
 * roles/privileges + full catalog read, and Transform 1b execution control.
 */
class OceanBaseMySqlExtendedFeaturesTest {
	private static String database;

	@BeforeAll
	static void start() throws SQLException {
		database = OceanBaseTestServer.createDatabase("sqlapp_obx_");
	}

	@AfterAll
	static void stop() throws SQLException {
		OceanBaseTestServer.dropDatabase(database);
	}

	private static void execute(final Connection connection, final String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	private static Dialect dialect(final Connection connection) {
		return assertInstanceOf(OceanBaseMySql42.class, DialectResolver.getInstance().getDialect(connection));
	}

	@Test
	void fetchesSequenceValuesInBatchesAndRestartsCounter() throws Exception {
		try (var connection = OceanBaseTestServer.connect(database, null)) {
			var dialect = dialect(connection);
			execute(connection, "CREATE SEQUENCE ob_batch_seq START WITH 10 INCREMENT BY 2 NOCACHE");
			var seq = new Sequence("ob_batch_seq").setSchemaName(database);
			try (var generator = new SequenceGenerator(connection, dialect, seq)) {
				List<Long> values = generator.get(5).stream().map(v -> ((Number) v).longValue()).toList();
				assertEquals(List.of(10L, 12L, 14L, 16L, 18L), values);
			}
			var provider = assertInstanceOf(OceanBaseMySqlGeneratedKeyCounterProvider.class,
					GeneratedKeyCounterProvider.find(dialect).orElseThrow());
			assertTrue(provider.supportsSequences(dialect));
			assertEquals(BigInteger.valueOf(20), provider.sequenceNext(connection, dialect, database, "ob_batch_seq"));
			provider.restartSequence(connection, dialect, database, "ob_batch_seq", BigInteger.valueOf(100));
			assertEquals(BigInteger.valueOf(100), provider.sequenceNext(connection, dialect, database, "ob_batch_seq"));
		}
	}

	@Test
	void slowQueryReportReadsSqlAudit() throws Exception {
		try (var connection = OceanBaseTestServer.connect(database, null)) {
			var dialect = dialect(connection);
			execute(connection, "CREATE TABLE ob_audit_t (id INT PRIMARY KEY, code VARCHAR(40))");
			execute(connection, "INSERT INTO ob_audit_t VALUES (1, 'slow_audit_probe')");
			try (var statement = connection.createStatement();
					var rows = statement
							.executeQuery("SELECT COUNT(*) FROM ob_audit_t WHERE code = 'slow_audit_probe'")) {
				assertTrue(rows.next());
				assertEquals(1, rows.getInt(1));
			}
			var report = dialect.createSlowQueryReader().read(connection, SlowQueryReadOptions.defaults());
			assertEquals("OceanBase MySQL", report.databaseProduct());
			assertEquals(SlowQuerySource.OB_SQL_AUDIT, report.source());
			assertFalse(report.complete());
			assertTrue(report.totalStatementCount() > 0, report.toString());
			assertTrue(report.statements().stream()
					.noneMatch(s -> s.maskedText() != null && s.maskedText().contains("slow_audit_probe")),
					"SQL literals must be masked");
		}
	}

	@Test
	void scd2SnapshotExecutesOn43AndRefusesCallerTransaction() throws Exception {
		try (var connection = OceanBaseTestServer.connect(database,
				"connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true")) {
			var dialect = dialect(connection);
			if (!OceanBaseTestServer.release43()) {
				assertTrue(SetBasedMigrationSnapshotResolver.find(dialect).isEmpty());
				return;
			}
			execute(connection, "CREATE TABLE ob_scd2 (id INT NOT NULL, name VARCHAR(40), "
					+ "valid_from DATETIME(6) NOT NULL, valid_to DATETIME(6) NULL, "
					+ "PRIMARY KEY (id, valid_from))");
			var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(database);
			reader.setObjectName("ob_scd2");
			var table = reader.getAllFull(connection).getFirst();
			// Verify metadata-read catalog="def" works cleanly.
			var executor = assertInstanceOf(OceanBaseMySqlSetBasedMigrationSnapshotExecutor.class,
					SetBasedMigrationSnapshotResolver.resolve(dialect));
			assertFalse(executor.supportsCallerTransactionAtomicity());
			var definition = new MigrationSnapshotDefinition("ob_snap", "ob_scd2", List.of("id"), List.of("name"),
					"valid_from", "valid_to", null, true);

			connection.setAutoCommit(false);
			try {
				assertThrows(SQLException.class, () -> executor.execute(connection, table, definition,
						Instant.parse("2026-01-01T00:00:00Z"), List.of(Map.of("id", 1, "name", "alpha")), 10));
			} finally {
				connection.setAutoCommit(true);
			}

			var first = executor.execute(connection, table, definition, Instant.parse("2026-01-01T00:00:00Z"),
					List.of(Map.of("id", 1, "name", "alpha"), Map.of("id", 2, "name", "beta")), 10);
			assertEquals(0, first.expiredRows());
			assertEquals(2, first.insertedRows());
			assertEquals(0, first.unchangedRows());

			var second = executor.execute(connection, table, definition, Instant.parse("2026-01-02T00:00:00Z"),
					List.of(Map.of("id", 1, "name", "alpha"), Map.of("id", 2, "name", "beta_v2")), 10);
			assertEquals(1, second.expiredRows());
			assertEquals(1, second.insertedRows());
			assertEquals(1, second.unchangedRows());
		}
	}

	@Test
	void bulkUpsertHandlesTimestampColumns() throws Exception {
		if (!OceanBaseTestServer.release43()) {
			return;
		}
		try (var connection = OceanBaseTestServer.connect(database,
				"connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true")) {
			var dialect = dialect(connection);
			execute(connection, "CREATE TABLE ob_ts_upsert (id INT PRIMARY KEY, ts TIMESTAMP(6) NULL)");
			var table = new Table("ob_ts_upsert");
			table.setSchemaName(database);
			table.getColumns().add("id", c -> c.setDataType(DataType.INT).setNotNull(true));
			table.getColumns().add("ts", c -> c.setDataType(DataType.TIMESTAMPVERSION).setLength(6));
			table.setPrimaryKey("pk_ob_ts", table.getColumns().get("id"));
			Timestamp t1 = Timestamp.from(Instant.parse("2026-06-01T12:34:56.123456Z"));
			Timestamp t2 = Timestamp.from(Instant.parse("2026-06-02T01:02:03.654321Z"));
			table.getRows().add(r -> {
				r.put("id", 1);
				r.put("ts", t1);
			});
			BulkUpsertResolver.resolve(dialect).execute(connection, table, BulkUpsertOption.defaults());
			table.getRows().clear();
			table.getRows().add(r -> {
				r.put("id", 1);
				r.put("ts", t2);
			});
			BulkUpsertResolver.resolve(dialect).execute(connection, table, BulkUpsertOption.defaults());
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT ts FROM ob_ts_upsert WHERE id = 1")) {
				assertTrue(rows.next());
				assertEquals(t2, rows.getTimestamp(1));
			}
		}
	}

	@Test
	void materializedViewRoundTripOn43() throws Exception {
		if (!OceanBaseTestServer.release43()) {
			return;
		}
		try (var connection = OceanBaseTestServer.connect(database, null)) {
			var dialect = dialect(connection);
			execute(connection, "CREATE TABLE ob_mv_base (id INT PRIMARY KEY, grp VARCHAR(20), amt INT)");
			execute(connection, "INSERT INTO ob_mv_base VALUES (1, 'a', 10), (2, 'a', 20), (3, 'b', 5)");
			execute(connection, "CREATE MATERIALIZED VIEW ob_mv_src REFRESH COMPLETE ON DEMAND AS "
					+ "SELECT grp, SUM(amt) AS total_amt FROM ob_mv_base GROUP BY grp");

			var materializedViewReader = dialect.getCatalogReader().getSchemaReader().getMaterializedViewReader();
			assertNotNull(materializedViewReader);
			materializedViewReader.setSchemaName(database);
			materializedViewReader.setObjectName("ob_mv_src");
			var read = materializedViewReader.getAllFull(connection);
			assertEquals(1, read.size(), read.toString());
			var mv = assertInstanceOf(MaterializedView.class, read.getFirst());
			assertEquals("ob_mv_src", mv.getName());
			assertFalse(mv.getStatement().isEmpty());

			var copy = mv.clone();
			copy.setName("ob_mv_copy");
			var registry = dialect.createSqlFactoryRegistry();
			registry.getOptions().setDecorateSchemaName(true);
			for (var op : registry.createSql(copy, SqlType.CREATE)) {
				execute(connection, op.getSqlText());
			}
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT grp, total_amt FROM ob_mv_copy ORDER BY grp")) {
				assertTrue(rows.next());
				assertEquals("a", rows.getString(1));
				assertEquals(30, rows.getInt(2));
				assertTrue(rows.next());
				assertEquals("b", rows.getString(1));
				assertEquals(5, rows.getInt(2));
				assertFalse(rows.next());
			}
		}
	}

	@Test
	void rolesPrivilegesAndFullCatalogRead() throws Exception {
		String roleName = "'ob_role_" + Long.toHexString(System.nanoTime()) + "'@'%'";
		String userName = "ob_user_" + Long.toHexString(System.nanoTime());
		try (var connection = OceanBaseTestServer.connect(database, null)) {
			var dialect = dialect(connection);
			var registry = dialect.createSqlFactoryRegistry();
			execute(connection, "CREATE TABLE ob_priv_t (id INT PRIMARY KEY, note VARCHAR(20))");
			execute(connection, "CREATE USER '" + userName + "' IDENTIFIED BY 'sqlapp-test'");
			var role = new Role(roleName);
			try {
				for (var op : registry.createSql(role, SqlType.CREATE)) {
					execute(connection, op.getSqlText());
				}
				var member = new RoleMember();
				member.setMemberRoleName(roleName);
				member.setGranteeName("'" + userName + "'@'%'");
				for (var op : registry.createSql(member, SqlType.GRANT)) {
					execute(connection, op.getSqlText());
				}
				var objPriv = new ObjectPrivilege();
				objPriv.setSchemaName(database);
				objPriv.setObjectName("ob_priv_t");
				objPriv.setGranteeName("'" + userName + "'@'%'");
				objPriv.setPrivilege("SELECT");
				for (var op : registry.createSql(objPriv, SqlType.GRANT)) {
					execute(connection, op.getSqlText());
				}
				var schemaPriv = new SchemaPrivilege();
				schemaPriv.setSchemaName(database);
				schemaPriv.setGranteeName("'" + userName + "'@'%'");
				schemaPriv.setPrivilege("INSERT");
				schemaPriv.getSpecifics().put(
						dev.sqlapp.data.db.dialect.mysql.sql.MySqlGrantSchemaPrivilegeFactory.PARTIAL_REVOKES, "false");
				for (var op : registry.createSql(schemaPriv, SqlType.GRANT)) {
					execute(connection, op.getSqlText());
				}

				var catalogReader = dialect.getCatalogReader();
				catalogReader.getSchemaReader().setSchemaName(database);
				var catalogs = catalogReader.getAllFull(connection);
				assertEquals(1, catalogs.size());
				var catalog = catalogs.getFirst();
				assertFalse(catalog.getSettings().isEmpty());
				assertTrue(catalog.getRoles().stream().anyMatch(r -> r.getName().contains("ob_role_")),
						catalog.getRoles().toString());
			} finally {
				for (var op : registry.createSql(role, SqlType.DROP)) {
					execute(connection, op.getSqlText());
				}
				execute(connection, "DROP USER IF EXISTS '" + userName + "'");
			}
		}
	}

	@Test
	void transformExecutionControlAndStructuralRebuildOn43() throws Exception {
		if (!OceanBaseTestServer.release43()) {
			return;
		}
		String session = "connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&useServerPrepStmts=true"
				+ "&sessionVariables="
				+ java.net.URLEncoder.encode(
						"sql_mode='STRICT_TRANS_TABLES,NO_ZERO_DATE,NO_ZERO_IN_DATE,ERROR_FOR_DIVISION_BY_ZERO,NO_ENGINE_SUBSTITUTION'",
						java.nio.charset.StandardCharsets.UTF_8);
		try (var connection = OceanBaseTestServer.connect(database, session)) {
			var executor = MigrationModelExecutorResolver.resolve(connection);
			assertTrue(executor.supportsTreeSteps());
			var initial = new MigrationModel("ob_1b_out", "SELECT 1 AS id, 'a' AS label", Materialization.TABLE);
			var settings = new MigrationModelExecutionSettings(MigrationModelExecutionSettings.Replacement.AUTO,
					Duration.ofSeconds(3), true);
			long beforeTimeout;
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT @@session.ob_trx_lock_timeout")) {
				assertTrue(rows.next());
				beforeTimeout = rows.getLong(1);
			}
			executor.beginRun(connection, List.of(initial), List.of(), settings);
			try {
				executor.materialize(connection, initial, initial.sql());
			} finally {
				executor.endRun(connection);
			}
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT @@session.ob_trx_lock_timeout")) {
				assertTrue(rows.next());
				assertEquals(beforeTimeout, rows.getLong(1), "ob_trx_lock_timeout must be restored");
			}
			// Structural rebuild: add a new column to the existing output table.
			var rebuilt = new MigrationModel("ob_1b_out", "SELECT 1 AS id, 'a' AS label, 99 AS score",
					Materialization.TABLE);
			executor.beginRun(connection, List.of(rebuilt), List.of(), settings);
			try {
				executor.materialize(connection, rebuilt, rebuilt.sql());
			} finally {
				executor.endRun(connection);
			}
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT id, label, score FROM ob_1b_out")) {
				assertTrue(rows.next());
				assertEquals(1, rows.getInt(1));
				assertEquals("a", rows.getString(2));
				assertEquals(99, rows.getInt(3));
			}
		}
	}

	@Test
	void vectorAndRoaringBitmapRoundTripOn43() throws Exception {
		if (!OceanBaseTestServer.release43()) {
			return;
		}
		try (var connection = OceanBaseTestServer.connect(database, null)) {
			var dialect = dialect(connection);
			execute(connection, "CREATE TABLE ob_vec_src (id INT PRIMARY KEY, embedding VECTOR(3), bm ROARINGBITMAP)");
			var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
			reader.setSchemaName(database);
			reader.setObjectName("ob_vec_src");
			var read = reader.getAllFull(connection);
			assertEquals(1, read.size(), read.toString());
			var src = read.getFirst();
			var emb = src.getColumns().get("embedding");
			assertEquals(DataType.VECTOR, emb.getDataType());
			assertEquals(3, emb.getVectorDimension());
			var bm = src.getColumns().get("bm");
			assertEquals("ROARINGBITMAP", bm.getDataTypeName());

			var copy = src.clone();
			copy.setName("ob_vec_copy");
			var registry = dialect.createSqlFactoryRegistry();
			registry.getOptions().setDecorateSchemaName(true);
			for (var op : registry.createSql(copy, SqlType.CREATE)) {
				execute(connection, op.getSqlText());
			}
			execute(connection,
					"INSERT INTO ob_vec_copy (id, embedding, bm) VALUES (1, '[1.0, 2.0, 3.0]', rb_from_string('1,3,5'))");
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT id, embedding, rb_to_string(bm) FROM ob_vec_copy")) {
				assertTrue(rows.next());
				assertEquals(1, rows.getInt(1));
				assertEquals("[1,2,3]", rows.getString(2));
				assertEquals("1,3,5", rows.getString(3));
			}
		}
	}
}
