/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.model;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussSqlCompatibility;
import dev.sqlapp.data.db.dialect.opengauss.resolver.OpenGaussDialectResolver;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelColumn;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider;

class OpenGaussMigrationModelExecutorTest {
	private final OpenGaussMigrationModelExecutor executor = new OpenGaussMigrationModelExecutor(
			OpenGaussDialectResolver.dialect(7, 0, 0, OpenGaussSqlCompatibility.PG));

	private static List<MigrationModelExecutorProvider> providers(OpenGaussSqlCompatibility mode) {
		var dialect = OpenGaussDialectResolver.dialect(5, 0, 0, mode);
		return java.util.ServiceLoader.load(MigrationModelExecutorProvider.class).stream()
				.map(java.util.ServiceLoader.Provider::get).filter(p -> p.supports(dialect)).toList();
	}

	private static MigrationModel model(String schema, List<MigrationModelColumn> columns, List<String> keys) {
		return new MigrationModel("Order", schema, "SELECT 1", MigrationModel.Materialization.INCREMENTAL, Map.of(),
				columns, keys);
	}

	private static MigrationModel table(String schema) {
		return new MigrationModel("Order", schema, "SELECT 1", MigrationModel.Materialization.TABLE, Map.of(),
				List.of(), List.of());
	}

	@Test
	void everySupportedModeHasAProvider() {
		for (var mode : List.of(OpenGaussSqlCompatibility.PG, OpenGaussSqlCompatibility.A, OpenGaussSqlCompatibility.B,
				OpenGaussSqlCompatibility.C)) {
			var found = providers(mode);
			assertEquals(1, found.size(), mode + ": " + found);
			assertInstanceOf(OpenGaussMigrationModelExecutorProvider.class, found.get(0));
		}
	}

	@Test
	void mergesOnThePrimaryKeyInsteadOfOnConflict() {
		var model = model("s", List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
				new MigrationModelColumn("Part", DataType.INT, null, null, true),
				new MigrationModelColumn("value", DataType.VARCHAR, 10L, null, false)), List.of("id", "part"));
		String sql = executor.upsertSql(model, "s.\"Order\"");
		assertTrue(sql.startsWith("MERGE INTO s.\"Order\" AS t USING pg_temp.sqlapp_model_"), sql);
		assertTrue(sql.contains(" AS s ON (t.\"id\" = s.\"id\" AND t.\"Part\" = s.\"Part\")"), sql);
		assertTrue(sql.contains("\nWHEN MATCHED THEN UPDATE SET \"value\" = s.\"value\""), sql);
		assertTrue(sql.endsWith("\nWHEN NOT MATCHED THEN INSERT (\"id\", \"Part\", \"value\")"
				+ " VALUES (s.\"id\", s.\"Part\", s.\"value\")"), sql);
		assertFalse(sql.contains("ON CONFLICT"), sql);
		// Only key columns: insert new keys, leave existing rows alone.
		var keysOnly = model("s", List.of(new MigrationModelColumn("id", DataType.INT, null, null, true)),
				List.of("id"));
		assertFalse(executor.upsertSql(keysOnly, "s.k").contains("WHEN MATCHED"));
	}

	@Test
	void looksUpOutputsByCatalogNameWithoutToRegclass() {
		String qualified = executor.outputOidSql(table("Sales$2026"));
		assertTrue(qualified.contains("s.nspname=E'Sales$2026' AND o.relname=E'Order'"), qualified);
		String unqualified = executor.outputOidSql(table(null));
		assertTrue(unqualified.contains("s.nspname=pg_catalog.current_schema()"), unqualified);
		assertFalse(qualified.contains("to_regclass") || unqualified.contains("to_regclass"));
	}

	@Test
	void optsInToStructuralRebuildsAndTreeStepsWithoutPostgresOnlyCatalogs() {
		assertTrue(executor.supportsStructuralRebuild());
		assertTrue(executor.supportsTreeSteps());
		String oid = executor.relationOidSql("Sales", "\"Order\"");
		assertTrue(oid.contains("s.nspname=E'Sales' AND o.relname=E'Order'"), oid);
		assertFalse(oid.contains("to_regclass"), oid);
		assertFalse(executor.rowSecurityEnabledCondition().contains("relrowsecurity"));
		String options = executor.lostStorageOptionsSql();
		assertTrue(options.contains("NOT IN ('orientation=row', 'compression=no')"), options);
	}

	@Test
	void usesTheOpenGaussLockSettingAndStage() {
		assertEquals("lockwait_timeout", executor.lockTimeoutSetting());
		assertEquals("count(CASE WHEN v > 1 THEN 1 END)", executor.countWhere("v > 1"));
		assertFalse(executor.createStageSql("SELECT 1").contains("ON COMMIT"));
		assertThrows(UnsupportedOperationException.class, () -> executor.transactionStatus(null, null));
	}

	@Test
	void mapsMySqlSpellingsOfABDatabaseToThePostgreSqlForm() {
		var b = new OpenGaussMigrationModelExecutor(OpenGaussDialectResolver.dialect(7, 0, 0, OpenGaussSqlCompatibility.B));
		// A declaration on one side, format_type and attnotnull::text on the other.
		assertEquals(b.canonicalType("at:timestamp(0) without time zone:true"), b.canonicalType("at:datetime:1"));
		assertEquals(b.canonicalType("at:timestamp(3) without time zone:false"), b.canonicalType("at:datetime(3):0"));
		assertEquals(b.canonicalType("u:uint4:false"), b.canonicalType("u:int unsigned:false"));
		assertEquals(b.canonicalType("u:uint8:false"), b.canonicalType("u:bigint unsigned:false"));
		assertEquals(b.canonicalType("u:uint2:false"), b.canonicalType("u:smallint unsigned:false"));
		assertEquals(b.canonicalType("u:uint1:false"), b.canonicalType("u:tinyint unsigned:false"));
		assertEquals(b.canonicalType("v:varbinary(10):false"), b.canonicalType("v:`varbinary`(10):0"));
		assertNotEquals(b.canonicalType("v:integer:false"), b.canonicalType("v:integer:1"));
		// Other modes keep the PostgreSQL form as it is.
		assertNotEquals(executor.canonicalType("at:timestamp(0) without time zone:true"),
				executor.canonicalType("at:datetime:true"));
	}

	@Test
	void runsTruncateAndDeleteWithoutOnlyInABDatabase() {
		assertEquals("TRUNCATE TABLE s.`Order` CONTINUE IDENTITY RESTRICT",
				OpenGaussMigrationModelExecutor.withoutOnly("TRUNCATE TABLE ONLY s.`Order` CONTINUE IDENTITY RESTRICT"));
		assertEquals("DELETE FROM s.`Order`", OpenGaussMigrationModelExecutor.withoutOnly("DELETE FROM ONLY s.`Order`"));
		assertEquals("SELECT 1", OpenGaussMigrationModelExecutor.withoutOnly("SELECT 1"));
	}
}
