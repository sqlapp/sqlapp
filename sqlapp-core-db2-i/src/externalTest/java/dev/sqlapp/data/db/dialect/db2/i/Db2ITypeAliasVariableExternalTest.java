/* Copyright (C) 2026-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.Connection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.db2.i.Db2IExternalTest.Fixture;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Constant;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Synonym;
import dev.sqlapp.data.schemas.Table;

/** Native type/alias/variable metadata and generated-DDL tests on owned objects. */
class Db2ITypeAliasVariableExternalTest {

	@Test
	void distinctAndArrayTypesAndTypedColumnsSurviveXmlAndDdl() throws Exception {
		try (var fixture = new Fixture()) {
			String money = fixture.name("MONEY"), timestamp = fixture.name("TS"), array = fixture.name("ARRAY");
			fixture.create("TYPE", money, "CREATE TYPE " + fixture.qualified(money) + " AS DECIMAL(12,3) WITH STRONG TYPE RULES");
			fixture.create("TYPE", timestamp, "CREATE TYPE " + fixture.qualified(timestamp) + " AS TIMESTAMP(12) WITH STRONG TYPE RULES");
			fixture.create("TYPE", array, "CREATE TYPE " + fixture.qualified(array) + " AS INTEGER ARRAY[4]");
			var reader = fixture.dialect.getCatalogReader().getSchemaReader().getDomainReader();
			var context = context(fixture, "domainName", List.of(money, timestamp, array));
			var queries = new AtomicInteger();
			var types = reader.getAllFull(counting(fixture.connection, queries), context);
			assertEquals(1, queries.get(), "All selected types must be read in one query");
			assertEquals(3, types.size());
			Map<String, Domain> byName = types.stream().collect(Collectors.toMap(Domain::getName, t -> t));
			assertEquals(DataType.DECIMAL, byName.get(money).getDataType(), byName.get(money).asXml());
			assertEquals(12L, byName.get(money).getLength());
			assertEquals(3, byName.get(money).getScale());
			assertEquals(DataType.TIMESTAMP, byName.get(timestamp).getDataType());
			assertEquals(12L, byName.get(timestamp).getLength());
			assertEquals(1, byName.get(array).getArrayDimension());
			assertEquals(4, byName.get(array).getArrayDimensionUpperBound());
			for (Domain original : types) {
				Domain copy = SchemaUtils.readXml(new StringReader(original.asXml()));
				fixture.drop("TYPE", original.getName());
				fixture.restore("TYPE", copy.getName(), fixture.dialect.createSqlFactoryRegistry().createSql(copy, SqlType.CREATE));
			}
			assertEquals(3, reader.getAllFull(fixture.connection, context).size());
			String table = fixture.name("T");
			fixture.create("TABLE", table, "CREATE TABLE " + fixture.qualified(table)
					+ " (ID INTEGER NOT NULL PRIMARY KEY, AMOUNT " + fixture.qualified(money) + ")");
			var model = fixture.readTable(table);
			assertEquals(money, model.getColumns().get("AMOUNT").getDomainName());
			assertEquals(fixture.schema, model.getColumns().get("AMOUNT").getDomainSchemaName());
			Table restored = SchemaUtils.readXml(new StringReader(model.asXml()));
			fixture.drop("TABLE", table);
			fixture.recreateTable(restored);
			fixture.sql("INSERT INTO " + fixture.qualified(table) + " VALUES(1,CAST(123.456 AS " + fixture.qualified(money) + "))");
			try (var statement = fixture.connection.createStatement();
					var rows = statement.executeQuery("SELECT CAST(AMOUNT AS DECIMAL(12,3)) FROM " + fixture.qualified(table))) {
				assertTrue(rows.next());
				assertEquals(new BigDecimal("123.456"), rows.getBigDecimal(1));
			}
		}
	}

	@Test
	void localAliasesPreserveDirectTargetsAndCanBeRecreatedAndUsed() throws Exception {
		try (var fixture = new Fixture()) {
			String table = fixture.name("T"), first = fixture.name("A"), second = fixture.name("B");
			fixture.create("TABLE", table, "CREATE TABLE " + fixture.qualified(table) + " (ID INTEGER NOT NULL PRIMARY KEY, TXT VARCHAR(40))");
			fixture.create("ALIAS", first, "CREATE ALIAS " + fixture.qualified(first) + " FOR " + fixture.qualified(table));
			fixture.create("ALIAS", second, "CREATE ALIAS " + fixture.qualified(second) + " FOR " + fixture.qualified(table));
			var reader = fixture.dialect.getCatalogReader().getSchemaReader().getSynonymReader();
			var context = context(fixture, "synonymName", List.of(first, second));
			var queries = new AtomicInteger();
			var aliases = reader.getAllFull(counting(fixture.connection, queries), context);
			assertEquals(1, queries.get());
			assertEquals(2, aliases.size());
			Map<String, Synonym> byName = aliases.stream().collect(Collectors.toMap(Synonym::getName, a -> a));
			assertEquals(table, byName.get(first).getObjectName());
			assertEquals(table, byName.get(second).getObjectName());
			assertEquals(fixture.schema, byName.get(second).getObjectSchemaName());
			assertNull(byName.get(second).getDbLinkName(), "A local alias must not become a remote reference");
			fixture.drop("ALIAS", second);
			fixture.drop("ALIAS", first);
			for (String name : List.of(first, second)) {
				Synonym copy = SchemaUtils.readXml(new StringReader(byName.get(name).asXml()));
				fixture.restore("ALIAS", name, fixture.dialect.createSqlFactoryRegistry().createSql(copy, SqlType.CREATE));
			}
			fixture.sql("INSERT INTO " + fixture.qualified(second) + " VALUES(1,'through alias')");
			try (var statement = fixture.connection.createStatement();
					var rows = statement.executeQuery("SELECT TXT FROM " + fixture.qualified(table) + " WHERE ID=1")) {
				assertTrue(rows.next());
				assertEquals("through alias", rows.getString(1));
			}
			for (String name : List.of(second, first)) {
				var drops = fixture.dialect.createSqlFactoryRegistry().createSql(byName.get(name), SqlType.DROP);
				assertEquals(1, drops.size());
				fixture.sql(drops.get(0).getSqlText());
				fixture.drops.remove("ALIAS:" + name);
			}
			assertEquals(0, reader.getAllFull(fixture.connection, context).size());
			assertEquals(1, fixture.readTable(table).getConstraints().getUniqueConstraints().size());
		}
	}

	@Test
	void globalVariablesKeepExpressionDefaultsCcsidAndTimestampPrecision() throws Exception {
		try (var fixture = new Fixture()) {
			String decimal = fixture.name("D"), text = fixture.name("V"), timestamp = fixture.name("TS");
			fixture.create("VARIABLE", decimal, "CREATE VARIABLE " + fixture.qualified(decimal) + " DECIMAL(12,3) DEFAULT (1.250+2.500)");
			fixture.create("VARIABLE", text, "CREATE VARIABLE " + fixture.qualified(text) + " VARCHAR(40) CCSID 1208 DEFAULT '日本語''O''Brien'");
			fixture.create("VARIABLE", timestamp, "CREATE VARIABLE " + fixture.qualified(timestamp)
					+ " TIMESTAMP(12) DEFAULT (CAST('2027-01-01 12:34:56.123456789012' AS TIMESTAMP(12)))");
			fixture.sql("COMMENT ON VARIABLE " + fixture.qualified(decimal) + " IS 'Owner''s variable  '");
			var reader = fixture.dialect.getCatalogReader().getSchemaReader().getConstantReader();
			var context = context(fixture, "constantName", List.of(decimal, text, timestamp));
			var queries = new AtomicInteger();
			var variables = reader.getAllFull(counting(fixture.connection, queries), context);
			assertEquals(1, queries.get());
			assertEquals(3, variables.size());
			Map<String, Constant> byName = variables.stream().collect(Collectors.toMap(Constant::getName, v -> v));
			assertEquals("Owner's variable  ", byName.get(decimal).getRemarks());
			assertEquals("1208", byName.get(text).getSpecifics().get("DB2_HOST_CCSID"));
			assertEquals("12", byName.get(timestamp).getSpecifics().get("DB2_HOST_VARIABLE_TYPE_LENGTH"));
			for (Constant variable : variables) {
				Constant copy = SchemaUtils.readXml(new StringReader(variable.asXml()));
				fixture.drop("VARIABLE", variable.getName());
				fixture.restore("VARIABLE", copy.getName(), fixture.dialect.createSqlFactoryRegistry().createSql(copy, SqlType.CREATE));
			}
			try (var statement = fixture.connection.createStatement();
					var rows = statement.executeQuery("VALUES (" + fixture.qualified(decimal) + "," + fixture.qualified(text) + ","
							+ fixture.qualified(timestamp) + ")")) {
				assertTrue(rows.next());
				assertEquals(new BigDecimal("3.750"), rows.getBigDecimal(1));
				assertEquals("日本語'O'Brien", rows.getString(2));
				assertTrue(rows.getString(3).endsWith("123456789012"), rows.getString(3));
			}
		}
	}

	private static ParametersContext context(Fixture fixture, String label, List<String> names) {
		var context = new ParametersContext();
		context.put("schemaName", fixture.schema);
		context.put(label, names);
		return context;
	}

	private static Connection counting(Connection connection, AtomicInteger queries) {
		return (Connection) Proxy.newProxyInstance(Db2ITypeAliasVariableExternalTest.class.getClassLoader(), new Class<?>[] {Connection.class},
				(proxy, method, args) -> {
					if (method.getName().equals("prepareStatement")) queries.incrementAndGet();
					try { return method.invoke(connection, args); }
					catch (InvocationTargetException e) { throw e.getCause(); }
				});
	}
}
