/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.time.*;
import java.math.BigDecimal;

import org.h2.tools.SimpleResultSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.*;
import dev.sqlapp.jdbc.client.EntityGenerationOptions.*;

class EntityGeneratorCrudTest {
	@TempDir
	Path directory;

	private static Catalog catalog(final boolean computed) {
		final Catalog catalog = new Catalog("EXPORTED_CATALOG");
		final Schema schema = new Schema();
		catalog.getSchemas().add(schema);
		final Table lines = WriteFixture.orderLine();
		lines.getConstraints().clear();
		lines.setPrimaryKey("pk_order_line", lines.getColumns().get("line_no"), lines.getColumns().get("order_id"));
		schema.getTables().add(lines);
		final Table table = EntityGeneratorTest.table("EMPLOYEE");
		schema.getTables().add(table);
		table.getColumns().add(new Column("CODE").setDataType(DataType.VARCHAR).setLength(20).setNotNull(true));
		table.getConstraints().addUniqueConstraint("UK_CODE", table.getColumns().get("CODE"));
		table.getColumns().add(new Column("NOTE").setDataType(DataType.VARCHAR).setLength(20).setNotNull(true)
				.setDefaultValue("'n/a'"));
		table.getColumns().add(new Column("DAY").setDataType(DataType.DATE));
		table.getColumns().add(new Column("CLOCK").setDataType(DataType.TIME));
		table.getColumns().add(new Column("STAMP").setDataType(DataType.TIMESTAMP).setLength(6).setScale(6));
		table.getColumns()
				.add(new Column("ZONED").setDataType(DataType.TIMESTAMP_WITH_TIMEZONE).setLength(6).setScale(6));
		table.getColumns()
				.add(new Column("OFFSET_CLOCK").setDataType(DataType.TIME_WITH_TIMEZONE).setLength(6).setScale(6));
		table.getColumns().add(new Column("AMOUNT").setDataType(DataType.DECIMAL).setLength(12).setScale(2));
		table.getColumns().add(new Column("BYTES").setDataType(DataType.VARBINARY).setLength(10));
		if (computed)
			table.getColumns().add(new Column("CALC").setDataType(DataType.INT).setFormula("1"));
		return catalog;
	}

	static void set(final Object bean, final String property, final Object value) throws Exception {
		final String name = "set" + EntityGenerationNames.first(property, true);
		for (final var method : bean.getClass().getMethods())
			if (method.getName().equals(name)) {
				method.invoke(bean, value);
				return;
			}
		fail("No setter " + name);
	}

	static Object get(final Object bean, final String property) throws Exception {
		return bean.getClass().getMethod("get" + EntityGenerationNames.first(property, true)).invoke(bean);
	}

	private Object bean(final Class<?> type, final String code) throws Exception {
		final Object value = type.getConstructor().newInstance();
		set(value, "code", code);
		set(value, "employeeName", "Alice");
		set(value, "day", LocalDate.of(2026, 12, 28));
		set(value, "clock", LocalTime.of(12, 34, 56));
		set(value, "stamp", LocalDateTime.of(2026, 12, 28, 12, 34, 56, 123000000));
		set(value, "zoned", OffsetDateTime.parse("2026-12-28T12:34:56.123+09:00"));
		set(value, "offsetClock", OffsetTime.parse("12:34:56+09:00"));
		set(value, "amount", new BigDecimal("123.45"));
		set(value, "bytes", new byte[] { 1, 2, 3 });
		return value;
	}

	@ParameterizedTest
	@CsvSource({ "false,false", "false,true", "true,false", "true,true" })
	void compiledEntitiesRegisterAndCrudWithExplicitSchemaOrDiscovery(final boolean hsql, final boolean discovery)
			throws Exception {
		final TestDatabase database = hsql ? TestDatabase.hsql() : TestDatabase.h2();
		try {
			final Catalog input = catalog(!discovery), before = input.clone();
			final var generated = EntityGenerator.generate(input, EntityGeneratorTest.options());
			assertEquals(before, input);
			assertNull(generated.sources().getFirst().mapping().catalog());
			final Catalog physical = input.clone();
			physical.setName(null);
			WriteFixture.create(database, SqlappJdbcClient.builder(database).build().dialect(), physical);
			try (final var loader = EntityGenerationCompiler.compile(generated, directory.resolve("crud"))) {
				final Class<?> type = loader.loadClass("generated.Employee");
				final Class<?> lineType = loader.loadClass("generated.OrderLine");
				final var builder = SqlappJdbcClient.builder(database).register(type, lineType);
				if (!discovery)
					builder.schema(input);
				final var jdbc = builder.build();
				final Object value = bean(type, "A");
				// Plain mapped null is explicit NULL, not the SQL default.
				assertThrows(WriteException.class, () -> jdbc.insert(value));
				jdbc.insert(value, WriteOptions.defaults().defaultWhenNull("note"));
				assertNotNull(get(value, "id"));
				final Object selected = jdbc.sql("SELECT * FROM \"EMPLOYEE\"").query(type).single();
				assertEquals("n/a", get(selected, "note"));
				assertEquals("Alice", get(selected, "employeeName"));
				for (final String property : List.of("day", "clock", "stamp", "amount"))
					assertEquals(get(value, property), get(selected, property), property);
				assertEquals(((OffsetDateTime) get(value, "zoned")).toInstant(),
						((OffsetDateTime) get(selected, "zoned")).toInstant());
				assertEquals(get(value, "offsetClock"), get(selected, "offsetClock"));
				assertArrayEquals((byte[]) get(value, "bytes"), (byte[]) get(selected, "bytes"));
				set(selected, "employeeName", "Bob");
				set(selected, "note", "updated");
				if (!discovery)
					set(selected, "calc", 99);
				database.preparedSql.clear();
				jdbc.update(selected);
				assertTrue(database.preparedSql.stream().noneMatch(sql -> sql.contains("CALC")),
						database.preparedSql.toString());
				final Object updated = jdbc.sql("SELECT * FROM \"EMPLOYEE\"").query(type).single();
				assertEquals("Bob", get(updated, "employeeName"));
				assertEquals("updated", get(updated, "note"));
				if (!discovery)
					assertEquals(1, get(updated, "calc"));
				set(updated, "employeeName", "Merged");
				jdbc.merge(updated, WriteOptions.defaults().matchKey("code"));
				assertEquals("Merged",
						get(jdbc.sql("SELECT * FROM \"EMPLOYEE\"").query(type).single(), "employeeName"));
				jdbc.delete(updated);
				assertEquals(0, jdbc.sql("SELECT * FROM \"EMPLOYEE\"").query(type).count());
				final Object tree = bean(type, "TREE");
				set(tree, "note", "tree");
				if (!discovery)
					set(tree, "calc", 99);
				database.preparedSql.clear();
				jdbc.insertTree(tree);
				assertNotNull(get(tree, "id"));
				assertTrue(database.preparedSql.stream().noneMatch(sql -> sql.contains("CALC")),
						database.preparedSql.toString());
				final Object line = lineType.getConstructor().newInstance();
				set(line, "orderId", 10);
				set(line, "lineNo", 2);
				set(line, "item", "pen");
				set(line, "qty", 1);
				jdbc.insert(line);
				final Object savedLine = jdbc.sql("SELECT * FROM \"order_line\"").query(lineType).single();
				assertEquals(10, get(savedLine, "orderId"));
				assertEquals(2, get(savedLine, "lineNo"));
				set(savedLine, "qty", 3);
				jdbc.update(savedLine);
				assertEquals(3, get(jdbc.sql("SELECT * FROM \"order_line\"").query(lineType).single(), "qty"));
				jdbc.delete(savedLine);
				assertEquals(0, jdbc.sql("SELECT * FROM \"order_line\"").query(lineType).count());
				// The same generated class registers against another catalog identity.
				final Catalog alternate = input.clone();
				alternate.setName("ANOTHER_DEPLOYMENT");
				final var deployed = SqlappJdbcClient.builder(database).schema(alternate).register(type).build();
				assertEquals(1, deployed.sql("SELECT * FROM \"EMPLOYEE\"").query(type).count());
			}
		} finally {
			database.shutdown();
		}
	}

	@Test
	void noPrimaryKeyEntitySupportsReadAndInsert() throws Exception {
		final Table table = new Table("MESSAGE");
		table.getColumns().add(new Column("TEXT").setDataType(DataType.VARCHAR).setLength(30));
		final Schema schema = EntityGeneratorTest.schema(table);
		schema.setName(null);
		final var generated = EntityGenerator.generate(schema, EntityGeneratorTest.options());
		assertTrue(
				generated.diagnostics().stream().anyMatch(d -> d.code() == EntityGenerationResult.Code.NO_PRIMARY_KEY));
		final TestDatabase database = TestDatabase.h2();
		try (final var loader = EntityGenerationCompiler.compile(generated, directory.resolve("nopk"))) {
			database.execute("CREATE TABLE \"MESSAGE\" (\"TEXT\" VARCHAR(30))");
			final Class<?> type = loader.loadClass("generated.Message");
			final var jdbc = SqlappJdbcClient.builder(database).schema(schema).register(type).build();
			final Object value = type.getConstructor().newInstance();
			set(value, "text", "hello");
			jdbc.insert(value);
			assertEquals("hello", get(jdbc.sql("SELECT * FROM \"MESSAGE\"").query(type).single(), "text"));
			assertThrows(WriteException.class, () -> jdbc.update(value));
			assertThrows(WriteException.class, () -> jdbc.delete(value));
		} finally {
			database.shutdown();
		}
	}

	@ParameterizedTest
	@CsvSource({ "false", "true" })
	void unresolvedEnumCompilesWithEntityAndBindsInBothEmbeddedEngines(final boolean hsql) throws Exception {
		final var schema = EntityGeneratorTest.schema(EntityGeneratorTest.table("EMPLOYEE"));
		schema.setName(null);
		final var result = EntityGenerator
				.generate(schema,
						EntityGenerationOptions.builder("generated")
								.override(EntityGeneratorTest.override("EMPLOYEE", null,
										Map.of("EMPLOYEE_NAME", EntityGeneratorTest.column(null, "custom.Status"))))
								.build());
		assertTrue(
				result.diagnostics().stream().anyMatch(d -> d.code() == EntityGenerationResult.Code.UNVERIFIED_TYPE));
		final TestDatabase database = hsql ? TestDatabase.hsql() : TestDatabase.h2();
		try (final var loader = EntityGenerationCompiler.compile(result, directory.resolve("enumcrud"),
				"custom/Status.java", "package custom; public enum Status { ACTIVE, CLOSED }")) {
			final Catalog catalog = new Catalog();
			catalog.getSchemas().add(schema);
			WriteFixture.create(database, SqlappJdbcClient.builder(database).build().dialect(), catalog);
			final Class<?> type = loader.loadClass("generated.Employee"), status = loader.loadClass("custom.Status");
			final var jdbc = SqlappJdbcClient.builder(database).schema(schema).register(type).build();
			final Object bean = type.getConstructor().newInstance();
			set(bean, "employeeName", status.getEnumConstants()[0]);
			jdbc.insert(bean);
			assertEquals(status.getEnumConstants()[0],
					get(jdbc.sql("SELECT * FROM \"EMPLOYEE\"").query(type).single(), "employeeName"));
			set(bean, "employeeName", status.getEnumConstants()[1]);
			jdbc.update(bean);
			assertEquals(status.getEnumConstants()[1],
					get(jdbc.sql("SELECT * FROM \"EMPLOYEE\"").query(type).single(), "employeeName"));
			jdbc.delete(bean);
		} finally {
			database.shutdown();
		}
	}

	private static Schema rowversion() {
		final Table table = new Table("versioned");
		table.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setNotNull(true).setIdentity(true));
		table.getColumns().add(new Column("name").setDataType(DataType.VARCHAR).setLength(30));
		table.getColumns().add(new Column("revision").setDataType(DataType.ROWVERSION).setNotNull(true));
		table.setPrimaryKey("pk_versioned", table.getColumns().get(0));
		table.getConstraints().addUniqueConstraint("uk_name", table.getColumns().get(1));
		final Schema schema = EntityGeneratorTest.schema(table);
		schema.setName(null);
		return schema;
	}

	@SuppressWarnings("unchecked")
	private static <T> T proxy(final Class<T> type, final InvocationHandler handler) {
		return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler);
	}

	@Test
	void generatedRowversionSqlServerBindingWritesBackOneGeneratedIdentityAndOmitsWrites() throws Exception {
		final Schema schema = rowversion();
		final var generated = EntityGenerator.generate(schema, EntityGeneratorTest.options());
		final List<String> statements = new ArrayList<>();
		final int[] keyReads = { 0 };
		final Connection connection = proxy(Connection.class, (p, m, a) -> switch (m.getName()) {
		case "getAutoCommit" -> false;
		case "prepareStatement" -> {
			statements.add((String) a[0]);
			yield proxy(PreparedStatement.class, (s, n, args) -> switch (n.getName()) {
			case "executeUpdate" -> 1;
			case "getGeneratedKeys" -> {
				keyReads[0]++;
				final var keys = new SimpleResultSet();
				keys.addColumn("GENERATED_KEYS", Types.BIGINT, 19, 0);
				keys.addRow(77L);
				yield keys;
			}
			default -> null;
			});
		}
		default -> null;
		});
		try (final var loader = EntityGenerationCompiler.compile(generated, directory.resolve("sqlserver"))) {
			final Class<?> type = loader.loadClass("generated.Versioned");
			assertNull(type.getDeclaredField("revision").getAnnotation(DbGenerated.class));
			assertNull(type.getDeclaredField("revision").getAnnotation(DbVersion.class));
			assertEquals(byte[].class, type.getDeclaredField("revision").getType());
			final var jdbc = SqlappJdbcClient.builder(ConnectionProvider.borrowed(connection)).schema(schema)
					.register(type).dialect(DialectResolver.getInstance().getDialect("Microsoft SQL Server", 16, 0))
					.build();
			final Object value = type.getConstructor().newInstance();
			set(value, "name", "A");
			set(value, "revision", new byte[] { 99 });
			jdbc.insert(value);
			assertEquals(77L, get(value, "id"));
			assertEquals(1, keyReads[0]);
			jdbc.update(value);
			jdbc.merge(value, WriteOptions.defaults().matchKey("name"));
			assertEquals(3, statements.size());
			assertTrue(statements.stream().noneMatch(sql -> sql.contains("revision")), statements.toString());
			assertArrayEquals(new byte[] { 99 }, (byte[]) get(value, "revision"));
		}
	}

	@Test
	void generatedRowversionTreeWritesAndSelectUseTheExistingBinding() throws Exception {
		final Schema schema = rowversion();
		final var result = EntityGenerator.generate(schema, EntityGeneratorTest.options());
		final TestDatabase database = TestDatabase.h2();
		try (final var loader = EntityGenerationCompiler.compile(result, directory.resolve("tree"))) {
			// H2 binary default is storage only; no SQL Server ROWVERSION semantics are
			// claimed.
			database.execute("CREATE TABLE \"versioned\" (\"id\" BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,"
					+ " \"name\" VARCHAR(30), \"revision\" VARBINARY(8) DEFAULT X'010203' NOT NULL)");
			final Class<?> type = loader.loadClass("generated.Versioned");
			final var jdbc = SqlappJdbcClient.builder(database).schema(schema).register(type).build();
			final Object value = type.getConstructor().newInstance();
			set(value, "name", "A");
			set(value, "revision", new byte[] { 99 });
			jdbc.insertTree(value);
			assertNotNull(get(value, "id"));
			assertTrue(database.preparedSql.stream().noneMatch(sql -> sql.contains("revision")),
					database.preparedSql.toString());
			final Object read = jdbc.sql("SELECT * FROM \"versioned\"").query(type).single();
			assertArrayEquals(new byte[] { 1, 2, 3 }, (byte[]) get(read, "revision"));
			jdbc.execute(type, session -> {
				session.select(type);
				assertTrue(session.next(type));
				final Object selected = session.getEntity(type);
				try {
					set(selected, "name", "B");
					set(selected, "revision", new byte[] { 88 });
				} catch (final Exception e) {
					throw new IllegalStateException(e);
				}
				database.preparedSql.clear();
				session.update(selected);
			});
			assertTrue(database.preparedSql.stream().noneMatch(sql -> sql.contains("revision")),
					database.preparedSql.toString());
			assertEquals("B", jdbc.sql("SELECT \"name\" FROM \"versioned\"").query(String.class).single());
		} finally {
			database.shutdown();
		}
	}

	private static Schema invisible(final boolean hiddenKey) {
		final Table table = new Table("HID");
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT).setNotNull(true).setHidden(hiddenKey));
		table.getColumns().add(new Column("NAME").setDataType(DataType.VARCHAR).setLength(30));
		table.getColumns().add(
				new Column("SECRET").setDataType(DataType.INT).setNotNull(true).setDefaultValue("5").setHidden(true));
		table.setPrimaryKey("PK_HID", table.getColumns().get(0));
		final Schema schema = EntityGeneratorTest.schema(table);
		schema.setName(null);
		return schema;
	}

	/**
	 * H2 INVISIBLE columns; an included one or a hidden key needs an explicit
	 * projection.
	 */
	@ParameterizedTest
	@CsvSource({ "false,false", "true,false", "false,true" })
	void hiddenColumnsFollowSelectStarAndDatabaseDefaults(final boolean included, final boolean hiddenKey)
			throws Exception {
		final Schema schema = invisible(hiddenKey);
		final var options = EntityGenerationOptions.builder("generated");
		if (included) {
			options.override(EntityGeneratorTest.override("HID", null,
					Map.of("SECRET", EntityGeneratorTest.column(null, null))));
		}
		final var generated = EntityGenerator.generate(schema, options.build());
		final TestDatabase database = TestDatabase.h2();
		try (final var loader = EntityGenerationCompiler.compile(generated, directory.resolve("hidden"))) {
			database.execute("CREATE TABLE \"HID\" (\"ID\" BIGINT " + (hiddenKey ? "INVISIBLE " : "")
					+ "NOT NULL PRIMARY KEY, \"NAME\" VARCHAR(30), \"SECRET\" INT INVISIBLE DEFAULT 5 NOT NULL)");
			final Class<?> type = loader.loadClass("generated.Hid");
			final var jdbc = SqlappJdbcClient.builder(database).schema(schema).register(type).build();
			final Object value = type.getConstructor().newInstance();
			set(value, "id", 1L);
			set(value, "name", "x");
			if (included) {
				set(value, "secret", 9);
			}
			jdbc.insert(value);
			assertEquals(included ? 9 : 5, jdbc.sql("SELECT \"SECRET\" FROM \"HID\"").query(Integer.class).single());
			final var all = jdbc.sql("SELECT * FROM \"HID\"").query(type);
			if (included || hiddenKey) {
				assertThrows(ResultMappingException.class, all::single);
			} else {
				assertEquals("x", get(all.single(), "name"));
			}
			final Object read = jdbc.sql("SELECT \"ID\", \"NAME\"" + (included ? ", \"SECRET\"" : "") + " FROM \"HID\"")
					.query(type).single();
			assertEquals(1L, get(read, "id"));
			set(read, "name", "y");
			jdbc.update(read);
			assertEquals("y", jdbc.sql("SELECT \"NAME\" FROM \"HID\"").query(String.class).single());
			assertEquals(included ? 9 : 5, jdbc.sql("SELECT \"SECRET\" FROM \"HID\"").query(Integer.class).single());
		} finally {
			database.shutdown();
		}
	}
}
