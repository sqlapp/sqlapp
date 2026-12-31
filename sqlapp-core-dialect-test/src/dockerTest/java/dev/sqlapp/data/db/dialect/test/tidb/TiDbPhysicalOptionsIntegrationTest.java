/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.tidb;

import static org.junit.jupiter.api.Assertions.*;
import java.util.Map;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.tidb.TiDB;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.SchemaUtils;

class TiDbPhysicalOptionsIntegrationTest {
	@Test
	void preservesTtlAutoIdCachePreSplitAndPlacementThroughXmlAndDdl() throws Exception {
		String database = TiDbTestServer.createDatabase("ti_physical_");
		String policy = "p_" + database;
		try (var connection = TiDbTestServer.connect(database, null); var statement = connection.createStatement()) {
			statement.execute("CREATE PLACEMENT POLICY " + policy + " VOTERS=1");
			statement.execute("CREATE TABLE auto_ids (id BIGINT AUTO_INCREMENT PRIMARY KEY) AUTO_ID_CACHE=1");
			statement.execute("CREATE TABLE ttl_events (id BIGINT PRIMARY KEY, created DATETIME) "
					+ "TTL=created + INTERVAL 7 DAY TTL_ENABLE='OFF' TTL_JOB_INTERVAL='1h' PLACEMENT POLICY=" + policy);
			statement.execute("CREATE TABLE sharded (id INT) SHARD_ROW_ID_BITS=3 PRE_SPLIT_REGIONS=2");
			var resolver = DialectResolver.getInstance();
			var dialect = resolver.getDialect(connection.getMetaData(), Map.of("tidb.readExtendedTableOptions", "true"));
			var reader = dialect.getCatalogReader().getSchemaReader();
			reader.setSchemaName(database);
			var schema = reader.getAllFull(connection).stream().filter(s -> database.equals(s.getName())).findFirst().orElseThrow();
			assertEquals("1", schema.getTables().get("auto_ids").getSpecifics().get(TiDB.AUTO_ID_CACHE));
			assertEquals("2", schema.getTables().get("sharded").getSpecifics().get(TiDB.PRE_SPLIT_REGIONS));
			var ttl = schema.getTables().get("ttl_events");
			assertEquals("created", ttl.getSpecifics().get(TiDB.TTL_COLUMN));
			assertEquals("7", ttl.getSpecifics().get(TiDB.TTL_INTERVAL));
			assertEquals("OFF", ttl.getSpecifics().get(TiDB.TTL_ENABLE));
			assertEquals(policy, ttl.getSpecifics().get(TiDB.PLACEMENT_POLICY));
			var enabled = ttl.clone();
			enabled.getSpecifics().put(TiDB.TTL_ENABLE, "ON");
			for (var sql : dialect.createSqlFactoryRegistry().createSql(ttl.diff(enabled))) statement.execute(sql.getSqlText());
			for (var sql : dialect.createSqlFactoryRegistry().createSql(enabled.diff(ttl))) statement.execute(sql.getSqlText());
			try (var rows = statement.executeQuery("SHOW CREATE TABLE ttl_events")) {
				assertTrue(rows.next());
				assertTrue(rows.getString(2).contains("TTL_ENABLE='OFF'"));
			}
			var copy = SchemaUtils.<dev.sqlapp.data.schemas.Table>readXml(new java.io.StringReader(ttl.asXml())).setName("ttl_copy");
			for (var sql : dialect.createSqlFactoryRegistry().createSql(copy, SqlType.CREATE)) statement.execute(sql.getSqlText());
			try (var rows = statement.executeQuery("SHOW CREATE TABLE ttl_copy")) {
				assertTrue(rows.next());
				assertTrue(rows.getString(2).contains("TTL_ENABLE='OFF'"));
				assertTrue(rows.getString(2).contains(policy));
			}
			var catalogReader = dialect.getCatalogReader();
			catalogReader.getSchemaReader().setSchemaName(database);
			var catalog = catalogReader.getAllFull(connection).getFirst();
			assertTrue(catalog.getSpecifics().containsKey(TiDB.PLACEMENT_POLICY_PREFIX + policy));
			assertTrue(dialect.createSqlFactoryRegistry().createSql(catalog, SqlType.CREATE).getFirst()
					.getSqlText().startsWith("CREATE PLACEMENT POLICY"));
		} finally {
			TiDbTestServer.dropDatabase(database);
			try (var connection = TiDbTestServer.connect("", null); var statement = connection.createStatement()) {
				statement.execute("DROP PLACEMENT POLICY IF EXISTS " + policy);
			}
		}
	}
}
