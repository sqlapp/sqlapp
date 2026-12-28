/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.opengauss;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.opengauss.OpenGauss;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussA;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussSqlCompatibility;
import dev.sqlapp.data.db.dialect.opengauss.metadata.OpenGaussIndexReader;
import dev.sqlapp.data.db.dialect.opengauss.metadata.OpenGaussMaterializedViewReader;
import dev.sqlapp.data.db.dialect.opengauss.metadata.OpenGaussTableReader;
import dev.sqlapp.data.db.dialect.opengauss.resolver.OpenGaussDialectResolver;
import dev.sqlapp.data.db.dialect.test.GeneratedKeyCounterAssertions;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Synonym;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.migration.MigrationSnapshotDefinition;
import dev.sqlapp.jdbc.bulk.BulkInsertResolver;
import dev.sqlapp.jdbc.bulk.BulkOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertDuplicateKeyStrategy;
import dev.sqlapp.jdbc.bulk.BulkUpsertOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertResolver;
import dev.sqlapp.jdbc.bulk.GeneratedKeyCounters;
import dev.sqlapp.jdbc.bulk.migration.AtomicTableReplacementProvider;
import dev.sqlapp.jdbc.snapshot.MigrationSnapshotExecutionResult;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotResolver;

/**
 * Disposable openGauss integration test through the PostgreSQL JDBC driver,
 * enabled only by the dockerTest tasks; {@link OpenGaussTestDatabase} prepares
 * the container. The suite runs in a {@code PG} database; subclasses run it in
 * the other modes that use the {@code PG} dialect behavior. Tests that need an
 * Oracle-compatible database run in this class only.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OpenGaussIntegrationTest {
	protected final OpenGaussTestDatabase opengauss = new OpenGaussTestDatabase();

	@BeforeAll
	void startContainer() throws Exception {
		opengauss.start();
	}

	@AfterAll
	void stopContainer() {
		opengauss.stop();
	}

	/** The database the suite runs in. */
	protected String databaseName() {
		return OpenGaussTestDatabase.PG_DATABASE;
	}

	/** The {@code sql_compatibility} of {@link #databaseName()}. */
	protected OpenGaussSqlCompatibility compatibility() {
		return OpenGaussSqlCompatibility.PG;
	}

	/** Tests of an Oracle-compatible database run once, in the {@code PG} suite. */
	private void oracleModeOnce() {
		org.junit.jupiter.api.Assumptions.assumeTrue(getClass() == OpenGaussIntegrationTest.class,
				"runs in the PG suite");
	}

	private void gsql(final String database, final String sql) throws Exception {
		opengauss.gsql(database, sql);
	}

	private Connection connect(final String database) throws SQLException {
		return connect(database, "");
	}

	private Connection connect(final String database, final String options) throws SQLException {
		return opengauss.connect(database, options);
	}

	private static Schema read(final Dialect dialect, final Connection connection, final String schemaName) {
		var reader = dialect.getCatalogReader().getSchemaReader();
		reader.setSchemaName(schemaName);
		return reader.getAllFull(connection).stream().filter(s -> schemaName.equals(s.getName())).findFirst()
				.orElseThrow();
	}

	private static Schema xml(final Schema schema) throws Exception {
		return SchemaUtils.readXml(new StringReader(schema.asXml()));
	}

	private static void create(final Dialect dialect, final Connection connection, final Schema schema)
			throws SQLException {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		try (var statement = connection.createStatement()) {
			for (var operation : registry.createSql(schema, SqlType.CREATE)) {
				statement.execute(operation.getSqlText());
			}
		}
	}

	private static String name(final String prefix) {
		return prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
	}

	private static int scalar(final Connection connection, final String sql) throws SQLException {
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
			assertTrue(rows.next(), sql);
			return rows.getInt(1);
		}
	}

	@Test
	void resolvesTheOpenGaussReleaseFromTheVersionBanner() throws Exception {
		try (var connection = connect(databaseName())) {
			assertEquals("PostgreSQL", connection.getMetaData().getDatabaseProductName());
			assertTrue(connection.getMetaData().getDatabaseProductVersion().startsWith("9.2"));
			Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			assertEquals(compatibility(), assertInstanceOf(OpenGauss.class, dialect).getSqlCompatibility());
			assertFalse(dialect instanceof OpenGaussA);
			assertFalse(dialect.getDefaultExpressionSupport().emptyStringIsNull());
			assertEquals("openGauss", dialect.getProductName());
			String banner;
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT pg_catalog.version()")) {
				assertTrue(rows.next());
				banner = rows.getString(1);
			}
			String expected = System.getProperty("sqlapp.test.opengauss.expectedMajor");
			if (expected != null) {
				assertEquals(Integer.valueOf(expected), OpenGaussDialectResolver.releaseMajor(banner), banner);
				assertEquals(Integer.parseInt(expected), ((OpenGauss) dialect).getReleaseMajor());
			}
		}
	}

	@Test
	void recreatesStorageOptionsPartitionsIndexesAndMaterializedViews() throws Exception {
		String schemaName = name("og_rt_");
		try (var connection = connect(databaseName()); var statement = connection.createStatement()) {
			Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			statement.execute("CREATE SCHEMA " + schemaName);
			try {
				String s = schemaName + ".";
				for (String sql : List.of(
						"CREATE TABLE " + s + "parent (id int PRIMARY KEY, code varchar(10) NOT NULL UNIQUE, "
								+ "name nvarchar2(30), amount numeric(12,3) DEFAULT 0, doubled int GENERATED ALWAYS AS (id * 2) STORED, "
								+ "flag boolean, payload bytea, js jsonb, created timestamp(3) DEFAULT now())",
						"COMMENT ON TABLE " + s + "parent IS 'parent table'",
						"CREATE TABLE " + s + "child (id serial PRIMARY KEY, parent_id int REFERENCES " + s
								+ "parent(id) ON DELETE CASCADE, qty int CHECK (qty > 0), label varchar(20))",
						"CREATE INDEX child_label ON " + s + "child (lower(label))",
						"CREATE INDEX child_partial ON " + s + "child (qty) WHERE qty > 10",
						"CREATE TABLE " + s + "columnar (id int, v text) WITH (orientation=column, compression=high)",
						"CREATE TABLE " + s + "ustore (id int PRIMARY KEY, v text) WITH (storage_type=ustore, fillfactor=80)",
						"CREATE INDEX ustore_covering ON " + s + "ustore USING ubtree (id) INCLUDE (v)",
						"CREATE TABLE " + s + "ranged (id int, d date, v text) PARTITION BY RANGE (d) "
								+ "(PARTITION p1 VALUES LESS THAN ('2020-01-01'), PARTITION p2 VALUES LESS THAN (MAXVALUE))",
						"CREATE INDEX ranged_local ON " + s + "ranged (id) LOCAL",
						"CREATE INDEX ranged_global ON " + s + "ranged (v) GLOBAL",
						"CREATE TABLE " + s + "listed (id int, c varchar(5)) PARTITION BY LIST (c) "
								+ "(PARTITION a VALUES ('a', 'b'), PARTITION other VALUES (DEFAULT))",
						"CREATE TABLE " + s + "hashed (id int) PARTITION BY HASH (id) (PARTITION h1, PARTITION h2)",
						"CREATE TABLE " + s + "daily (id int, d timestamp) PARTITION BY RANGE (d) INTERVAL ('1 day') "
								+ "(PARTITION p0 VALUES LESS THAN ('2024-01-01'))",
						"CREATE UNLOGGED TABLE " + s + "scratch (id int)",
						"CREATE VIEW " + s + "child_names AS SELECT c.id, p.name FROM " + s + "child c JOIN " + s
								+ "parent p ON p.id = c.parent_id",
						"CREATE MATERIALIZED VIEW " + s + "parent_mv AS SELECT id, code FROM " + s + "parent",
						"CREATE INCREMENTAL MATERIALIZED VIEW " + s + "parent_imv AS SELECT id, code FROM " + s
								+ "parent",
						"CREATE SEQUENCE " + s + "numbers START 10 INCREMENT 5 MAXVALUE 100000 CYCLE",
						"CREATE OR REPLACE FUNCTION " + s
								+ "add_one(a int) RETURNS int LANGUAGE plpgsql IMMUTABLE AS $$ begin return a + 1; end $$")) {
					statement.execute(sql);
				}
				Schema original = read(dialect, connection, schemaName);
				Table parent = original.getTables().get("parent");
				assertEquals(30L, parent.getColumns().get("name").getLength());
				assertEquals("(id * 2)", parent.getColumns().get("doubled").getFormula());
				assertNull(parent.getColumns().get("doubled").getDefaultValue());
				assertTrue(original.getTables().stream().noneMatch(t -> t.getName().startsWith("mlog_")
						|| t.getName().startsWith("matviewmap_")), original.getTables().toString());
				assertTrue(original.getTables().get("columnar").getSpecifics()
						.get(OpenGaussTableReader.STORAGE_OPTIONS_SPECIFIC).contains("orientation=column"));
				assertTrue(original.getTables().get("ranged").getSpecifics()
						.get(OpenGaussTableReader.PARTITION_CLAUSE_SPECIFIC).startsWith("PARTITION BY RANGE (d)"));
				var ranged = original.getTables().get("ranged");
				assertTrue(ranged.getIndexes().get("ranged_local").getSpecifics()
						.get(OpenGaussIndexReader.PARTITIONING_SPECIFIC).startsWith("LOCAL("));
				assertEquals("GLOBAL", ranged.getIndexes().get("ranged_global").getSpecifics()
						.get(OpenGaussIndexReader.PARTITIONING_SPECIFIC));
				assertEquals(1, ranged.getIndexes().get("ranged_global").getColumns().size());
				assertEquals("v", original.getTables().get("ustore").getIndexes().get("ustore_covering").getIncludedColumns()
						.get(0).getName());
				assertEquals("true", original.getMaterializedViews().get("parent_imv").getSpecifics()
						.get(OpenGaussMaterializedViewReader.INCREMENTAL_SPECIFIC));
				assertNull(original.getMaterializedViews().get("parent_mv").getSpecifics()
						.get(OpenGaussMaterializedViewReader.INCREMENTAL_SPECIFIC));
				Schema restored = xml(original);
				// Offline SQL generation from the XML must not fall back to PostgreSQL 9.2.
				assertEquals("openGauss", restored.getProductName());
				assertEquals(dialect, restored.getDialect());
				assertFalse(restored.getDialect() instanceof OpenGaussA);
				statement.execute("DROP SCHEMA " + schemaName + " CASCADE");
				create(dialect, connection, restored);
				Schema again = xml(read(dialect, connection, schemaName));
				assertEquals(names(restored), names(again));
				for (Table expected : restored.getTables()) {
					Table actual = again.getTables().get(expected.getName());
					assertEquals(expected.getSpecifics(), actual.getSpecifics(), expected.getName());
					assertEquals(expected.getColumns().toString(), actual.getColumns().toString(), expected.getName());
					assertEquals(expected.getConstraints().toString(), actual.getConstraints().toString(),
							expected.getName());
					for (var index : expected.getIndexes()) {
						var recreated = actual.getIndexes().get(index.getName());
						assertNotNull(recreated, index.getName());
						assertEquals(index.getSpecifics(), recreated.getSpecifics(), index.getName());
						assertEquals(index.getColumns().toString(), recreated.getColumns().toString(),
								index.getName());
					}
				}
				for (var view : restored.getMaterializedViews()) {
					assertEquals(view.getSpecifics(), again.getMaterializedViews().get(view.getName()).getSpecifics());
				}
				assertEquals(restored.getSequences().get("numbers").toString(),
						again.getSequences().get("numbers").toString());
				// Partitioning and generated columns work after recreation.
				statement.execute("INSERT INTO " + s + "parent (id, code) VALUES (21, 'x')");
				assertEquals(42, scalar(connection, "SELECT doubled FROM " + s + "parent WHERE id = 21"));
				statement.execute("INSERT INTO " + s + "ranged VALUES (1, '2019-06-01', 'old'), (2, '2025-01-01', 'new')");
				assertEquals(1, scalar(connection, "SELECT count(*) FROM " + s + "ranged PARTITION (p1)"));
				statement.execute("INSERT INTO " + s + "daily VALUES (1, '2024-03-01')");
				assertTrue(scalar(connection, "SELECT count(*) FROM pg_catalog.pg_partition p JOIN pg_catalog.pg_class c "
						+ "ON c.oid = p.parentid JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = '"
						+ schemaName + "' AND c.relname = 'daily' AND p.parttype = 'p'") >= 2);
				statement.execute("INSERT INTO " + s + "child (parent_id, qty, label) VALUES (21, 1, 'a')");
				assertEquals(1, scalar(connection, "SELECT count(*) FROM " + s + "child_names"));
				assertEquals(2, scalar(connection, "SELECT " + s + "add_one(1)"));
			} finally {
				statement.execute("DROP SCHEMA IF EXISTS " + schemaName + " CASCADE");
			}
		}
	}

	private static List<String> names(final Schema schema) {
		var result = new java.util.ArrayList<String>();
		schema.getTables().forEach(t -> result.add("table:" + t.getName()));
		schema.getViews().forEach(t -> result.add("view:" + t.getName()));
		schema.getMaterializedViews().forEach(t -> result.add("materializedView:" + t.getName()));
		schema.getSequences().forEach(t -> result.add("sequence:" + t.getName()));
		schema.getFunctions().forEach(t -> result.add("function:" + t.getName()));
		result.sort(null);
		return result;
	}

	@Test
	void recreatesOracleStyleProceduresThroughSimpleQueryMode() throws Exception {
		oracleModeOnce();
		String schemaName = name("og_proc_");
		// The PostgreSQL driver splits extended-protocol statements at semicolons,
		// which breaks an Oracle-style procedure body.
		try (var connection = connect(OpenGaussTestDatabase.A_DATABASE, "&preferQueryMode=simple");
				var statement = connection.createStatement()) {
			Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			statement.execute("CREATE SCHEMA " + schemaName);
			try {
				statement.execute("CREATE OR REPLACE PROCEDURE " + schemaName
						+ ".bump(a int, b OUT int) AS BEGIN b := a + 1; END;");
				Schema original = read(dialect, connection, schemaName);
				Function procedure = original.getFunctions().get("bump");
				assertEquals("PROCEDURE", procedure.getSpecifics().get("ROUTINE_KIND"));
				String definition = String.join("\n", procedure.getDefinition());
				assertTrue(definition.startsWith("CREATE OR REPLACE PROCEDURE"), definition);
				assertFalse(definition.stripTrailing().endsWith("/"), definition);
				statement.execute("DROP SCHEMA " + schemaName + " CASCADE");
				create(dialect, connection, xml(original));
				try (var rows = statement.executeQuery("CALL " + schemaName + ".bump(4, NULL)")) {
					assertTrue(rows.next());
					assertEquals(5, rows.getInt(1));
				}
			} finally {
				statement.execute("DROP SCHEMA IF EXISTS " + schemaName + " CASCADE");
			}
		}
	}

	@Test
	void createsAndReadsBackDataTypes() throws Exception {
		try (var connection = connect(databaseName())) {
			dev.sqlapp.data.db.dialect.test.DataTypeServerAssertions.verify(connection, "TINYINT", "REAL",
					"DOUBLE PRECISION", "NUMERIC(12,3)", "CHARACTER VARYING(12)", "TIME(3) WITHOUT TIME ZONE",
					"TIMESTAMP(3) WITH TIME ZONE", "INTEGER[]", "BYTEA", "JSONB", "UUID");
		}
	}

	@Test
	void readsOracleCompatibleTypes() throws Exception {
		oracleModeOnce();
		String schemaName = name("og_a_");
		try (var connection = connect(OpenGaussTestDatabase.A_DATABASE); var statement = connection.createStatement()) {
			Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			assertInstanceOf(OpenGaussA.class, dialect);
			assertTrue(dialect.getDefaultExpressionSupport().emptyStringIsNull());
			assertThrows(IllegalStateException.class, () -> DialectResolver.getInstance()
					.getDialect(connection.getMetaData(), Map.of(OpenGaussSqlCompatibility.OPTION_NAME, "PG")));
			statement.execute("CREATE SCHEMA " + schemaName);
			try {
				statement.execute("CREATE TABLE " + schemaName + ".types (a tinyint, b number(10,2), c varchar2(20), "
						+ "d nvarchar2(10), e clob, f blob, g date, h smalldatetime, i binary_double, j raw(16), "
						+ "k pg_catalog.date, l pg_catalog.date[])");
				Schema original = read(dialect, connection, schemaName);
				var columns = original.getTables().get("types").getColumns();
				assertEquals(10L, columns.get("d").getLength());
				assertEquals(20L, columns.get("c").getLength());
				assertEquals(DataType.UTINYINT, columns.get("a").getDataType());
				// "date" means timestamp(0) in an A database; pg_catalog.date is a date.
				assertEquals(DataType.TIMESTAMP, columns.get("g").getDataType());
				assertEquals(DataType.DATE, columns.get("k").getDataType());
				Schema restored = xml(original);
				assertEquals(dialect, restored.getDialect());
				statement.execute("DROP SCHEMA " + schemaName + " CASCADE");
				create(restored.getDialect(), connection, restored);
				assertEquals(restored.getTables().get("types").getColumns().toString(),
						xml(read(dialect, connection, schemaName)).getTables().get("types").getColumns().toString());
				try (var rows = statement.executeQuery("SELECT attname, format_type(atttypid, atttypmod) FROM "
						+ "pg_catalog.pg_attribute WHERE attrelid = '" + schemaName + ".types'::regclass "
						+ "AND attname IN ('g', 'k', 'l') ORDER BY attname")) {
					List<String> types = new java.util.ArrayList<>();
					while (rows.next()) {
						types.add(rows.getString(1) + " " + rows.getString(2));
					}
					assertEquals(List.of("g timestamp(0) without time zone", "k date", "l date[]"), types);
				}
				// A-compatible databases store an empty string as NULL.
				statement.execute("INSERT INTO " + schemaName + ".types (c) VALUES ('')");
				assertEquals(1, scalar(connection, "SELECT count(*) FROM " + schemaName + ".types WHERE c IS NULL"));
			} finally {
				statement.execute("DROP SCHEMA IF EXISTS " + schemaName + " CASCADE");
			}
		}
	}

	private static Table dataTable(final String schemaName, final String name) {
		Table table = new Table(name).setSchemaName(schemaName);
		table.getColumns().add("code", c -> c.setDataType(DataType.VARCHAR).setLength(20).setNotNull(true));
		table.getColumns().add("label", c -> c.setDataType(DataType.LONGVARCHAR));
		table.getColumns().add("payload", c -> c.setDataType(DataType.VARBINARY));
		table.setPrimaryKey(name + "_pkey", table.getColumns().get("code"));
		return table;
	}

	@Test
	void copiesAndMergesRowsOnTheRequestedKey() throws Exception {
		String schemaName = name("og_bulk_");
		try (var connection = connect(databaseName()); var observer = connect(databaseName());
				var statement = connection.createStatement()) {
			statement.execute("CREATE SCHEMA " + schemaName);
			try {
				String target = schemaName + ".items";
				// A second unique key that ON DUPLICATE KEY UPDATE would also react to.
				statement.execute("CREATE TABLE " + target
						+ " (code varchar(20) PRIMARY KEY, label text UNIQUE, payload bytea)");
				Table table = dataTable(schemaName, "items");
				table.getRows().add(r -> {
					r.put("code", "A");
					r.put("label", "初期値");
					r.put("payload", new byte[] { 0, 1, (byte) 0xff });
				});
				table.getRows().add(r -> {
					r.put("code", "N");
					r.put("label", null);
				});
				assertEquals(2, BulkInsertResolver.execute(connection, table, BulkOption.defaults()));
				try (var rows = statement.executeQuery("SELECT label, payload FROM " + target + " WHERE code = 'A'")) {
					assertTrue(rows.next());
					assertEquals("初期値", rows.getString(1));
					assertArrayEquals(new byte[] { 0, 1, (byte) 0xff }, rows.getBytes(2));
				}
				table.getRows().clear();
				table.getRows().add(r -> {
					r.put("code", "A");
					r.put("label", "changed");
				});
				table.getRows().add(r -> {
					r.put("code", "B");
					r.put("label", "new");
				});
				assertEquals(1, BulkUpsertResolver.execute(connection, table,
						BulkUpsertOption.builder().insertWhenNotMatched(false).build()));
				assertEquals(1, scalar(connection, "SELECT count(*) FROM " + target + " WHERE label = 'changed'"));
				assertEquals(0, scalar(connection, "SELECT count(*) FROM " + target + " WHERE code = 'B'"));
				assertEquals(1, BulkUpsertResolver.execute(connection, table,
						BulkUpsertOption.builder().updateWhenMatched(false).build()));
				assertEquals(3, scalar(connection, "SELECT count(*) FROM " + target));
				// A conflict on another unique key fails rather than updating that row.
				table.getRows().clear();
				table.getRows().add(r -> {
					r.put("code", "C");
					r.put("label", "new");
				});
				assertThrows(SQLException.class,
						() -> BulkUpsertResolver.execute(connection, table, BulkUpsertOption.defaults()));
				assertEquals("new", label(connection, target, "B"));
				// Caller-owned transaction.
				connection.setAutoCommit(false);
				table.getRows().clear();
				table.getRows().add(r -> {
					r.put("code", "D");
					r.put("label", "pending");
				});
				BulkUpsertResolver.execute(connection, table, BulkUpsertOption.defaults());
				assertEquals(3, scalar(observer, "SELECT count(*) FROM " + target));
				connection.rollback();
				connection.setAutoCommit(true);
				assertEquals(3, scalar(connection, "SELECT count(*) FROM " + target));
				table.getRows().add(r -> {
					r.put("code", "D");
					r.put("label", "last");
				});
				assertThrows(IllegalArgumentException.class,
						() -> BulkUpsertResolver.execute(connection, table, BulkUpsertOption.defaults()));
				assertEquals(1, BulkUpsertResolver.execute(connection, table, BulkUpsertOption.builder()
						.duplicateKeyStrategy(BulkUpsertDuplicateKeyStrategy.KEEP_LAST).build()));
				assertEquals("last", label(connection, target, "D"));
			} finally {
				if (!connection.getAutoCommit()) {
					connection.rollback();
					connection.setAutoCommit(true);
				}
				statement.execute("DROP SCHEMA IF EXISTS " + schemaName + " CASCADE");
			}
		}
	}

	private static String label(final Connection connection, final String target, final String code)
			throws SQLException {
		try (var statement = connection.prepareStatement("SELECT label FROM " + target + " WHERE code = ?")) {
			statement.setString(1, code);
			try (var rows = statement.executeQuery()) {
				assertTrue(rows.next(), code);
				return rows.getString(1);
			}
		}
	}

	@Test
	void stagedReplacementRejectsRowLevelSecurity() throws Exception {
		String schemaName = name("og_rls_");
		try (var connection = connect(databaseName()); var statement = connection.createStatement()) {
			Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			statement.execute("CREATE SCHEMA " + schemaName);
			try {
				statement.execute("CREATE TABLE " + schemaName + ".plain (id int PRIMARY KEY)");
				statement.execute("CREATE TABLE " + schemaName + ".secured (id int PRIMARY KEY)");
				statement.execute("ALTER TABLE " + schemaName + ".secured ENABLE ROW LEVEL SECURITY");
				var provider = AtomicTableReplacementProvider.resolve(dialect);
				provider.validateTables(connection, List.of(new Table("plain").setSchemaName(schemaName)));
				assertThrows(IllegalArgumentException.class, () -> provider.validateTables(connection,
						List.of(new Table("secured").setSchemaName(schemaName))));
			} finally {
				statement.execute("DROP SCHEMA IF EXISTS " + schemaName + " CASCADE");
			}
		}
	}

	@Test
	void raisesSerialAndSchemaSequencesPastImportedKeys() throws Exception {
		String schemaName = name("og_key_");
		try (var connection = connect(databaseName()); var statement = connection.createStatement()) {
			statement.execute("CREATE SCHEMA " + schemaName);
			try {
				statement.execute("CREATE TABLE " + schemaName + ".serial_t (id serial PRIMARY KEY, v int)");
				GeneratedKeyCounterAssertions.assertRaisesPastImportedKeys(connection,
						new Table("serial_t").setSchemaName(schemaName), new Column("id").setIdentity(true), false,
						"INSERT INTO " + schemaName + ".serial_t (id, v) VALUES (5, 1), (42, 2)",
						"INSERT INTO " + schemaName + ".serial_t (v) VALUES (3)",
						"SELECT id FROM " + schemaName + ".serial_t WHERE v = 3");
				statement.execute("CREATE TABLE " + schemaName + ".plain_t (id int PRIMARY KEY)");
				assertEquals(GeneratedKeyCounters.Action.NO_GENERATOR,
						GeneratedKeyCounters.synchronize(connection, new Table("plain_t").setSchemaName(schemaName),
								new Column("id").setIdentity(true), 10L, false).action());
				// A schema sequence, also a LARGE SEQUENCE (relkind 'L'), and one found on the search path.
				statement.execute("CREATE SEQUENCE " + schemaName + ".\"Seq\" INCREMENT BY 5 START WITH 1");
				statement.execute("CREATE LARGE SEQUENCE " + schemaName + ".big_seq");
				var restarted = GeneratedKeyCounters.synchronizeSequence(connection, schemaName, "Seq",
						BigInteger.valueOf(5), BigInteger.valueOf(101), List.of());
				assertEquals(GeneratedKeyCounters.Action.RESTARTED, restarted.action(), restarted.toString());
				assertEquals(BigInteger.ONE, restarted.before());
				assertEquals(101, scalar(connection, "SELECT nextval('" + schemaName + ".\"Seq\"')"));
				assertEquals(GeneratedKeyCounters.Action.ALREADY_SAFE,
						GeneratedKeyCounters.synchronizeSequence(connection, schemaName, "Seq", BigInteger.valueOf(5),
								BigInteger.valueOf(50), List.of()).action());
				assertEquals(GeneratedKeyCounters.Action.RESTARTED, GeneratedKeyCounters.synchronizeSequence(
						connection, schemaName, "big_seq", BigInteger.ONE, BigInteger.valueOf(7), List.of()).action());
				assertEquals(7, scalar(connection, "SELECT nextval('" + schemaName + ".big_seq')::int"));
				statement.execute("SET search_path TO " + schemaName);
				try {
					assertEquals(GeneratedKeyCounters.Action.RESTARTED, GeneratedKeyCounters.synchronizeSequence(
							connection, null, "big_seq", BigInteger.ONE, BigInteger.valueOf(20), List.of()).action());
				} finally {
					statement.execute("RESET search_path");
				}
				assertEquals(GeneratedKeyCounters.Action.NO_GENERATOR, GeneratedKeyCounters.synchronizeSequence(
						connection, schemaName, "missing", BigInteger.ONE, BigInteger.TEN, List.of()).action());
			} finally {
				statement.execute("DROP SCHEMA IF EXISTS " + schemaName + " CASCADE");
			}
		}
	}

	@Test
	void snapshotHistoryUsesASessionStageAndKeepsTransactionBoundaries() throws Exception {
		String schemaName = name("og_scd_");
		try (var connection = connect(databaseName())) {
			try (var statement = connection.createStatement()) {
				statement.execute("CREATE SCHEMA " + schemaName);
			}
			try {
				var history = new Table("History").setSchemaName(schemaName);
				history.getColumns().add("Id", c -> c.setDataType(DataType.INT));
				history.getColumns().add("value", c -> c.setDataType(DataType.LONGVARCHAR));
				history.getColumns().add("valid_from", c -> c.setDataType(DataType.TIMESTAMP));
				history.getColumns().add("valid_to", c -> c.setDataType(DataType.TIMESTAMP));
				history.getColumns().add("current", c -> c.setDataType(DataType.BOOLEAN));
				var dialect = DialectResolver.getInstance().getDialect(connection);
				var registry = dialect.createSqlFactoryRegistry();
				registry.getOptions().setDecorateSchemaName(true);
				try (var statement = connection.createStatement()) {
					for (var sql : registry.createSql(history, SqlType.CREATE)) {
						statement.execute(sql.getSqlText());
					}
				}
				var definition = new MigrationSnapshotDefinition("history", schemaName + ".History", List.of("Id"),
						List.of("value"), "valid_from", "valid_to", "current", true);
				var executor = SetBasedMigrationSnapshotResolver.resolve(dialect);
				var first = java.time.Instant.parse("2026-01-01T00:00:00Z");
				var second = first.plusSeconds(3600);
				var original = List.of(Map.<String, Object>of("Id", 1, "value", "before"),
						Map.<String, Object>of("Id", 2, "value", "missing"));
				var changed = List.of(Map.<String, Object>of("Id", 1, "value", "after"),
						Map.<String, Object>of("Id", 3, "value", "new"));
				assertEquals(new MigrationSnapshotExecutionResult(0, 2, 0),
						executor.execute(connection, history, definition, first, original, 1));
				assertTrue(connection.getAutoCommit());
				// The executor owned that transaction and dropped its stage afterwards.
				assertEquals(0, scalar(connection, "SELECT count(*) FROM pg_catalog.pg_class"
						+ " WHERE relname LIKE 'SQLAPP_SCD2_%' AND relnamespace = pg_my_temp_schema()"));
				connection.setAutoCommit(false);
				assertEquals(new MigrationSnapshotExecutionResult(2, 2, 0),
						executor.execute(connection, history, definition, second, changed, 1));
				connection.rollback();
				connection.setAutoCommit(true);
				assertEquals(new MigrationSnapshotExecutionResult(0, 0, 2),
						executor.execute(connection, history, definition, second, original, 2));
				assertThrows(SQLException.class, () -> executor.execute(connection, history, definition, second,
						List.of(changed.get(0), changed.get(0)), 1));
				assertEquals(new MigrationSnapshotExecutionResult(2, 2, 0),
						executor.execute(connection, history, definition, second, changed, 1));
				assertEquals(1, scalar(connection, "SELECT count(*) FROM " + schemaName
						+ ".\"History\" WHERE \"Id\" = 1 AND value = 'after' AND valid_to IS NULL AND \"current\""));
				assertEquals(1, scalar(connection, "SELECT count(*) FROM " + schemaName
						+ ".\"History\" WHERE \"Id\" = 2 AND valid_to IS NOT NULL AND NOT \"current\""));
				assertEquals(4, scalar(connection, "SELECT count(*) FROM " + schemaName + ".\"History\""));
			} finally {
				if (!connection.getAutoCommit()) {
					connection.rollback();
					connection.setAutoCommit(true);
				}
				try (var statement = connection.createStatement()) {
					statement.execute("DROP SCHEMA IF EXISTS " + schemaName + " CASCADE");
				}
			}
		}
	}

	@Test
	void readsAndRecreatesSynonyms() throws Exception {
		String source = name("og_syn_");
		String target = name("og_syn_copy_");
		try (var connection = connect(databaseName()); var statement = connection.createStatement()) {
			Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			statement.execute("CREATE SCHEMA " + source);
			statement.execute("CREATE SCHEMA " + target);
			try {
				statement.execute("CREATE TABLE " + source + ".items (id int PRIMARY KEY)");
				statement.execute("CREATE SYNONYM " + source + ".\"Item Syn\" FOR " + source + ".items");
				Schema schema = xml(read(dialect, connection, source));
				Synonym synonym = schema.getSynonyms().get("Item Syn");
				assertNotNull(synonym, schema.asXml());
				assertEquals(source, synonym.getObjectSchemaName());
				assertEquals("items", synonym.getObjectName());
				// Detached from the source Schema, whose name would otherwise qualify it.
				Synonym moved = synonym.clone().setSchemaName(target);
				var registry = dialect.createSqlFactoryRegistry();
				registry.getOptions().setDecorateSchemaName(true);
				for (var operation : registry.createSql(moved, SqlType.CREATE)) {
					statement.execute(operation.getSqlText());
				}
				assertEquals(0, scalar(connection, "SELECT count(*) FROM " + target + ".\"Item Syn\""));
				Synonym copy = read(dialect, connection, target).getSynonyms().get("Item Syn");
				assertNotNull(copy);
				assertEquals(source, copy.getObjectSchemaName());
				for (var operation : registry.createSql(copy, SqlType.DROP)) {
					statement.execute(operation.getSqlText());
				}
				assertTrue(read(dialect, connection, target).getSynonyms().isEmpty());
			} finally {
				statement.execute("DROP SCHEMA IF EXISTS " + target + " CASCADE");
				statement.execute("DROP SCHEMA IF EXISTS " + source + " CASCADE");
			}
		}
	}

	private static java.util.List<String> rows(final Connection connection, final String sql) throws SQLException {
		var result = new java.util.ArrayList<String>();
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
			while (rows.next()) {
				result.add(rows.getString(1));
			}
		}
		return result;
	}

	/** Rows in Java order: the collation of an {@code A} database orders names differently. */
	private static List<String> sorted(final List<String> rows) {
		return rows.stream().sorted().toList();
	}

	private static void execute(final Connection connection, final List<dev.sqlapp.data.db.sql.SqlOperation> sql)
			throws SQLException {
		try (var statement = connection.createStatement()) {
			for (var operation : sql) {
				try {
					statement.execute(operation.getSqlText());
				} catch (SQLException e) {
					throw new AssertionError(operation.getSqlText(), e);
				}
			}
		}
	}

	@Test
	void readsAndRecreatesRowLevelSecurityPoliciesAndTheirDiffs() throws Exception {
		String schemaName = name("og_pol_");
		String role = name("og_pol_r");
		String policies = "SELECT p.polname || '|' || p.polcmd || '|' || p.polpermissive || '|'"
				+ " || array_to_string(ARRAY(SELECT CASE WHEN r = 0 THEN 'PUBLIC' ELSE pg_get_userbyid(r)::text END"
				+ " FROM unnest(p.polroles) r), ',') || '|' || pg_get_expr(p.polqual, p.polrelid)"
				+ " FROM pg_rlspolicy p JOIN pg_class c ON c.oid = p.polrelid"
				+ " JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = '" + schemaName + "' ORDER BY 1";
		String security = "SELECT array_to_string(ARRAY(SELECT o FROM unnest(c.reloptions) o WHERE o LIKE '%rowsecurity%'"
				+ " ORDER BY o), ',') FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace"
				+ " WHERE n.nspname = '" + schemaName + "' AND c.relname = 'items'";
		try (var connection = connect(databaseName()); var statement = connection.createStatement()) {
			Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			statement.execute("CREATE ROLE " + role + " PASSWORD 'Sqlapp@2026p'");
			statement.execute("CREATE SCHEMA " + schemaName);
			try {
				statement.execute("CREATE TABLE " + schemaName + ".items (id int PRIMARY KEY, owner_name text)");
				statement.execute("ALTER TABLE " + schemaName + ".items ENABLE ROW LEVEL SECURITY");
				statement.execute("ALTER TABLE " + schemaName + ".items FORCE ROW LEVEL SECURITY");
				statement.execute("CREATE ROW LEVEL SECURITY POLICY own ON " + schemaName
						+ ".items AS RESTRICTIVE FOR SELECT TO " + role + " USING (owner_name = current_user)");
				statement.execute("CREATE ROW LEVEL SECURITY POLICY \"Positive Ids\" ON " + schemaName
						+ ".items USING (id > 0)");
				List<String> before = rows(connection, policies);
				assertEquals(2, before.size(), before.toString());
				assertEquals(List.of("enable_rowsecurity=true,force_rowsecurity=true"), rows(connection, security));
				Schema original = xml(read(dialect, connection, schemaName));
				assertTrue(original.asXml().contains("CREATE ROW LEVEL SECURITY POLICY"), original.asXml());

				statement.execute("DROP SCHEMA " + schemaName + " CASCADE");
				create(dialect, connection, original);
				assertEquals(before, rows(connection, policies));
				assertEquals(List.of("enable_rowsecurity=true,force_rowsecurity=true"), rows(connection, security));

				// A changed expression replaces the policy; a removed one is dropped.
				statement.execute("DROP ROW LEVEL SECURITY POLICY own ON " + schemaName + ".items");
				statement.execute("ALTER ROW LEVEL SECURITY POLICY \"Positive Ids\" ON " + schemaName
						+ ".items USING (id > 10)");
				Schema changed = read(dialect, connection, schemaName);
				statement.execute("DROP SCHEMA " + schemaName + " CASCADE");
				create(dialect, connection, original);
				var registry = dialect.createSqlFactoryRegistry();
				registry.getOptions().setDecorateSchemaName(true);
				execute(connection, registry.getSqlFactory(original, SqlType.ALTER)
						.createDiffSql(original.diff(changed)));
				List<String> after = rows(connection, policies);
				assertEquals(1, after.size(), after.toString());
				assertTrue(after.get(0).startsWith("Positive Ids|*|true|PUBLIC|"), after.get(0));
				assertTrue(after.get(0).endsWith("(id > 10)"), after.get(0));
			} finally {
				statement.execute("DROP SCHEMA IF EXISTS " + schemaName + " CASCADE");
				statement.execute("DROP ROLE IF EXISTS " + role);
			}
		}
	}

	@Test
	void readsAndRecreatesPackagesAndKeepsTheBodyWhenTheSpecificationChanges() throws Exception {
		oracleModeOnce();
		String schemaName = name("og_pkg_");
		String bodies = "SELECT p.pkgname || '|' || (p.pkgbodydeclsrc IS NOT NULL)::text FROM gs_package p"
				+ " JOIN pg_namespace n ON n.oid = p.pkgnamespace WHERE n.nspname = '" + schemaName + "'";
		// Oracle-compatible packages need A mode and simple query mode, since the
		// driver splits extended-protocol statements at semicolons.
		try (var connection = connect(OpenGaussTestDatabase.A_DATABASE, "&preferQueryMode=simple");
				var statement = connection.createStatement()) {
			Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			assertInstanceOf(OpenGaussA.class, dialect);
			statement.execute("CREATE SCHEMA " + schemaName);
			try {
				statement.execute("CREATE OR REPLACE PACKAGE " + schemaName + ".counter IS\n"
						+ "  g_count int := 1;\n  FUNCTION add_one(x int) RETURN int;\nEND counter;");
				statement.execute("CREATE OR REPLACE PACKAGE BODY " + schemaName + ".counter IS\n"
						+ "  FUNCTION add_one(x int) RETURN int IS\n  BEGIN\n    RETURN x + g_count;\n  END;\n"
						+ "BEGIN\n  g_count := 2;\nEND counter;");
				statement.execute("CREATE OR REPLACE PACKAGE " + schemaName
						+ ".\"Limits\" AUTHID DEFINER AS\n  c_max CONSTANT int := 10;\nEND \"Limits\";");
				String call = "SELECT " + schemaName + ".counter.add_one(1)";
				assertEquals(3, scalar(connection, call));
				Schema original = xml(read(dialect, connection, schemaName));
				assertEquals(2, original.getPackages().size(), original.asXml());
				assertEquals(1, original.getPackageBodies().size(), original.asXml());
				assertTrue(original.getFunctions().isEmpty(), "package routines are not read as functions");
				String limits = String.join("\n", original.getPackages().get("Limits").getDefinition());
				assertTrue(limits.contains("AUTHID DEFINER"), limits);

				statement.execute("DROP SCHEMA " + schemaName + " CASCADE");
				create(dialect, connection, original);
				assertEquals(List.of("Limits|false", "counter|true"), sorted(rows(connection, bodies)));
				assertEquals(3, scalar(connection, call));
				assertEquals(1, scalar(connection, "SELECT pkgsecdef::int FROM gs_package WHERE pkgname = 'Limits'"));

				// openGauss drops the body when the specification is replaced.
				statement.execute("CREATE OR REPLACE PACKAGE " + schemaName + ".counter IS\n"
						+ "  g_count int := 1;\n  g_step int := 1;\n  FUNCTION add_one(x int) RETURN int;\nEND counter;");
				statement.execute("CREATE OR REPLACE PACKAGE BODY " + schemaName + ".counter IS\n"
						+ "  FUNCTION add_one(x int) RETURN int IS\n  BEGIN\n    RETURN x + g_count;\n  END;\n"
						+ "BEGIN\n  g_count := 2;\nEND counter;");
				Schema changed = read(dialect, connection, schemaName);
				statement.execute("DROP SCHEMA " + schemaName + " CASCADE");
				create(dialect, connection, original);
				var registry = dialect.createSqlFactoryRegistry();
				registry.getOptions().setDecorateSchemaName(true);
				execute(connection, registry.getSqlFactory(original, SqlType.ALTER)
						.createDiffSql(original.diff(changed)));
				assertEquals(List.of("Limits|false", "counter|true"), sorted(rows(connection, bodies)));
				assertEquals(3, scalar(connection, call));

				var counter = changed.getPackages().get("counter");
				execute(connection, registry.createSql(changed.getPackageBodies().get("counter"), SqlType.DROP));
				execute(connection, registry.createSql(counter, SqlType.DROP));
				execute(connection, registry.createSql(changed.getPackageBodies().get("counter"), SqlType.DROP));
				assertEquals(List.of("Limits|false"), sorted(rows(connection, bodies)));
			} finally {
				statement.execute("DROP SCHEMA IF EXISTS " + schemaName + " CASCADE");
			}
		}
	}
}
