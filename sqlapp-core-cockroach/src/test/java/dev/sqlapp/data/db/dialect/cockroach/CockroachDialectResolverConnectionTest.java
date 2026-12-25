/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.cockroach.resolver.CockroachDialectResolver;

/**
 * The resolver reads the release from the crdb_version session parameter of
 * the PostgreSQL JDBC driver and queries version() only for other drivers.
 */
class CockroachDialectResolverConnectionTest {
	private static final String BANNER = "CockroachDB CCL v25.4.0 (x86_64-pc-linux-gnu, built 2025/10/28)";
	private final List<String> queries = new ArrayList<>();

	@Test
	void resolvesFromTheReportedParameterWithoutAQuery() throws Exception {
		var dialect = new CockroachDialectResolver().resolveDatabaseMetaData(metadata(pgjdbc(BANNER), "13.0.0"));
		assertInstanceOf(CockroachDB.class, dialect);
		assertEquals("CockroachDB",
				dialect.getRecordedProductVersionInfo(new dev.sqlapp.data.schemas.ProductVersionInfo()
						.setName("PostgreSQL").setMajorVersion(13).setMinorVersion(0)).getName());
		assertEquals(List.of(), queries);
	}

	@Test
	void doesNotQueryAPostgresServerThatDoesNotReportIt() throws Exception {
		assertNull(new CockroachDialectResolver().resolveDatabaseMetaData(metadata(pgjdbc(null), "13.0.0")));
		assertNull(new CockroachDialectResolver().resolveDatabaseMetaData(metadata(pgjdbc(null), "17.9")));
		assertEquals(List.of(), queries);
	}

	@Test
	void rejectsAnUnrecognizedReportedBanner() throws Exception {
		assertThrows(IllegalArgumentException.class, () -> new CockroachDialectResolver()
				.resolveDatabaseMetaData(metadata(pgjdbc("CockroachDB CCL unknown"), "13.0.0")));
	}

	@Test
	void queriesVersionForAnotherDriver() throws Exception {
		assertInstanceOf(CockroachDB.class,
				new CockroachDialectResolver().resolveDatabaseMetaData(metadata(otherDriver(BANNER), "13.0.0")));
		assertNull(new CockroachDialectResolver()
				.resolveDatabaseMetaData(metadata(otherDriver("PostgreSQL 13.0 on x86_64"), "13.0")));
		assertEquals(List.of("SELECT version()", "SELECT version()"), queries);
	}

	private Connection pgjdbc(String crdbVersion) throws Exception {
		Class<?> pg = Class.forName("org.postgresql.PGConnection");
		return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Connection.class, pg },
				(proxy, method, args) -> switch (method.getName()) {
				case "isWrapperFor" -> ((Class<?>) args[0]).isInstance(proxy);
				case "unwrap" -> proxy;
				case "getParameterStatus" -> CockroachDialectResolver.CRDB_VERSION.equals(args[0]) ? crdbVersion : null;
				default -> throw new UnsupportedOperationException(method.getName());
				});
	}

	private Connection otherDriver(String version) {
		return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Connection.class },
				(proxy, method, args) -> switch (method.getName()) {
				case "isWrapperFor" -> false;
				case "createStatement" -> statement(version);
				default -> throw new UnsupportedOperationException(method.getName());
				});
	}

	private Statement statement(String version) {
		return (Statement) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Statement.class },
				(proxy, method, args) -> switch (method.getName()) {
				case "executeQuery" -> {
					queries.add((String) args[0]);
					yield rows(version);
				}
				case "close" -> null;
				default -> throw new UnsupportedOperationException(method.getName());
				});
	}

	private ResultSet rows(String version) {
		boolean[] read = { false };
		return (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { ResultSet.class },
				(proxy, method, args) -> switch (method.getName()) {
				case "next" -> {
					boolean next = !read[0];
					read[0] = true;
					yield next;
				}
				case "getString" -> version;
				case "close" -> null;
				default -> throw new UnsupportedOperationException(method.getName());
				});
	}

	private DatabaseMetaData metadata(Connection connection, String version) {
		return (DatabaseMetaData) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { DatabaseMetaData.class }, (proxy, method, args) -> switch (method.getName()) {
				case "getDatabaseProductName" -> "PostgreSQL";
				case "getDatabaseProductVersion" -> version;
				case "getConnection" -> connection;
				default -> throw new UnsupportedOperationException(method.getName());
				});
	}
}
