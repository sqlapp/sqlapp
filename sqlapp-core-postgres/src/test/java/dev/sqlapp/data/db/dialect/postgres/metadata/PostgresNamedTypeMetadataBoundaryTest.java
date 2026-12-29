/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.metadata;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.TypeColumn;
import dev.sqlapp.data.schemas.TypeStructure;

class PostgresNamedTypeMetadataBoundaryTest {

	private static final List<String> COLUMNS = List.of("catalog_name", "nspname", "relname", "relkind", "attname",
			"typname", "atttypid", "type_name", "attnotnull", "atttypmod", "attndims", "attlen", "attnum", "remarks",
			"adsrc", "description", "typbasetype", "typtype", "declared_type_schema", "element_type_schema",
			"element_type_name", "element_typtype", "element_relkind", "is_array_type", "sequence_name", "max_length",
			"numeric_precision", "numeric_scale", "datetime_scale", "interval_scale", "interval_type_name",
			"attidentity", "attgenerated");

	private static Connection mockQueryCountingConnection(final int rowCount, final AtomicInteger queryCount,
			final SQLException failWith) {
		final ResultSetMetaData rsmd = (ResultSetMetaData) Proxy.newProxyInstance(
				ResultSetMetaData.class.getClassLoader(), new Class<?>[] { ResultSetMetaData.class },
				(proxy, method, args) -> switch (method.getName()) {
				case "getColumnCount" -> COLUMNS.size();
				case "getColumnLabel", "getColumnName" -> COLUMNS.get(((Integer) args[0]) - 1);
				default -> method.getReturnType() == int.class ? 0 : method.getReturnType() == boolean.class ? false : null;
				});
		final java.sql.DatabaseMetaData meta = (java.sql.DatabaseMetaData) Proxy.newProxyInstance(
				java.sql.DatabaseMetaData.class.getClassLoader(),
				new Class<?>[] { java.sql.DatabaseMetaData.class }, (proxy, method, args) -> switch (method.getName()) {
				case "getDatabaseProductName" -> "PostgreSQL";
				case "getDatabaseProductVersion" -> "18.0";
				case "getDatabaseMajorVersion" -> 18;
				case "getDatabaseMinorVersion" -> 0;
				default -> method.getReturnType() == int.class ? 0
						: method.getReturnType() == boolean.class ? false : null;
				});
		return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> switch (method.getName()) {
				case "getMetaData" -> meta;
				case "prepareStatement" -> (PreparedStatement) Proxy.newProxyInstance(
						PreparedStatement.class.getClassLoader(), new Class<?>[] { PreparedStatement.class },
						(ps, m, a) -> switch (m.getName()) {
						case "executeQuery" -> {
							queryCount.incrementAndGet();
							if (failWith != null) {
								throw failWith;
							}
							final AtomicInteger idx = new AtomicInteger(-1);
							yield (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(),
									new Class<?>[] { ResultSet.class }, (rs, rm, ra) -> switch (rm.getName()) {
									case "next" -> idx.incrementAndGet() < rowCount;
									case "getMetaData" -> rsmd;
									case "getString" -> rowString(idx.get(), String.valueOf(ra[0]));
									case "getInt" -> rowInt(String.valueOf(ra[0]));
									case "getLong" -> 0L;
									case "getBoolean" -> false;
									case "getObject" -> rowString(idx.get(), String.valueOf(ra[0]));
									case "wasNull" -> false;
									case "isClosed" -> false;
									default -> rm.getReturnType() == boolean.class ? false
											: rm.getReturnType() == int.class ? 0 : null;
									});
						}
						default -> m.getReturnType() == boolean.class ? false
								: m.getReturnType() == int.class ? 0 : null;
						});
				default -> method.getReturnType() == boolean.class ? false
						: method.getReturnType() == int.class ? 0 : null;
				});
	}

	private static String rowString(final int row, final String col) {
		return switch (col) {
		case "catalog_name" -> "app";
		case "nspname", "declared_type_schema", "element_type_schema" -> "sales";
		case "relname" -> "t_" + (row / 4);
		case "relkind", "element_relkind" -> "c";
		case "attname" -> "c_" + row;
		case "typname", "element_type_name" -> "addr_" + row;
		case "atttypid" -> String.valueOf(16000 + row);
		case "type_name" -> "sales.addr_" + row;
		case "typtype", "element_typtype" -> "c";
		default -> null;
		};
	}

	private static int rowInt(final String col) {
		return "is_array_type".equals(col) ? 0 : 0;
	}

	@Test
	void columnAndTypeColumnReadersIssueConstantQueryCountRegardlessOfRowCount() {
		final var dialect = DialectResolver.getInstance().getDialect("postgres", 18, 0);
		final var pvi = new ProductVersionInfo().setMajorVersion(18).setMinorVersion(0);

		final AtomicInteger colQueries1 = new AtomicInteger();
		final var colReader = new Postgres180ColumnReader(dialect);
		colReader.setReaderOptions(new dev.sqlapp.data.db.metadata.ReaderOptions());
		final List<Column> cols1 = colReader.doGetAll(mockQueryCountingConnection(1, colQueries1, null),
				new dev.sqlapp.data.parameter.ParametersContext(), pvi);
		assertEquals(1, cols1.size());
		assertTrue(colQueries1.get() <= 2, "Expected bounded constant queries: " + colQueries1.get());
		assertEquals(TypeStructure.namedType("addr_0"), cols1.getFirst().getTypeStructure());

		final AtomicInteger colQueries20 = new AtomicInteger();
		final List<Column> cols20 = colReader.doGetAll(mockQueryCountingConnection(20, colQueries20, null),
				new dev.sqlapp.data.parameter.ParametersContext(), pvi);
		assertEquals(20, cols20.size());
		assertEquals(colQueries1.get(), colQueries20.get(),
				"Query count must stay constant as column count grows (1 vs 20)");

		final AtomicInteger typeColQueries20 = new AtomicInteger();
		final var typeColReader = new PostgresTypeColumnReader(dialect);
		typeColReader.setReaderOptions(new dev.sqlapp.data.db.metadata.ReaderOptions());
		final List<TypeColumn> typeCols20 = typeColReader.doGetAll(
				mockQueryCountingConnection(20, typeColQueries20, null),
				new dev.sqlapp.data.parameter.ParametersContext(), pvi);
		assertEquals(20, typeCols20.size());
		assertEquals(1, typeColQueries20.get(), "Query count must stay constant (1) as type attribute count grows");
	}

	@Test
	void deniedCatalogAccessDoesNotSilentlyReturnEmptyCollection() {
		final var dialect = DialectResolver.getInstance().getDialect("postgres", 18, 0);
		final var pvi = new ProductVersionInfo().setMajorVersion(18).setMinorVersion(0);
		final var reader = new Postgres180ColumnReader(dialect);
		reader.setReaderOptions(new dev.sqlapp.data.db.metadata.ReaderOptions());
		final Connection denied = mockQueryCountingConnection(0, new AtomicInteger(),
				new SQLException("permission denied for table pg_type", "42501"));
		assertThrows(RuntimeException.class,
				() -> reader.doGetAll(denied, new dev.sqlapp.data.parameter.ParametersContext(), pvi));
	}

	@Test
	void allColumnQueryVersionsExposeNamedTypeCatalogFieldsAndFallbackHandlesLegacyResultSets() throws Exception {
		for (final String sqlFile : List.of("columns.sql", "columns100.sql", "columns120.sql", "columns180.sql")) {
			try (var in = PostgresColumnReader.class.getResourceAsStream(sqlFile)) {
				assertNotNull(in, "Missing SQL resource: " + sqlFile);
				final String sql = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
				for (final String col : List.of("declared_type_schema", "element_type_schema", "element_type_name",
						"element_typtype", "element_relkind", "is_array_type")) {
					assertTrue(sql.contains(col), sqlFile + " missing " + col);
				}
			}
		}

		// Legacy / derived-dialect ResultSet without the new columns must degrade cleanly to native-only
		final var dialect = DialectResolver.getInstance().getDialect("postgres", 18, 0);
		final Map<String, Object> legacyRow = Map.of("nspname", "public", "attname", "x", "typname", "int4",
				"attndims", 0, "attnotnull", false);
		final ResultSet legacyRs = (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(),
				new Class<?>[] { ResultSet.class }, (proxy, method, args) -> switch (method.getName()) {
				case "getString" -> {
					final String key = String.valueOf(args[0]);
					if (!legacyRow.containsKey(key) && key.startsWith("declared_") || key.startsWith("element_")
							|| key.equals("is_array_type")) {
						throw new SQLException("Column not found: " + key);
					}
					final Object v = legacyRow.get(key);
					yield v == null ? null : v.toString();
				}
				case "getInt" -> {
					final String key = String.valueOf(args[0]);
					if ("is_array_type".equals(key)) {
						throw new SQLException("Column not found: " + key);
					}
					final Object v = legacyRow.get(key);
					yield v instanceof Number n ? n.intValue() : 0;
				}
				case "getLong" -> 0L;
				case "getBoolean" -> false;
				case "wasNull" -> false;
				default -> null;
				});
		final Column col = new Column();
		PostgresUtils.setColumnMetadata(legacyRs, dialect, col);
		assertEquals(DataType.INT, col.getDataType());
		assertNull(col.getTypeStructure());
		assertNull(col.getDomainName());
	}
}
