/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.metadata;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.DomainReferenceSemantics;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.TypeColumn;
import dev.sqlapp.data.schemas.TypeStructure;

class Db2NamedTypeMetadataBoundaryTest {

	private static final List<String> COL_NAMES = List.of("SCHEMA_NAME", "TABLE_NAME", "COLUMN_NAME", "DEFAULT_VALUE",
			"NULLS", "IDENTITY", "LENGTH", "SCALE", "COLLATIONNAME", "REMARKS", "TYPENAME", "TYPESCHEMA", "CODEPAGE",
			"LOGGED", "TYPE_METATYPE");

	private static final List<String> TYPE_COL_NAMES = List.of("SCHEMA_NAME", "TYPE_NAME", "COLUMN_NAME", "DATA_TYPE",
			"DATA_TYPE_SCHEMA", "DATA_TYPE_MODULE", "LENGTH", "SCALE", "CODEPAGE", "TYPESTRINGUNITS",
			"STRINGUNITSLENGTH", "COLLATIONSCHEMA", "COLLATIONNAME", "LOGGED", "COMPACT", "ORDINAL", "TYPE_METATYPE");

	private static Connection mockDb2Connection(final List<String> columns, final int rowCount,
			final AtomicInteger queryCount, final SQLException failWith, final boolean typeColumns) {
		final ResultSetMetaData rsmd = (ResultSetMetaData) Proxy.newProxyInstance(
				ResultSetMetaData.class.getClassLoader(), new Class<?>[] { ResultSetMetaData.class },
				(proxy, method, args) -> switch (method.getName()) {
				case "getColumnCount" -> columns.size();
				case "getColumnLabel", "getColumnName" -> columns.get(((Integer) args[0]) - 1);
				default -> method.getReturnType() == int.class ? 0 : method.getReturnType() == boolean.class ? false : null;
				});
		return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, args) -> switch (method.getName()) {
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
									case "getString" -> typeColumns
											? typeColVal(idx.get(), String.valueOf(ra[0]))
											: colVal(idx.get(), String.valueOf(ra[0]));
									case "getLong" -> 0L;
									case "getInt" -> 0;
									case "getObject" -> typeColumns
											? typeColVal(idx.get(), String.valueOf(ra[0]))
											: colVal(idx.get(), String.valueOf(ra[0]));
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

	private static String colVal(final int row, final String col) {
		return switch (col.toUpperCase()) {
		case "SCHEMA_NAME", "TYPESCHEMA" -> "APP";
		case "TABLE_NAME" -> "T_" + (row / 4);
		case "COLUMN_NAME" -> "C_" + row;
		case "NULLS" -> "Y";
		case "IDENTITY" -> "N";
		case "TYPENAME" -> row % 2 == 0 ? "MONEY_T" : "ADDR_ROW";
		case "TYPE_METATYPE" -> row % 2 == 0 ? "T" : "F";
		default -> null;
		};
	}

	private static String typeColVal(final int row, final String col) {
		return switch (col.toUpperCase()) {
		case "SCHEMA_NAME", "DATA_TYPE_SCHEMA" -> "APP";
		case "TYPE_NAME" -> "ROW_" + (row / 4);
		case "COLUMN_NAME" -> "F_" + row;
		case "DATA_TYPE" -> row == 0 ? "MOD_T" : (row % 2 == 0 ? "MONEY_T" : "ADDR_ROW");
		case "DATA_TYPE_MODULE" -> row == 0 ? "MYMOD" : null;
		case "TYPE_METATYPE" -> row == 0 ? "F" : (row % 2 == 0 ? "A" : "R");
		default -> null;
		};
	}

	@Test
	void versionBoundariesAndMetatypeMappingWithConstantQueryCount() {
		final var db2_105 = DialectResolver.getInstance().getDialect("db2", 10, 5);
		final var db2_115 = DialectResolver.getInstance().getDialect("db2", 11, 5);

		// Version boundary: 10.5 uses legacy SQL without SYSCAT.DATATYPES join; 11.1+ uses type_metatype
		assertFalse(new Db2ColumnReader(db2_105).getSqlNode(new ProductVersionInfo()).toString()
				.contains("type_metatype"));
		assertTrue(new Db2ColumnReader(db2_115).getSqlNode(new ProductVersionInfo()).toString()
				.contains("type_metatype"));
		assertFalse(new Db2TypeColumnReader(db2_105).getSqlNode(new ProductVersionInfo()).toString()
				.contains("type_metatype"));
		assertTrue(new Db2TypeColumnReader(db2_115).getSqlNode(new ProductVersionInfo()).toString()
				.contains("type_metatype"));

		// Constant query count (1) for 20 table columns
		final AtomicInteger colQueries = new AtomicInteger();
		final var colReader = new Db2ColumnReader(db2_115);
		colReader.setReaderOptions(new dev.sqlapp.data.db.metadata.ReaderOptions());
		final List<Column> cols = colReader.doGetAll(
				mockDb2Connection(COL_NAMES, 20, colQueries, null, false), new ParametersContext(),
				new ProductVersionInfo());
		assertEquals(20, cols.size());
		assertEquals(1, colQueries.get());
		// row 0: METATYPE=T -> Domain
		assertEquals("MONEY_T", cols.get(0).getDomainName());
		assertNull(cols.get(0).getDomainSchemaName());
		assertEquals(DataType.DOMAIN, cols.get(0).getDataType());
		assertEquals(DomainReferenceSemantics.TYPE_NAME, cols.get(0).getDomainReferenceSemantics());
		// row 1: METATYPE=F -> Type
		assertEquals(TypeStructure.namedType("ADDR_ROW"), cols.get(1).getTypeStructure());
		assertEquals(DataType.OTHER, cols.get(1).getDataType());

		// Constant query count (1) for 20 type attributes, including module-scoped native-only fallback
		final AtomicInteger tcQueries = new AtomicInteger();
		final var tcReader = new Db2TypeColumnReader(db2_115);
		tcReader.setReaderOptions(new dev.sqlapp.data.db.metadata.ReaderOptions());
		final List<TypeColumn> tcs = tcReader.doGetAll(
				mockDb2Connection(TYPE_COL_NAMES, 20, tcQueries, null, true), new ParametersContext(),
				new ProductVersionInfo());
		assertEquals(20, tcs.size());
		assertEquals(1, tcQueries.get());
		// row 0 has DATA_TYPE_MODULE=MYMOD -> must stay native-only
		assertNull(tcs.get(0).getTypeStructure());
		assertNull(tcs.get(0).getDomainName());
		assertEquals("MYMOD", tcs.get(0).getSpecifics().get("DB2_TYPE_MODULE"));
		// row 1: METATYPE=R -> Type; row 2: METATYPE=A -> Domain
		assertEquals(TypeStructure.namedType("ADDR_ROW"), tcs.get(1).getTypeStructure());
		assertEquals("MONEY_T", tcs.get(2).getDomainName());
	}

	@Test
	void deniedCatalogAccessThrowsInsteadOfReturningEmpty() {
		final var db2_115 = DialectResolver.getInstance().getDialect("db2", 11, 5);
		final var reader = new Db2ColumnReader(db2_115);
		reader.setReaderOptions(new dev.sqlapp.data.db.metadata.ReaderOptions());
		final Connection denied = mockDb2Connection(COL_NAMES, 0, new AtomicInteger(),
				new SQLException("SQL0551N not authorized on SYSCAT.DATATYPES", "42501"), false);
		assertThrows(RuntimeException.class,
				() -> reader.doGetAll(denied, new ParametersContext(), new ProductVersionInfo()));
	}
}
