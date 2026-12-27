/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mysql.MySql570;
import dev.sqlapp.data.db.dialect.mysql.MySql8019;
import dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.bulk.OceanBaseMySqlBulkUpsertExecutor;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.bulk.OceanBaseMySqlGeneratedKeyCounterProvider;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.bulk.OceanBaseMySqlSetBasedMigrationSnapshotExecutor;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.metadata.OceanBaseMySqlCatalogReader;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.model.OceanBaseMySqlMigrationModelExecutor;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.partition.OceanBaseMySqlPartitionApplySupport;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.partition.OceanBaseMySqlPartitionDdlFactory;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.partition.OceanBaseMySqlPartitionInspector;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.purge.OceanBaseMySqlRowPurgeSupport;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.resolver.OceanBaseMySqlDialectResolver;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.slowquery.OceanBaseMySqlSlowQueryReader;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.MaterializedView;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkInsertMethod;
import dev.sqlapp.jdbc.bulk.BulkInsertResolver;
import dev.sqlapp.jdbc.bulk.BulkUpsertResolver;
import dev.sqlapp.jdbc.bulk.GeneratedKeyCounterProvider;
import dev.sqlapp.jdbc.bulk.JdbcBatchBulkInsertExecutor;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotResolver;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;

class OceanBaseMySqlDialectTest {

	@SuppressWarnings("unchecked")
	private static <T> T proxy(final Class<T> type, final java.lang.reflect.InvocationHandler handler) {
		return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler);
	}

	/** Metadata that fails on any call other than the identity getters. */
	private static DatabaseMetaData metadata(final String product, final String version, final int major,
			final int minor) {
		return metadata(product, version, major, minor, null);
	}

	/**
	 * Metadata whose connection only answers the {@code version_comment} query;
	 * {@code comment == null} means no row, {@code "<null>"} a NULL value.
	 */
	private static DatabaseMetaData metadata(final String product, final String version, final int major,
			final int minor, final Connection connection) {
		return proxy(DatabaseMetaData.class, (p, m, a) -> switch (m.getName()) {
		case "getDatabaseProductName" -> product;
		case "getDatabaseProductVersion" -> version;
		case "getDatabaseMajorVersion" -> major;
		case "getDatabaseMinorVersion" -> minor;
		case "getConnection" -> {
			if (connection == null)
				throw new AssertionError("Connection must not be used");
			yield connection;
		}
		default -> throw new AssertionError("Unexpected metadata call: " + m.getName());
		});
	}

	private static Connection connection(final String comment, final List<String> queries,
			final SQLException failure) {
		return proxy(Connection.class, (p, m, a) -> {
			if (!m.getName().equals("createStatement"))
				throw new AssertionError("Connection mutated: " + m.getName());
			return proxy(Statement.class, (s, method, args) -> {
				if (method.getName().equals("close"))
					return null;
				if (!method.getName().equals("executeQuery"))
					throw new AssertionError(method.getName());
				queries.add((String) args[0]);
				if (failure != null)
					throw failure;
				int[] index = { 0 };
				return proxy(ResultSet.class, (r, rm, ra) -> switch (rm.getName()) {
				case "next" -> comment != null && index[0]++ == 0;
				case "getString" -> {
					assertEquals(2, ra[0]);
					yield "<null>".equals(comment) ? null : comment;
				}
				case "close" -> null;
				default -> throw new AssertionError(rm.getName());
				});
			});
		});
	}

	@Test
	void resolvesExplicitNamesByOceanBaseRelease() {
		var resolver = DialectResolver.getInstance();
		for (String alias : List.of("OceanBase MySQL", "oceanbase-mysql", "OceanBase_MySQL")) {
			assertEquals(OceanBaseMySql42.class, resolver.getDialect(alias, 4, 2, null).getClass(), alias);
			assertEquals(OceanBaseMySql43.class, resolver.getDialect(alias, 4, 3, 5).getClass(), alias);
			assertEquals(OceanBaseMySql43.class, resolver.getDialect(alias, 4, 4, null).getClass(), alias);
		}
		var oceanbase = new OceanBaseMySqlDialectResolver();
		for (int[] version : new int[][] { { 3, 2 }, { 4, 0 }, { 4, 1 }, { 5, 7 }, { 8, 0 } }) {
			assertThrows(IllegalArgumentException.class,
					() -> oceanbase.getDialect("OceanBase MySQL", version[0], version[1], null));
		}
		assertNull(oceanbase.getDialect("MySQL", 5, 7, null));
		assertNull(oceanbase.getDialect("OceanBase Oracle", 4, 3, null));
	}

	@Test
	void identifiesFullServerVersionWithoutQueries() {
		var resolver = DialectResolver.getInstance();
		for (String version : List.of("5.7.25-OceanBase_CE-v4.3.5.6", "8.0.30-OceanBase_CE-v4.3.5.1")) {
			assertEquals(OceanBaseMySql43.class, resolver.getDialect(metadata("MySQL", version, 5, 7)).getClass(),
					version);
		}
		assertEquals(OceanBaseMySql42.class,
				resolver.getDialect(metadata("MySQL", "5.7.25-OceanBase-v4.2.1.2", 5, 7)).getClass());
		assertNull(new OceanBaseMySqlDialectResolver()
				.resolveDatabaseMetaData(metadata("MariaDB", "5.7.25-OceanBase_CE-v4.3.5.6", 5, 7)));
	}

	@Test
	void identifiesConnectorJByVersionCommentWithoutPollutingMySqlCache() {
		var queries = new ArrayList<String>();
		var resolver = DialectResolver.getInstance();
		assertInstanceOf(OceanBaseMySql43.class, resolver.getDialect(metadata("MySQL", "5.7.25", 5, 7,
				connection("OceanBase_CE 4.3.5.6 (r106000012026040916-560923b02bdb) (Built Apr  9 2026)", queries,
						null))));
		assertEquals(List.of("SHOW VARIABLES WHERE Variable_name = 'version_comment'"), queries);
		assertEquals(OceanBaseMySql42.class, resolver.getDialect(
				metadata("MySQL", "5.7.25", 5, 7, connection("OceanBase 4.2.1.2 (r1-abc)", queries, null))).getClass());
		assertInstanceOf(MySql570.class, resolver.getDialect("MySQL", 5, 7, null));
		assertFalse(resolver.getDialect("MySQL", 5, 7, null) instanceof OceanBaseMySQL);
	}

	@Test
	void identifiesOceanBaseConnectorJByTenantModeAndRelease() {
		var queries = new ArrayList<String>();
		assertInstanceOf(OceanBaseMySql43.class, DialectResolver.getInstance()
				.getDialect(metadata("OceanBase", "4.3.5.6", 5, 7, connection("MYSQL", queries, null))));
		assertEquals(List.of("SHOW VARIABLES WHERE Variable_name = 'ob_compatibility_mode'"), queries);
		var oceanbase = new OceanBaseMySqlDialectResolver();
		assertEquals(OceanBaseMySql42.class, oceanbase
				.resolveDatabaseMetaData(metadata("OceanBase", "4.2.1.2", 5, 7, connection("mysql", queries, null)))
				.getClass());
		// Oracle-mode tenants and servers without the variable are not MySQL mode.
		assertNull(oceanbase
				.resolveDatabaseMetaData(metadata("OceanBase", "4.3.5.6", 5, 7, connection("ORACLE", queries, null))));
		assertNull(oceanbase.resolveDatabaseMetaData(metadata("OceanBase", "4.3.5.6", 5, 7,
				connection("ORACLE", queries, new SQLException("ORA-00900: You have an error in your SQL syntax", "42000", 900)))));
		assertNull(
				oceanbase.resolveDatabaseMetaData(metadata("OceanBase", "4.3.5.6", 5, 7, connection(null, queries, null))));
		for (String version : new String[] { "3.2.4.1", "4.1.0.0", "5.0.0.0" }) {
			var failure = assertThrows(IllegalStateException.class, () -> oceanbase
					.resolveDatabaseMetaData(metadata("OceanBase", version, 5, 7, connection("MYSQL", queries, null))));
			assertTrue(failure.getMessage().contains(version), failure.getMessage());
		}
		assertThrows(IllegalStateException.class, () -> oceanbase
				.resolveDatabaseMetaData(metadata("OceanBase", "unknown", 5, 7, connection("MYSQL", queries, null))));
		assertThrows(IllegalStateException.class, () -> oceanbase.resolveDatabaseMetaData(
				metadata("OceanBase", "4.3.5.6", 5, 7, connection("MYSQL", queries, new SQLException("down")))));
	}

	@Test
	void fallsBackToMySqlForOtherServers() {
		var resolver = new OceanBaseMySqlDialectResolver();
		for (String comment : new String[] { "MySQL Community Server - GPL", null, "<null>", "" }) {
			var queries = new ArrayList<String>();
			assertNull(resolver.resolveDatabaseMetaData(metadata("MySQL", "8.0.36", 8, 0,
					connection(comment, queries, null))), String.valueOf(comment));
			assertEquals(1, queries.size());
		}
		assertNull(resolver.resolveDatabaseMetaData(metadata("PostgreSQL", "16.2", 16, 2)));
	}

	@Test
	void rejectsUnsupportedOrUnrecognizedReleases() {
		var resolver = new OceanBaseMySqlDialectResolver();
		for (String version : List.of("5.7.25-OceanBase-v3.2.4.1", "5.7.25-OceanBase_CE-v4.1.0.2",
				"5.7.25-OceanBase_CE-v5.0.0.0")) {
			var failure = assertThrows(IllegalStateException.class,
					() -> resolver.resolveDatabaseMetaData(metadata("MySQL", version, 5, 7)), version);
			assertTrue(failure.getMessage().contains(version), failure.getMessage());
		}
		for (String comment : List.of("OceanBase 3.2.4.1 (r1)", "OceanBase_CE 4.1.0.2 (r1)", "OceanBase_CE dev")) {
			var failure = assertThrows(IllegalStateException.class, () -> resolver.resolveDatabaseMetaData(
					metadata("MySQL", "5.7.25", 5, 7, connection(comment, new ArrayList<>(), null))), comment);
			assertTrue(failure.getMessage().contains(comment), failure.getMessage());
		}
	}

	@Test
	void propagatesFailuresAndRejectsMissingConnection() {
		var resolver = new OceanBaseMySqlDialectResolver();
		var cause = new SQLException("denied");
		assertSame(cause, assertThrows(IllegalStateException.class, () -> resolver.resolveDatabaseMetaData(
				metadata("MySQL", "5.7.25", 5, 7, connection(null, new ArrayList<>(), cause)))).getCause());
		var closed = new SQLException("closed");
		DatabaseMetaData broken = proxy(DatabaseMetaData.class, (p, m, a) -> {
			throw closed;
		});
		assertSame(closed,
				assertThrows(IllegalStateException.class, () -> resolver.resolveDatabaseMetaData(broken)).getCause());
		DatabaseMetaData offline = proxy(DatabaseMetaData.class, (p, m, a) -> switch (m.getName()) {
		case "getDatabaseProductName" -> "MySQL";
		case "getDatabaseProductVersion" -> "5.7.25";
		case "getConnection" -> null;
		default -> throw new AssertionError(m.getName());
		});
		assertThrows(IllegalStateException.class, () -> resolver.resolveDatabaseMetaData(offline));
	}

	@Test
	void appliesTinyIntMappingOption() {
		var resolver = new OceanBaseMySqlDialectResolver();
		Dialect base = resolver.getDialect("OceanBase MySQL", 4, 3, null);
		assertSame(base, resolver.applyDialectOptions(base, Map.of()));
		Dialect numeric = resolver.applyDialectOptions(base, Map.of(MySqlTinyInt1Mapping.OPTION_NAME, "numeric"));
		assertInstanceOf(OceanBaseMySql43.class, numeric);
		assertNotEquals(base, numeric);
		assertSame(numeric, resolver.applyDialectOptions(numeric, Map.of(MySqlTinyInt1Mapping.OPTION_NAME, "numeric")));
		// The option keeps the release: 4.2 stays 4.2.
		Dialect release42 = resolver.applyDialectOptions(resolver.getDialect("OceanBase MySQL", 4, 2, null),
				Map.of(MySqlTinyInt1Mapping.OPTION_NAME, "numeric"));
		assertEquals(OceanBaseMySql42.class, release42.getClass());
		assertEquals(release42, new OceanBaseMySql42(MySqlTinyInt1Mapping.NUMERIC));
		assertThrows(IllegalArgumentException.class, () -> resolver
				.applyDialectOptions(DialectResolver.getInstance().getDialect("MySQL", 8, 0, null),
						Map.of(MySqlTinyInt1Mapping.OPTION_NAME, "numeric")));
	}

	@Test
	void inheritsMySqlDdlAndBulkServicesWithOwnIdentity() {
		Dialect dialect = new OceanBaseMySql43();
		assertInstanceOf(MySql8019.class, dialect);
		assertEquals("OceanBase MySQL", dialect.getProductName());
		assertEquals("oceanbase-mysql", dialect.getSimpleName());
		assertNotNull(dialect.getCatalogReader());
		assertInstanceOf(OceanBaseMySqlCatalogReader.class, dialect.getCatalogReader());
		// LOAD DATA cannot run its SET clause on OceanBase: AUTO uses JDBC batches, NATIVE fails.
		assertInstanceOf(JdbcBatchBulkInsertExecutor.class,
				BulkInsertResolver.resolve(dialect, BulkInsertMethod.AUTO));
		assertThrows(IllegalArgumentException.class, () -> BulkInsertResolver.resolve(dialect));
		assertInstanceOf(OceanBaseMySqlBulkUpsertExecutor.class, BulkUpsertResolver.resolve(dialect));
		var snapshot = assertInstanceOf(OceanBaseMySqlSetBasedMigrationSnapshotExecutor.class,
				SetBasedMigrationSnapshotResolver.resolve(dialect));
		assertFalse(snapshot.supportsCallerTransactionAtomicity());
		Table table = new Table("Order");
		table.getColumns().add("Id", c -> c.setDataType(DataType.INT));
		table.setPrimaryKey("pk", table.getColumns().get("Id"));
		String sql = dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).getFirst().getSqlText();
		assertTrue(sql.contains("CREATE TABLE") && sql.contains("`Order`") && sql.contains("`Id`"), sql);
	}

	@Test
	void wiresOceanBaseMaintenanceAndResolvesOwnTransformExecutor() {
		Dialect dialect = new OceanBaseMySql43();
		assertInstanceOf(OceanBaseMySqlPartitionDdlFactory.class, dialect.createPartitionDdlFactory());
		assertInstanceOf(OceanBaseMySqlPartitionInspector.class, dialect.createPartitionInspector());
		assertInstanceOf(OceanBaseMySqlPartitionApplySupport.class, dialect.createPartitionApplySupport());
		assertInstanceOf(OceanBaseMySqlPartitionApplySupport.class, dialect.createMaintenanceSessionSupport());
		assertInstanceOf(OceanBaseMySqlRowPurgeSupport.class, dialect.createRowPurgeSupport());
		assertInstanceOf(OceanBaseMySqlSlowQueryReader.class, dialect.createSlowQueryReader());
		var counter = assertInstanceOf(OceanBaseMySqlGeneratedKeyCounterProvider.class,
				GeneratedKeyCounterProvider.find(dialect).orElseThrow());
		assertTrue(counter.supportsSequences(dialect));
		var executor = assertInstanceOf(OceanBaseMySqlMigrationModelExecutor.class,
				MigrationModelExecutorResolver.find(dialect).orElseThrow());
		assertTrue(executor.supportsTreeSteps());
		assertNotNull(dialect.getCatalogReader().getSchemaReader().getMaterializedViewReader());
		var materializedView = new MaterializedView("mv_sales").setStatement("SELECT 1 AS id");
		materializedView.getSpecifics().put("REFRESH_METHOD", "COMPLETE");
		materializedView.getSpecifics().put("REFRESH_MODE", "DEMAND");
		String materializedViewSql = dialect.createSqlFactoryRegistry().createSql(materializedView, SqlType.CREATE).getFirst().getSqlText();
		assertTrue(materializedViewSql.contains("CREATE MATERIALIZED VIEW mv_sales") && materializedViewSql.contains("REFRESH COMPLETE ON DEMAND"),
				materializedViewSql);
		String roleSql = dialect.createSqlFactoryRegistry().createSql(new Role("'app_role'@'%'"), SqlType.CREATE)
				.getFirst().getSqlText();
		assertTrue(roleSql.contains("CREATE ROLE"), roleSql);
		assertInstanceOf(dev.sqlapp.data.db.dialect.mysql.model.MySqlMigrationModelExecutor.class,
				MigrationModelExecutorResolver.find(new MySql8019(() -> null) {
					private static final long serialVersionUID = 1L;
				}).orElseThrow());
	}

	@Test
	void release42RefusesInvisibleColumnsAndTemporaryTableServices() {
		Dialect dialect = new OceanBaseMySql42();
		assertInstanceOf(OceanBaseMySqlPartitionDdlFactory.class, dialect.createPartitionDdlFactory());
		assertInstanceOf(OceanBaseMySqlPartitionApplySupport.class, dialect.createMaintenanceSessionSupport());
		assertInstanceOf(OceanBaseMySqlRowPurgeSupport.class, dialect.createRowPurgeSupport());
		assertTrue(dialect.supportsSequence());
		assertNull(dialect.getCatalogReader().getSchemaReader().getMaterializedViewReader());
		var materializedView42 = new MaterializedView("mv_sales").setStatement("SELECT 1 AS id");
		assertThrows(IllegalArgumentException.class,
				() -> dialect.createSqlFactoryRegistry().createSql(materializedView42, SqlType.CREATE));
		// No MySQL-compatible temporary tables: neither the staging upsert, SCD2 snapshot nor Transform applies.
		assertTrue(BulkUpsertResolver.find(dialect).isEmpty());
		assertTrue(SetBasedMigrationSnapshotResolver.find(dialect).isEmpty());
		assertTrue(MigrationModelExecutorResolver.find(dialect).isEmpty());
		assertInstanceOf(JdbcBatchBulkInsertExecutor.class,
				BulkInsertResolver.resolve(dialect, BulkInsertMethod.AUTO));

		Table table = new Table("t");
		table.getColumns().add("id", c -> c.setDataType(DataType.INT));
		table.getColumns().add("secret", c -> c.setDataType(DataType.INT).setHidden(true));
		table.setPrimaryKey("pk", table.getColumns().get("id"));
		var registry = dialect.createSqlFactoryRegistry();
		var tempCreateError = assertThrows(IllegalArgumentException.class,
				() -> registry.createSql(table, SqlType.CREATE_TEMPORARY));
		assertTrue(tempCreateError.getMessage().contains("OceanBase 4.3"), tempCreateError.getMessage());
		var tempTruncateError = assertThrows(IllegalArgumentException.class,
				() -> registry.createSql(table, SqlType.TRUNCATE_TEMPORARY));
		assertTrue(tempTruncateError.getMessage().contains("OceanBase 4.3"), tempTruncateError.getMessage());
		assertTrue(new OceanBaseMySql43().createSqlFactoryRegistry()
				.createSql(table, SqlType.CREATE_TEMPORARY).getFirst().getSqlText()
				.contains("CREATE TEMPORARY TABLE"));
		var e = assertThrows(IllegalArgumentException.class, () -> registry.createSql(table, SqlType.CREATE));
		assertTrue(e.getMessage().contains("OceanBase 4.3") && e.getMessage().contains("secret"), e.getMessage());
		String sql = new OceanBaseMySql43().createSqlFactoryRegistry().createSql(table, SqlType.CREATE).getFirst()
				.getSqlText();
		assertTrue(sql.contains("secret INT INVISIBLE"), sql);

		table.getColumns().get("secret").setHidden(false);
		assertFalse(registry.createSql(table, SqlType.CREATE).getFirst().getSqlText().contains("INVISIBLE"));
	}
}
