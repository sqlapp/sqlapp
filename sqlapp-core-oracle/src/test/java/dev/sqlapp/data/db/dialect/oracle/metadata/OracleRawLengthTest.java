/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.metadata;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.oracle.DialectHolder;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.*;
import dev.sqlapp.jdbc.ExResultSet;

/** CHAR_LENGTH is 0 for RAW; its declared size is DATA_LENGTH. */
class OracleRawLengthTest {

	private static ExResultSet row(String type, long charLength, long dataLength) {
		final Map<String, Object> values = new HashMap<>(
				Map.of("OWNER", "APP", "TABLE_NAME", "T", "COLUMN_NAME", "C", "DOMAIN_NAME", "D", "DATA_TYPE", type,
						"CHAR_LENGTH", charLength, "DATA_LENGTH", dataLength, "NULLABLE", "Y"));
		return new ExResultSet(null) {
			private boolean wasNull;

			@Override
			public Object getObject(String key) {
				final Object value = values.get(key.toUpperCase(Locale.ROOT));
				wasNull = value == null;
				return value;
			}

			@Override
			public String getString(String key) {
				final Object value = getObject(key);
				return value == null ? null : value.toString();
			}

			@Override
			public long getLong(String key) {
				return getObject(key) instanceof Number n ? n.longValue() : 0;
			}

			@Override
			public int getInt(String key) {
				return (int) getLong(key);
			}

			@Override
			public boolean getBoolean(String key) {
				return getObject(key) != null;
			}

			@Override
			public boolean wasNull() {
				return wasNull;
			}
		};
	}

	private static Table table(String type, long charLength, long dataLength) throws Exception {
		final Table table = new Table("T").setSchemaName("APP");
		table.getColumns().add(
				new OracleColumnReader(DialectHolder.oracle19cDialect).createColumn(row(type, charLength, dataLength)));
		return table;
	}

	private static String create(Table table) {
		return DialectHolder.oracle19cDialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).get(0)
				.getSqlText();
	}

	@Test
	void rawColumnKeepsItsDeclaredSize() throws Exception {
		final Table table = table("RAW", 0, 16);
		assertEquals(16L, table.getColumns().get(0).getLength());
		final Table restored = SchemaUtils.readXml(new java.io.StringReader(table.asXml()));
		assertTrue(create(restored).contains("RAW(16)"), create(restored));
	}

	@Test
	void rawSizeChangeIsADifference() throws Exception {
		assertEquals(State.Modified,
				table("RAW", 0, 16).diff(table("RAW", 0, 32), new DefaultSchemaEqualsHandler()).getState());
	}

	@Test
	void otherTypesDoNotTakeTheStorageSize() throws Exception {
		assertEquals(10L, table("VARCHAR2", 10, 40).getColumns().get(0).getLength());
		assertNull(table("NUMBER", 0, 22).getColumns().get(0).getLength());
		assertNull(table("DATE", 0, 7).getColumns().get(0).getLength());
	}

	@Test
	void rawDomainKeepsItsDeclaredSize() throws Exception {
		final Domain domain = new Oracle23aiDomainReader(DialectHolder.oracle23aiDialect)
				.createDomain(row("RAW", 0, 16));
		assertEquals(16L, domain.getLength());
	}
}
