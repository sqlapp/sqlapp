/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hirdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hirdb.  If not, see <http://www.gnu.org/licenses/>.
 */
package dev.sqlapp.data.db.dialect.hirdb;

import static org.junit.jupiter.api.Assertions.*;
import static dev.sqlapp.data.db.dialect.hirdb.FakeJdbc.row;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLFeatureNotSupportedException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.ColumnMigration;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.hirdb.metadata.HiRDBTableSpaceReader;
import dev.sqlapp.data.db.metadata.ReaderOptions;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

class HiRDBRemainingIntegrationSupportTest {
	private final HiRDB dialect = (HiRDB) DialectHolder.defaultDialect;
	private final Dialect standard = new Dialect(() -> null) {
	};

	@Test
	void booleanMigrationUsesSmallintAndReportsTheWiderNativeDomain() {
		var source = new Column("FLAG").setDataType(DataType.BOOLEAN).setDefaultValue("TRUE");
		var converted = ColumnMigration.convert(source, standard, dialect);
		var candidate = converted.requireComplete();
		assertEquals(DataType.SMALLINT, candidate.getDataType());
		assertEquals("1", candidate.getDefaultValue());
		assertTrue(converted.diagnostics().stream().anyMatch(d -> d.code().equals("HIRDB_BOOLEAN_AS_SMALLINT")));
		assertEquals(DataType.BOOLEAN, source.getDataType());
		assertEquals("TRUE", source.getDefaultValue());
		assertEquals("0", ColumnMigration.convert(source.clone().setDefaultValue("FALSE"), dialect).requireComplete()
				.getDefaultValue());
		var table = new Table("T");
		table.getColumns().add(source.clone());
		assertThrows(UnsupportedOperationException.class,
				() -> dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE));
	}

	@Test
	void uuidMigrationUsesCanonicalTextAndKeepsUnknownGeneratorsUnresolved() {
		var source = new Column("IDENTIFIER").setDataType(DataType.UUID);
		var converted = ColumnMigration.convert(source, standard, dialect).requireComplete();
		assertEquals(DataType.CHAR, converted.getDataType());
		assertEquals(36L, converted.getLength());
		source.setDefaultValue("gen_random_uuid()");
		var unresolved = ColumnMigration.convert(source, standard, dialect);
		assertNull(unresolved.candidate().getDefaultValue());
		assertFalse(unresolved.blockingDiagnostics().isEmpty());
		assertThrows(IllegalStateException.class, unresolved::requireComplete);
	}

	@Test
	void timezoneValuesAndUnsupportedArrayConversionsRequireExplicitPolicy() {
		for (DataType type : List.of(DataType.TIME_WITH_TIMEZONE, DataType.TIMESTAMP_WITH_TIMEZONE)) {
			var source = new Column("ZONED").setDataType(type);
			var result = ColumnMigration.convert(source, standard, dialect);
			assertNull(result.candidate());
			assertTrue(result.blockingDiagnostics().stream().anyMatch(d -> d.code().equals("HIRDB_TIME_ZONE_TYPE")));
			assertEquals(type, source.getDataType());
		}
		assertNull(ColumnMigration
				.convert(new Column("B").setDataType(DataType.BOOLEAN).setArrayDimension(1), standard, dialect)
				.candidate());
	}

	@Test
	void repeatingIntervalsFailBeforeJdbcOrInvalidCastGeneration() {
		for (DataType type : List.of(DataType.INTERVAL_YEAR_TO_DAY, DataType.INTERVAL_HOUR_TO_SECOND)) {
			var handler = dialect.getDbDataTypes().getDbType(type).getJdbcTypeHandler();
			var array = new Column("A").setDataType(type).setArrayDimension(1).setArrayDimensionLowerBound(1)
					.setArrayDimensionUpperBound(3);
			var statement = FakeJdbc.proxy(PreparedStatement.class, (p, m, a) -> {
				fail("Unsupported interval arrays must fail before JDBC access");
				return null;
			});
			var result = FakeJdbc.proxy(ResultSet.class, (p, m, a) -> {
				fail("Unsupported interval arrays must fail before JDBC access");
				return null;
			});
			assertThrows(SQLFeatureNotSupportedException.class, () -> handler.setObject(statement, 1, null, array));
			assertThrows(SQLFeatureNotSupportedException.class, () -> handler.getObject(result, 1, array));
			assertThrows(UnsupportedOperationException.class, () -> handler.readExpression("A", array));
			assertThrows(UnsupportedOperationException.class, () -> handler.writeExpression("?", array));
		}
	}

	@Test
	void rdAreaReaderUsesOneQueryForTheFullObjectSetAndFiltersSystemAreas() {
		var calls = new AtomicInteger();
		var queries = new ArrayList<String>();
		var connection = FakeJdbc.connection(calls, queries,
				sql -> List.of(area("SYS", "S"), area("DATA", "U"), area("LOB", "L")));
		var reader = new HiRDBTableSpaceReader(dialect);
		var options = new ReaderOptions();
		options.setExcludeSystemObjects(true);
		reader.setReaderOptions(options);
		var areas = reader.getAllFull(connection);
		assertEquals(1, calls.get());
		assertTrue(queries.getFirst().contains("MASTER.SQL_RDAREAS"));
		assertEquals(List.of("DATA", "LOB"), areas.stream().map(a -> a.getName()).toList());
		assertEquals("8192", areas.getFirst().getSpecifics().get("hirdb.PAGE_SIZE"));
		assertTrue(areas.stream().allMatch(a -> a.getTableSpaceFiles().isEmpty()));
	}

	@Test
	void rdAreaReaderRejectsUnknownNativeTypesAndIsAvailableFromCatalog() {
		assertInstanceOf(HiRDBTableSpaceReader.class, dialect.getCatalogReader().getTableSpaceReader());
		var connection = FakeJdbc.connection(new AtomicInteger(), new ArrayList<>(), sql -> List.of(area("A", "?")));
		var reader = new HiRDBTableSpaceReader(dialect);
		reader.setReaderOptions(new ReaderOptions());
		assertThrows(RuntimeException.class, () -> reader.getAll(connection));
	}

	@Test
	void characterLengthExpressionsRespectTheNativeTypeAndCharacterSet() {
		var column = new Column("V").setDataType(DataType.VARCHAR);
		assertNull(dialect.getCharacterLengthFunction());
		assertEquals("LENGTH(CAST(\"V\" AS MVARCHAR(32000)))", dialect.getCharacterLengthExpression(column, "\"V\""));
		column.setDataTypeName("MVARCHAR");
		assertEquals("LENGTH(V)", dialect.getCharacterLengthExpression(column, "V"));
		column.setDataType(DataType.NVARCHAR).setDataTypeName(null);
		assertEquals("LENGTH(V)", dialect.getCharacterLengthExpression(column, "V"));
		column.setDataType(DataType.VARCHAR).setCharacterSet("UTF16");
		assertNull(dialect.getCharacterLengthExpression(column, "V"));
		column.setCharacterSet(null).setArrayDimension(1);
		assertNull(dialect.getCharacterLengthExpression(column, "V"));
	}

	@Test
	void jdbcBatchValidatesActualStorageOnceBeforeTransactionalInserts() throws Exception {
		var calls = new AtomicInteger();
		var queries = new ArrayList<String>();
		var connection = FakeJdbc.connection(calls, queries,
				sql -> List.of(row("TABLE_TYPE", "BASE TABLE", "WITHOUT_ROLLBACK", null)));
		dialect.validateJdbcBatchInsert(connection, new Table("T").setSchemaName("APP"));
		assertEquals(1, calls.get());
		for (var values : List.of(row("TABLE_TYPE", "BASE TABLE", "WITHOUT_ROLLBACK", "Y"),
				row("TABLE_TYPE", "VIEW", "WITHOUT_ROLLBACK", null),
				row("TABLE_TYPE", "BASE TABLE", "WITHOUT_ROLLBACK", "?"))) {
			var invalid = FakeJdbc.connection(new AtomicInteger(), new ArrayList<>(), sql -> List.of(values));
			assertThrows(java.sql.SQLException.class,
					() -> dialect.validateJdbcBatchInsert(invalid, new Table("T").setSchemaName("APP")));
		}
	}

	private java.util.Map<String, Object> area(String name, String type) {
		return row("RDAREA_NAME", name, "RDAREA_TYPE", type, "SERVER_NAME", "sds01", "PAGE_SIZE", 8192, "SEGMENT_SIZE",
				8, "FILE_COUNT", 1, "RDAREA_ID", 1, "SHARED", null, "TEMPORARY_ATTR", null);
	}
}
