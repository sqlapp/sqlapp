/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.postgres;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.io.StringWriter;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.test.CountingJdbc;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.metadata.ReaderOptions;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Schema;

class PostgresRoutineMetadataDockerTest {
	@ParameterizedTest
	@ValueSource(strings = { "postgres:14", "postgres:18.4" })
	void readsCrossSchemaArgumentsDefaultsAndTableReturnsWithOneTypeQuery(String image) throws Exception {
		try (var container = ReusableTestcontainers.configure(new PostgreSQLContainer(image))) {
			ReusableTestcontainers.start(container);
			try (var connection = container.createConnection(""); var statement = connection.createStatement()) {
				statement.execute("CREATE SCHEMA routine_types");
				statement.execute("CREATE SCHEMA routine_inventory");
				String type = "routine_types.\"state  type\"";
				statement.execute("CREATE TYPE " + type + " AS ENUM ('sad', 'ok')");
				for (int i = 0; i < 25; i++)
					statement.execute("CREATE FUNCTION routine_inventory.f" + i + "(x " + type
							+ ", n integer[] DEFAULT ARRAY[1,2]) RETURNS " + type + " AS 'SELECT x' LANGUAGE SQL");
				statement.execute("CREATE FUNCTION routine_inventory.f_table(x " + type
						+ ") RETURNS TABLE (state " + type + ", n integer[]) AS 'SELECT x, ARRAY[1,2]' LANGUAGE SQL");
				var dialect = DialectResolver.getInstance().getDialect(connection);
				var reader = dialect.getCatalogReader().getSchemaReader().getFunctionReader();
				reader.setReaderOptions(new ReaderOptions());
				reader.setSchemaName("routine_inventory");
				AtomicInteger queries = new AtomicInteger();
				var functions = reader.getAllFull(CountingJdbc.wrap(connection,
						sql -> sql.contains("FROM pg_catalog.pg_type t"), queries));
				assertEquals(26, functions.size());
				assertEquals(1, queries.get(), image + ": one catalog query for all argument and return types");
				for (var function : functions) {
					assertEquals(type, function.getArguments().getFirst().getDataTypeName());
					if (function.getName().equals("f_table")) {
						assertEquals(type, function.getReturning().getTable().getColumns().get("state").getDataTypeName());
						assertEquals(1, function.getReturning().getTable().getColumns().get("n").getArrayDimension());
					} else {
						assertEquals(type, function.getReturning().getDataTypeName());
						assertEquals(1, function.getArguments().get(1).getArrayDimension());
						assertNotNull(function.getArguments().get(1).getDefaultValue());
					}
				}
				var privilegeReader = dialect.getCatalogReader().getRoutinePrivilegeReader();
				privilegeReader.setReaderOptions(new ReaderOptions());
				queries.set(0);
				var privileges = privilegeReader.getAllFull(CountingJdbc.wrap(connection,
						sql -> sql.contains("FROM pg_catalog.pg_type t"), queries));
				assertTrue(privileges.stream().anyMatch(p -> p.getObjectName().equals("f0")));
				assertTrue(privileges.stream().anyMatch(p -> p.getObjectName().equals("f_table")));
				assertEquals(1, queries.get(), "one type query for all routine privileges");
				System.out.println(image + ": verified 26 routines, cross-schema quoted types, defaults and TABLE returns");
			}
		}
	}

	/** "char" is a type of its own: read as character, routines and operators share a name. */
	@ParameterizedTest
	@ValueSource(strings = { "postgres:10.23-bullseye", "postgres:18.4" })
	void keepsTheTypeQuotedCharApartFromCharacter(String image) throws Exception {
		try (var container = ReusableTestcontainers.configure(new PostgreSQLContainer(image))) {
			ReusableTestcontainers.start(container);
			try (var connection = container.createConnection(""); var statement = connection.createStatement()) {
				statement.execute("CREATE SCHEMA char_types");
				statement.execute("CREATE DOMAIN char_types.d AS \"char\"");
				statement.execute("CREATE TABLE char_types.t (a \"char\", b character(1), c \"char\"[])");
				for (String type : List.of("\"char\"", "character", "\"char\"[]"))
					statement.execute("CREATE FUNCTION char_types.f(" + type + ") RETURNS " + type
							+ " AS 'SELECT $1' LANGUAGE sql");
				String catalog = """
						SELECT string_agg(x, E'\\n' ORDER BY x) FROM (
						SELECT p.oid::regprocedure || ' ' || format_type(p.prorettype, NULL) AS x
						FROM pg_proc p WHERE p.pronamespace = 'char_types'::regnamespace
						UNION ALL SELECT a.attname || ' ' || format_type(a.atttypid, a.atttypmod)
						FROM pg_attribute a WHERE a.attrelid = 'char_types.t'::regclass AND a.attnum > 0
						UNION ALL SELECT t.typname || ' ' || format_type(t.typbasetype, t.typtypmod)
						FROM pg_type t WHERE t.oid = 'char_types.d'::regtype) s""";
				String before = value(statement, catalog);

				var dialect = DialectResolver.getInstance().getDialect(connection);
				var schemaReader = dialect.getCatalogReader().getSchemaReader();
				var functions = schemaReader.getFunctionReader();
				functions.setReaderOptions(new ReaderOptions());
				var names = new HashSet<String>();
				functions.getAllFull(connection).forEach(f -> assertTrue(
						names.add(f.getSchemaName() + "." + f.getSpecificName()), f.getSpecificName()));
				assertTrue(names.contains("pg_catalog.text(\"char\")"));
				var operators = schemaReader.getOperatorReader();
				operators.setReaderOptions(new ReaderOptions());
				names.clear();
				operators.getAllFull(connection).forEach(o -> assertTrue(
						names.add(o.getSchemaName() + "." + o.getSpecificName()), o.getSpecificName()));
				assertTrue(names.contains("pg_catalog.=(\"char\",\"char\")"), names.toString());
				var classes = schemaReader.getOperatorClassReader();
				classes.setReaderOptions(new ReaderOptions());
				var charClasses = classes.getAllFull(connection).stream().filter(c -> c.getName().equals("char_ops"))
						.toList();
				assertFalse(charClasses.isEmpty());
				charClasses.forEach(c -> assertEquals("\"char\"", c.getDataTypeName()));

				schemaReader.setReaderOptions(new ReaderOptions());
				schemaReader.setSchemaName("char_types");
				var xml = new StringWriter();
				schemaReader.getAllFull(connection).getFirst().writeXml(xml);
				var schema = new Schema();
				schema.loadXml(new StringReader(xml.toString()));
				assertEquals(3, schema.getFunctions().size());
				statement.execute("DROP SCHEMA char_types CASCADE");
				statement.execute("CREATE SCHEMA char_types");
				var factories = dialect.createSqlFactoryRegistry();
				for (var domain : schema.getDomains())
					statement.execute(factories.createSql(domain, SqlType.CREATE).getFirst().getSqlText());
				for (var table : schema.getTables())
					statement.execute(factories.createSql(table, SqlType.CREATE).getFirst().getSqlText());
				for (var function : schema.getFunctions())
					statement.execute(factories.createSql(function, SqlType.CREATE).getFirst().getSqlText());
				assertEquals(before, value(statement, catalog), image);

				var elementType = dialect.getJdbcArrayElementType(schema.getTables().get("t").getColumns().get("c"));
				try (var insert = connection.prepareStatement("INSERT INTO char_types.t (c) VALUES (?)")) {
					insert.setArray(1, connection.createArrayOf(elementType, new Object[] { "x", "y" }));
					insert.executeUpdate();
				}
				assertEquals("{x,y}", value(statement, "SELECT c::text FROM char_types.t"));
				for (var function : schema.getFunctions())
					statement.execute(factories.createSql(function, SqlType.DROP).getFirst().getSqlText());
				assertEquals("0", value(statement,
						"SELECT count(*) FROM pg_proc WHERE pronamespace = 'char_types'::regnamespace"));
			}
		}
	}

	/** bpchar without a length has no limit: read as character(1), the recreated column cut its values. */
	@ParameterizedTest
	@ValueSource(strings = { "postgres:10.23-bullseye", "postgres:18.4" })
	void keepsBpcharWithoutLengthUnlimited(String image) throws Exception {
		try (var container = ReusableTestcontainers.configure(new PostgreSQLContainer(image))) {
			ReusableTestcontainers.start(container);
			try (var connection = container.createConnection(""); var statement = connection.createStatement()) {
				statement.execute("CREATE SCHEMA bp_types");
				statement.execute("CREATE DOMAIN bp_types.d AS bpchar");
				statement.execute("CREATE DOMAIN bp_types.d4 AS bpchar(4)");
				statement.execute("CREATE TYPE bp_types.c AS (a bpchar, b character(3), t text,"
						+ " x text COLLATE \"C\")");
				statement.execute("CREATE TABLE bp_types.t (a bpchar, b character(1), c bpchar(5), d bpchar[],"
						+ " e character(2)[], f character, g bp_types.d)");
				String catalog = """
						SELECT string_agg(x, ';' ORDER BY x) FROM (
						SELECT c.relname || '.' || a.attname || ' ' || a.atttypid::regtype || ' ' || a.atttypmod
						|| ' ' || COALESCE((SELECT o.collname FROM pg_collation o WHERE o.oid = a.attcollation), '-') AS x
						FROM pg_attribute a JOIN pg_class c ON c.oid = a.attrelid
						WHERE c.relnamespace = 'bp_types'::regnamespace AND a.attnum > 0
						UNION ALL SELECT t.typname || ' ' || t.typtypmod FROM pg_type t
						WHERE t.typnamespace = 'bp_types'::regnamespace AND t.typtype = 'd') s""";
				String before = value(statement, catalog);
				var dialect = DialectResolver.getInstance().getDialect(connection);
				var schemaReader = dialect.getCatalogReader().getSchemaReader();
				schemaReader.setReaderOptions(new ReaderOptions());
				schemaReader.setSchemaName("bp_types");
				var xml = new StringWriter();
				schemaReader.getAllFull(connection).getFirst().writeXml(xml);
				var schema = new Schema();
				schema.loadXml(new StringReader(xml.toString()));
				statement.execute("DROP SCHEMA bp_types CASCADE");
				statement.execute("CREATE SCHEMA bp_types");
				var factories = dialect.createSqlFactoryRegistry();
				for (var domain : schema.getDomains())
					statement.execute(factories.createSql(domain, SqlType.CREATE).getFirst().getSqlText());
				for (var type : schema.getTypes())
					statement.execute(factories.createSql(type, SqlType.CREATE).getFirst().getSqlText());
				for (var table : schema.getTables())
					statement.execute(factories.createSql(table, SqlType.CREATE).getFirst().getSqlText());
				assertEquals(before, value(statement, catalog), image);
				statement.execute("INSERT INTO bp_types.t (a) VALUES ('abcdef')");
				assertEquals("abcdef", value(statement, "SELECT a FROM bp_types.t"));
			}
		}
	}

	private static String value(java.sql.Statement statement, String sql) throws java.sql.SQLException {
		try (var rs = statement.executeQuery(sql)) {
			assertTrue(rs.next());
			return rs.getString(1);
		}
	}
}
