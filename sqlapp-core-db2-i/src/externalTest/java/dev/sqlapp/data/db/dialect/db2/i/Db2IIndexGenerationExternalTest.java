/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.db2.common.Db2HostIndexes;
import dev.sqlapp.data.db.dialect.db2.common.Db2HostTables;
import dev.sqlapp.data.db.dialect.db2.i.Db2IExternalTest.Fixture;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Order;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;

/** Real-engine checks for index expressions and generated/hidden columns. */
class Db2IIndexGenerationExternalTest {

	@Test
	void expressionSparseAndNullDistinctIndexesSurviveXmlAndDdl() throws Exception {
		try (var fixture = new Fixture()) {
			String name = fixture.name("Mixed table"), expression = fixture.name("Expr"),
					sparse = fixture.name("Sparse"), unique = fixture.name("Unique");
			fixture.create("TABLE", name, "CREATE TABLE " + fixture.qualified(name)
					+ " (\"Z key\" INTEGER NOT NULL PRIMARY KEY, \"a label\" VARCHAR(40) CCSID 1208, \"Amount\" INTEGER)");
			// These indexes belong to the owned table and are dropped with it.
			fixture.sql("CREATE INDEX " + fixture.qualified(expression) + " ON " + fixture.qualified(name)
					+ " (UPPER(\"a label\") DESC, \"Z key\" ASC)");
			fixture.sql("CREATE INDEX " + fixture.qualified(sparse) + " ON " + fixture.qualified(name)
					+ " (\"Amount\" DESC, \"Z key\" ASC) WHERE \"Amount\" > 0");
			fixture.sql("CREATE UNIQUE WHERE NOT NULL INDEX " + fixture.qualified(unique) + " ON "
					+ fixture.qualified(name) + " (\"a label\")");
			fixture.sql("COMMENT ON INDEX " + fixture.qualified(expression) + " IS 'Owner''s expression  '");
			var table = read(fixture, List.of(name)).get(0);
			assertIndexes(table, expression, sparse, unique);
			Table copy = SchemaUtils.readXml(new StringReader(table.asXml()));
			fixture.drop("TABLE", name);
			fixture.recreateTable(copy);
			assertIndexes(read(fixture, List.of(name)).get(0), expression, sparse, unique);
			fixture.sql("INSERT INTO " + fixture.qualified(name) + " VALUES (1,NULL,10),(2,NULL,-1),(3,'one',20)");
			SQLException duplicate = assertThrows(SQLException.class,
					() -> fixture.sql("INSERT INTO " + fixture.qualified(name) + " VALUES (4,'one',30)"));
			assertTrue(duplicate.getSQLState().startsWith("23"), duplicate.toString());
			try (var statement = fixture.connection.createStatement();
					var rows = statement.executeQuery("SELECT \"Z key\" FROM " + fixture.qualified(name)
							+ " WHERE \"Amount\" > 0 ORDER BY UPPER(\"a label\") DESC, \"Z key\"")) {
				assertTrue(rows.next());
				assertEquals(1, rows.getInt(1));
				assertTrue(rows.next());
				assertEquals(3, rows.getInt(1));
				assertFalse(rows.next());
			}
		}
	}

	private static void assertIndexes(Table table, String expression, String sparse, String unique) throws Exception {
		assertEquals(3, table.getIndexes().size(), table.asXml());
		var expr = table.getIndexes().get(expression);
		assertEquals(2, expr.getColumns().size());
		assertTrue(expr.getColumns().get(0).getStatement().get(0).contains("UPPER"));
		assertEquals(Order.Desc, expr.getColumns().get(0).getOrder());
		assertEquals("Z key", expr.getColumns().get(1).getName());
		assertEquals(Order.Asc, expr.getColumns().get(1).getOrder());
		assertEquals("Owner's expression  ", expr.getRemarks());
		var filtered = table.getIndexes().get(sparse);
		assertNotNull(filtered.getWhere());
		assertTrue(filtered.getWhere().contains("Amount"), filtered.getWhere());
		assertEquals("Amount", filtered.getColumns().get(0).getName());
		assertEquals(Order.Desc, filtered.getColumns().get(0).getOrder());
		assertTrue(table.getIndexes().get(unique).isUnique());
		assertEquals("Y", table.getIndexes().get(unique).getSpecifics().get(Db2HostIndexes.UNIQUE_WHERE_NOT_NULL));
	}

	@Test
	void hiddenRowChangeColumnsKeepAlwaysAndDefaultGeneration() throws Exception {
		try (var fixture = new Fixture()) {
			String always = fixture.name("Always"), byDefault = fixture.name("Default");
			for (String name : List.of(always, byDefault)) {
				String mode = name.equals(always) ? "ALWAYS" : "BY DEFAULT";
				fixture.create("TABLE", name, "CREATE TABLE " + fixture.qualified(name)
						+ " (ID INTEGER NOT NULL PRIMARY KEY, \"select\" VARCHAR(20), \"Changed at\" TIMESTAMP(6) NOT NULL"
						+ " GENERATED " + mode + " FOR EACH ROW ON UPDATE AS ROW CHANGE TIMESTAMP IMPLICITLY HIDDEN)");
			}
			for (Table original : read(fixture, List.of(always, byDefault))) {
				var changed = original.getColumns().get("Changed at");
				assertEquals(original.getName().equals(always) ? "A" : "D",
						changed.getSpecifics().get(Db2HostTables.ROW_CHANGE));
				assertEquals("Y", changed.getSpecifics().get(Db2HostTables.HIDDEN));
				assertNull(changed.getDefaultValue());
				Table copy = SchemaUtils.readXml(new StringReader(original.asXml()));
				fixture.drop("TABLE", original.getName());
				fixture.recreateTable(copy);
				fixture.sql("INSERT INTO " + fixture.qualified(copy.getName()) + " VALUES(1,'before')");
				java.sql.Timestamp before;
				try (var statement = fixture.connection.createStatement();
						var rows = statement.executeQuery("SELECT T.*,T.\"Changed at\" FROM " + fixture.qualified(copy.getName()) + " T")) {
					assertEquals(3, rows.getMetaData().getColumnCount(), "Hidden column must be absent from SELECT *");
					assertTrue(rows.next());
					before = rows.getTimestamp(3);
					assertNotNull(before);
				}
				fixture.sql("UPDATE " + fixture.qualified(copy.getName()) + " SET \"select\"='after' WHERE ID=1");
				try (var statement = fixture.connection.createStatement();
						var rows = statement.executeQuery("SELECT \"Changed at\" FROM " + fixture.qualified(copy.getName()))) {
					assertTrue(rows.next());
					assertTrue(rows.getTimestamp(1).after(before), "UPDATE must generate a newer timestamp");
				}
				if (copy.getName().equals(byDefault)) {
					fixture.sql("INSERT INTO " + fixture.qualified(byDefault)
							+ " (ID,\"Changed at\") VALUES(2,TIMESTAMP('2000-01-01 00:00:00'))");
					try (var statement = fixture.connection.createStatement();
							var rows = statement.executeQuery("SELECT YEAR(\"Changed at\") FROM " + fixture.qualified(byDefault) + " WHERE ID=2")) {
						assertTrue(rows.next());
						assertEquals(2000, rows.getInt(1));
					}
				}
			}
		}
	}

	private static List<Table> read(Fixture fixture, List<String> names) {
		var queries = new AtomicInteger();
		Connection counting = (Connection) Proxy.newProxyInstance(Db2IIndexGenerationExternalTest.class.getClassLoader(),
				new Class<?>[] {Connection.class}, (proxy, method, args) -> {
					if (method.getName().equals("prepareStatement")) queries.incrementAndGet();
					try { return method.invoke(fixture.connection, args); }
					catch (InvocationTargetException e) { throw e.getCause(); }
				});
		var context = new ParametersContext();
		context.put("schemaName", fixture.schema);
		context.put("tableName", names);
		var tables = fixture.dialect.getCatalogReader().getSchemaReader().getTableReader().getAllFull(counting, context);
		assertEquals(names.size(), tables.size());
		assertEquals(6, queries.get(), "Full metadata must use six queries for the selected table set");
		return tables;
	}
}
