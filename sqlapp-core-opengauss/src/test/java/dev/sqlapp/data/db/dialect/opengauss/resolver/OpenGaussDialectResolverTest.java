/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.resolver;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.opengauss.OpenGauss;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussA;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussB;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussSqlCompatibility;
import dev.sqlapp.data.db.dialect.postgres.Postgres170;
import dev.sqlapp.data.db.dialect.postgres.Postgres92;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;

class OpenGaussDialectResolverTest {
	private static final String BANNER = "(openGauss 7.0.0-RC3 build 01b7e318) compiled at 2026-03-25 18:12:24 "
			+ "commit 0 last mr 9114  on x86_64-unknown-linux-gnu, compiled by g++ (GCC) 10.3.0, 64-bit";
	private static final String OPTION = OpenGaussSqlCompatibility.OPTION_NAME;

	private final List<String> queries = new ArrayList<>();
	/** The number of dolphin extensions the mocked server reports. */
	private String dolphins = "1";

	private static <T> T proxy(Class<T> type, InvocationHandler handler) {
		return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
	}

	private static ResultSet single(String value) {
		boolean[] read = { false };
		return proxy(ResultSet.class, (p, method, args) -> switch (method.getName()) {
		case "next" -> {
			boolean first = !read[0];
			read[0] = true;
			yield first;
		}
		case "getString" -> value;
		case "close" -> null;
		default -> throw new UnsupportedOperationException(method.getName());
		});
	}

	/**
	 * @param banner null for no connection
	 * @param mode   sql_compatibility, or null when the server has no such
	 *               parameter (PostgreSQL)
	 */
	private DatabaseMetaData metadata(String name, String version, String banner, String mode) {
		Statement statement = proxy(Statement.class, (p, method, args) -> switch (method.getName()) {
		case "executeQuery" -> {
			String sql = (String) args[0];
			queries.add(sql);
			if (sql.contains("pg_extension")) {
				yield single(dolphins);
			}
			if (sql.startsWith("SHOW")) {
				if (mode == null) {
					throw new java.sql.SQLException("unrecognized configuration parameter");
				}
				yield single(mode);
			}
			yield single(banner);
		}
		case "close" -> null;
		default -> throw new UnsupportedOperationException(method.getName());
		});
		Connection connection = banner == null ? null
				: proxy(Connection.class, (p, method, args) -> switch (method.getName()) {
				case "createStatement" -> statement;
				default -> throw new UnsupportedOperationException(method.getName());
				});
		return proxy(DatabaseMetaData.class, (p, method, args) -> switch (method.getName()) {
		case "getDatabaseProductName" -> name;
		case "getDatabaseProductVersion" -> version;
		case "getDatabaseMajorVersion" -> Integer.parseInt(version.split("\\.")[0]);
		case "getDatabaseMinorVersion" -> Integer.parseInt(version.split("\\.")[1]);
		case "getConnection" -> connection;
		default -> throw new UnsupportedOperationException(method.getName());
		});
	}

	@Test
	void identifiesTheReleaseAndModeOfA92Server() {
		var pg = assertInstanceOf(OpenGauss.class, new OpenGaussDialectResolver()
				.resolveDatabaseMetaData(metadata("PostgreSQL", "9.2.4", BANNER, "PG")));
		assertFalse(pg instanceof OpenGaussA);
		assertEquals(OpenGaussSqlCompatibility.PG, pg.getSqlCompatibility());
		assertEquals(List.of(7, 0, 0), List.of(pg.getReleaseMajor(), pg.getReleaseMinor(), pg.getReleaseRevision()));
		assertEquals(List.of("SELECT pg_catalog.version()", "SHOW sql_compatibility"), queries);
		assertInstanceOf(OpenGaussA.class,
				DialectResolver.getInstance().getDialect(metadata("PostgreSQL", "9.2.4", BANNER, "A")));
		assertSame(pg, DialectResolver.getInstance().getDialect("openGauss", 7, 0, 0));
	}

	@Test
	void verificationReadsUseRepeatableReadBecauseSerializableIsAnAlias() {
		var pg = new OpenGauss(7, 0, 0);
		assertFalse(pg.isSerializableIsolation());
		assertTrue(pg.isRepeatableReadSnapshotIsolation());
		assertTrue(DialectResolver.getInstance().getDialect("PostgreSQL", 17, 0, 0).isSerializableIsolation());
	}

	@Test
	void teradataModeUsesThePostgresqlBehavior() {
		for (String mode : List.of("C")) {
			var dialect = assertInstanceOf(OpenGauss.class, new OpenGaussDialectResolver()
					.resolveDatabaseMetaData(metadata("PostgreSQL", "9.2.4", BANNER, mode)));
			assertFalse(dialect instanceof OpenGaussA, mode);
			assertEquals(OpenGaussSqlCompatibility.valueOf(mode), dialect.getSqlCompatibility());
			assertTrue(dialect.getSqlCompatibility().isPostgresCompatible());
			assertFalse(dialect.getDefaultExpressionSupport().emptyStringIsNull(), mode);
			assertEquals(Map.of(OPTION, mode), dialect.getDialectOptions());
			assertTrue(dialect.toString().endsWith("(" + mode + ")"), dialect.toString());
			// The mode is part of the identity, so Schema XML resolves back to it.
			var pg = OpenGaussDialectResolver.dialect(7, 0, 0, OpenGaussSqlCompatibility.PG);
			assertNotEquals(pg, dialect);
			assertSame(dialect, DialectResolver.getInstance().applyDialectOptions(pg, Map.of(OPTION, mode)));
		}
		assertFalse(OpenGaussSqlCompatibility.A.isPostgresCompatible());
		assertThrows(IllegalArgumentException.class, () -> new OpenGauss(7, 0, 0, OpenGaussSqlCompatibility.A));
		// SQL Server mode breaks savepoints on 7.0.0-RC3.
		var sqlServerMode = assertThrows(IllegalStateException.class, () -> new OpenGaussDialectResolver()
				.resolveDatabaseMetaData(metadata("PostgreSQL", "9.2.4", BANNER, "D")));
		assertTrue(sqlServerMode.getMessage().contains("D databases"), sqlServerMode.getMessage());
	}

	@Test
	void resolvesAMySqlModeDatabaseThroughDolphin() {
		var b = assertInstanceOf(OpenGaussB.class, new OpenGaussDialectResolver()
				.resolveDatabaseMetaData(metadata("PostgreSQL", "9.2.4", BANNER, "B")));
		assertEquals(OpenGaussSqlCompatibility.B, b.getSqlCompatibility());
		assertFalse(b.getSqlCompatibility().isPostgresCompatible());
		assertTrue(queries.contains("SELECT count(*) FROM pg_catalog.pg_extension WHERE extname = 'dolphin'"),
				queries.toString());
		assertEquals(Map.of(OPTION, "B"), b.getDialectOptions());
		assertTrue(b.toString().endsWith("(B)"), b.toString());
		// Backquoted identifiers; unquoted names are lower case.
		assertEquals("`Order`", b.quote("Order"));
		assertEquals("plain", b.quote("plain"));
		assertEquals("`key`", b.quote("key"));
		assertFalse(b.getDefaultExpressionSupport().pipesConcatenate());
		assertThrows(IllegalArgumentException.class, () -> new OpenGauss(7, 0, 0, OpenGaussSqlCompatibility.B));
	}

	@Test
	void rejectsUnverifiedModesAndAMismatchingOption() {
		var resolver = new OpenGaussDialectResolver();
		// A B database is read with dolphin's MySQL syntax; without dolphin it is rejected.
		dolphins = "0";
		var mysqlMode = assertThrows(IllegalStateException.class,
				() -> resolver.resolveDatabaseMetaData(metadata("PostgreSQL", "9.2.4", BANNER, "B")));
		assertTrue(mysqlMode.getMessage().contains("dolphin"), mysqlMode.getMessage());
		dolphins = "1";
		assertThrows(IllegalStateException.class, () -> resolver
				.resolveDatabaseMetaData(metadata("PostgreSQL", "9.2.4", BANNER, "PG"), Map.of(OPTION, "A")));
		assertInstanceOf(OpenGaussA.class, DialectResolver.getInstance()
				.getDialect(metadata("PostgreSQL", "9.2.4", BANNER, "A"), Map.of(OPTION, "a")));
		assertThrows(IllegalArgumentException.class, () -> resolver
				.resolveDatabaseMetaData(metadata("PostgreSQL", "9.2.4", BANNER, "A"), Map.of("other", "x")));
	}

	@Test
	void leavesOrdinaryPostgresqlToThePostgresResolver() {
		// No connection: a query would fail.
		assertNull(new OpenGaussDialectResolver().resolveDatabaseMetaData(metadata("PostgreSQL", "17.9", null, null)));
		assertNull(new OpenGaussDialectResolver().resolveDatabaseMetaData(metadata("Oracle", "9.2.0", null, null)));
		assertEquals(Postgres170.class,
				DialectResolver.getInstance().getDialect(metadata("PostgreSQL", "17.9", null, null)).getClass());
		assertTrue(queries.isEmpty());
		String postgres92 = "PostgreSQL 9.2.24 on x86_64-unknown-linux-gnu, compiled by gcc 4.8.5, 64-bit";
		// SHOW sql_compatibility would fail on PostgreSQL and abort a transaction.
		assertNull(new OpenGaussDialectResolver()
				.resolveDatabaseMetaData(metadata("PostgreSQL", "9.2.24", postgres92, null)));
		assertEquals(List.of("SELECT pg_catalog.version()"), queries);
		assertEquals(Postgres92.class, DialectResolver.getInstance()
				.getDialect(metadata("PostgreSQL", "9.2.24", postgres92, null)).getClass());
	}

	@Test
	void requiresABannerWhenTheDriverNamesTheProduct() {
		assertInstanceOf(OpenGauss.class,
				new OpenGaussDialectResolver().resolveDatabaseMetaData(metadata("openGauss", "9.2.4", BANNER, "PG")));
		assertThrows(IllegalStateException.class, () -> new OpenGaussDialectResolver()
				.resolveDatabaseMetaData(metadata("openGauss", "9.2.4", "PostgreSQL 9.2.4", "PG")));
		assertThrows(IllegalStateException.class, () -> new OpenGaussDialectResolver()
				.resolveDatabaseMetaData(metadata("PostgreSQL", "9.2.4", null, null)));
	}

	@Test
	void resolvesExplicitReleasesAndModesOffline() {
		Dialect pg = DialectResolver.getInstance().getDialect("openGauss", 5, 0, null);
		assertEquals(OpenGauss.class, pg.getClass());
		Dialect a = DialectResolver.getInstance().getDialect("openGauss", 5, 0, null, Map.of(OPTION, "A"));
		assertEquals(OpenGaussA.class, a.getClass());
		assertNotEquals(pg, a);
		assertNotEquals(pg, DialectResolver.getInstance().getDialect("openGauss", 7, 0, null));
		assertSame(pg, DialectResolver.getInstance().applyDialectOptions(a, Map.of(OPTION, "PG")));
		assertEquals(OpenGaussB.class,
				DialectResolver.getInstance().getDialect("openGauss", 7, 0, null, Map.of(OPTION, "B")).getClass());
		assertThrows(IllegalArgumentException.class,
				() -> DialectResolver.getInstance().getDialect("openGauss", 5, 0, null, Map.of(OPTION, "D")));
		assertThrows(IllegalArgumentException.class,
				() -> new OpenGaussDialectResolver().getDialect("openGauss", 3, 1, null));
		assertThrows(IllegalArgumentException.class, () -> new OpenGaussDialectResolver()
				.resolveDatabaseMetaData(metadata("PostgreSQL", "9.2.4", "(openGauss 3.1.0 build abc) compiled", "PG")));
	}

	@Test
	void recordsTheOpenGaussIdentitySoSchemaXmlResolvesBack() throws Exception {
		OpenGauss a = OpenGaussDialectResolver.dialect(7, 0, 0, OpenGaussSqlCompatibility.A);
		ProductVersionInfo recorded = a.getRecordedProductVersionInfo(
				new ProductVersionInfo().setName("PostgreSQL").setMajorVersion(9).setMinorVersion(2).setRevision(4));
		assertEquals(List.of("openGauss", 7, 0, 0), List.of(recorded.getName(), recorded.getMajorVersion(),
				recorded.getMinorVersion(), recorded.getRevision()));
		Schema schema = new Schema("s");
		schema.setProductName(recorded.getName()).setProductMajorVersion(7).setProductMinorVersion(0)
				.setProductRevision(0);
		schema.setDialect(a);
		Schema restored = SchemaUtils.readXml(new StringReader(schema.asXml()));
		assertSame(a, restored.getDialect());
	}

	@Test
	void writesDatesAsPostgresqlDatesInOracleMode() {
		Table table = new Table("t").setSchemaName("s");
		table.getColumns().add("d", c -> c.setDataType(DataType.DATE));
		table.getColumns().add("ds", c -> c.setDataType(DataType.DATE).setArrayDimension(1));
		var a = OpenGaussDialectResolver.dialect(7, 0, 0, OpenGaussSqlCompatibility.A);
		var pg = OpenGaussDialectResolver.dialect(7, 0, 0, OpenGaussSqlCompatibility.PG);
		String oracleMode = a.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).get(0).getSqlText();
		assertTrue(oracleMode.contains("d PG_CATALOG.DATE"), oracleMode);
		assertTrue(oracleMode.contains("ds PG_CATALOG.DATE[]"), oracleMode);
		String pgMode = pg.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).get(0).getSqlText();
		assertTrue(pgMode.contains("d DATE"), pgMode);
		assertTrue(a.getDefaultExpressionSupport().emptyStringIsNull());
		assertTrue(a.getDefaultExpressionSupport().pipesIgnoreNull());
		assertFalse(pg.getDefaultExpressionSupport().emptyStringIsNull());
	}

	@Test
	void readsTheReleaseMajor() {
		assertEquals(7, OpenGaussDialectResolver.releaseMajor(BANNER));
		assertEquals(5, OpenGaussDialectResolver.releaseMajor("(openGauss 5.0.0 build ) compiled at 2023-04-18"));
		assertEquals(6, OpenGaussDialectResolver.releaseMajor("(openGauss-lite 6.0.0 build x) compiled"));
		assertNull(OpenGaussDialectResolver.releaseMajor("(MogDB 5.0.6 build x) compiled"));
		assertNull(OpenGaussDialectResolver.releaseMajor(null));
	}
}
