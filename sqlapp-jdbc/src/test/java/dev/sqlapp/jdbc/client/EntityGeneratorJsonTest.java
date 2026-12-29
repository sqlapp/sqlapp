/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.client.EntityGenerationOptions.ColumnOverride;
import dev.sqlapp.jdbc.client.EntityGenerationOptions.TableOverride;
import dev.sqlapp.jdbc.client.EntityGenerationOptions.TableSelector;
import dev.sqlapp.jdbc.client.EntityGenerationResult.Code;

public class EntityGeneratorJsonTest {

	public static class InvalidBody {
		public java.util.Map raw;
	}


	private static boolean deserializerConstructed;

	@tools.jackson.databind.annotation.JsonDeserialize(using = CustomReader.class)
	public static class AnnotatedBody {
		public String title;
	}

	public static class JsonEntity {
		@DbJson
		public AnnotatedBody body;
	}

	public static class CustomReader extends tools.jackson.databind.ValueDeserializer<AnnotatedBody> {
		public CustomReader() {
			deserializerConstructed = true;
		}

		@Override
		public AnnotatedBody deserialize(final tools.jackson.core.JsonParser parser,
				final tools.jackson.databind.DeserializationContext context) {
			parser.skipChildren();
			return new AnnotatedBody();
		}
	}

	@TempDir
	Path directory;

	private static Schema schema(final DataType storage) {
		final Table table = new Table("DOCUMENT");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("BODY").setDataType(storage).setLength(2000));
		table.setPrimaryKey("PK_DOCUMENT", table.getColumns().getFirst());
		return EntityGeneratorTest.schema(table);
	}

	private static ColumnOverride json(final String type, final Boolean ignore) {
		return new ColumnOverride(null, type, null, false, true, ignore);
	}

	private static EntityGenerationOptions options(final Map<String, ColumnOverride> columns) {
		return EntityGenerationOptions.builder("generated")
				.override(new TableOverride(new TableSelector("DOCUMENT"), null, columns)).build();
	}

	@Test
	void defaultsRemainRawStringsAndExplicitFalseKeepsExistingSource() {
		final Schema schema = schema(DataType.JSON);
		final var defaults = EntityGenerator.generate(schema, EntityGeneratorTest.options());
		final var scalar = EntityGenerator.generate(schema,
				options(Map.of("BODY", new ColumnOverride(null, null, null, false, false, null))));
		assertEquals(defaults, scalar);
		assertFalse(defaults.sources().getFirst().source().contains("DbJson"));
		assertEquals("java.lang.String", defaults.sources().getFirst().properties().get(1).javaType());
	}

	@ParameterizedTest
	@ValueSource(strings = { "java.util.Map<java.lang.String, java.lang.Object>",
			"java.util.List<java.util.Map<java.lang.String, java.lang.Integer[]>>[]", "byte[]", "int",
			"java.lang.String", "java.lang.Object" })
	void concreteJsonTypesCompileAndReuseTheRuntimeValidator(final String type) throws Exception {
		final Schema schema = schema(DataType.JSON);
		final var options = options(Map.of("BODY", json(type, true)));
		final var result = EntityGenerator.generate(schema, options);
		assertEquals(result, EntityGenerator.generate(schema, options));
		assertTrue(result.diagnostics().isEmpty(), result.diagnostics().toString());
		try (final var loader = EntityGenerationCompiler.compile(result, directory)) {
			final Class<?> entity = loader.loadClass("generated.Document");
			assertTrue(entity.getDeclaredField("body").getAnnotation(DbJson.class).ignoreUnknownProperties());
			assertTrue(result.sources().getFirst().properties().get(1).json());
			EntityBinding.compile(EntityMapping.of(entity), List.of(schema.getTables().getFirst()));
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "java.util.Map", "java.util.List", "java.util.Map<java.lang.Integer, java.lang.Object>",
			"java.util.Map<java.lang.String, ?>", "java.util.List<? extends java.lang.Number>",
			"java.util.List<int>", "java.util.HashMap<java.lang.String, java.lang.Object>", "java.util.Set<java.lang.String>",
			"java.lang.String; System.exit(0)", "java.lang.String<>", "java.lang.String<java.lang.Integer>",
			"java.lang.Runnable", "java.sql.Blob", "char[]", "example.Generic<java.lang.String>" })
	void rejectsInvalidJsonTypesBeforePublishing(final String type) {
		final var error = assertThrows(EntityGenerationException.class,
				() -> EntityGenerator.generate(schema(DataType.JSON), options(Map.of("BODY", json(type, null)))));
		assertTrue(error.getMessage().contains("BODY"));
		assertTrue(error.getMessage().contains("json/javaType"));
	}

	@Test
	void optionsAndColumnRolesAreValidatedTogether() {
		final Schema schema = schema(DataType.INT);
		final var choices = new LinkedHashMap<String, ColumnOverride>();
		choices.put("ID", json("java.lang.Integer", null));
		choices.put("BODY", json("java.lang.String", null));
		final var error = assertThrows(EntityGenerationException.class,
				() -> EntityGenerator.generate(schema, options(choices)));
		assertEquals(2, error.getErrors().size());
		assertTrue(error.getMessage().contains("primary keys"));
		assertTrue(error.getMessage().contains("textual"));
		assertThrows(EntityGenerationException.class, () -> EntityGenerator.generate(schema(DataType.JSON),
				options(Map.of("BODY", new ColumnOverride(null, null, null, false, null, false)))));
		assertThrows(EntityGenerationException.class, () -> EntityGenerator.generate(schema(DataType.JSON),
				options(Map.of("BODY", new ColumnOverride(null, null, true, false, true, null)))));
		assertThrows(EntityGenerationException.class, () -> EntityGenerator.generate(schema(DataType.JSON),
				options(Map.of("BODY", new ColumnOverride(null, null, null, true, true, null)))));
	}

	@Test
	void unresolvedTypesWarnAndIndependentErrorsStillAggregate() {
		final Schema schema = schema(DataType.JSON);
		final var choices = Map.of("BODY", json("java.util.Map<java.lang.String, example.Missing>", null));
		final var result = EntityGenerator.generate(schema, options(choices));
		assertEquals(Code.UNVERIFIED_TYPE, result.diagnostics().getFirst().code());
		schema.getTables().getFirst().getColumns().add(new Column("BROKEN").setDataType(DataType.STRUCT));
		final var error = assertThrows(EntityGenerationException.class,
				() -> EntityGenerator.generate(schema, options(choices)));
		assertTrue(error.getDiagnostics().stream().anyMatch(d -> d.code() == Code.UNVERIFIED_TYPE));
		assertTrue(error.getMessage().contains("BROKEN"));
	}

	@ParameterizedTest
	@CsvSource({ "false,false", "false,true", "true,false", "true,true" })
	void generatedMapAndBeanCrudWithoutProgrammaticJsonMapping(final boolean hsql, final boolean discovery)
			throws Exception {
		final TestDatabase database = hsql ? TestDatabase.hsql() : TestDatabase.h2();
		try {
			final Schema schema = schema(hsql ? DataType.VARCHAR : DataType.JSON);
			final Table table = schema.getTables().getFirst();
			table.getColumns().add(new Column("ATTRIBUTES").setDataType(hsql ? DataType.VARCHAR : DataType.JSON)
					.setLength(2000));
			final var choices = Map.of("BODY", json("generated.Body", true), "ATTRIBUTES",
					json("java.util.Map<java.lang.String, java.util.List<generated.Body>>", null));
			final var generated = EntityGenerator.generate(schema, options(choices));
			assertEquals(2, generated.diagnostics().stream().filter(d -> d.code() == Code.UNVERIFIED_TYPE).count());
			database.execute("CREATE SCHEMA IF NOT EXISTS APP");
			final String storage = hsql ? "VARCHAR(2000)" : "JSON";
			database.execute("CREATE TABLE APP.DOCUMENT (ID INT PRIMARY KEY, BODY " + storage
					+ ", ATTRIBUTES " + storage + ")");
			try (final var loader = EntityGenerationCompiler.compile(generated, directory, "generated/Body.java",
					"package generated; public class Body { public String title; public Body() {} }")) {
				final Class<?> type = loader.loadClass("generated.Document");
				final Class<?> bodyType = loader.loadClass("generated.Body");
				final var builder = SqlappJdbcClient.builder(database).register(type);
				if (discovery) {
					builder.register(EntityMapping.of(type).schema("APP"));
				} else {
					builder.schema(schema);
				}
				final var jdbc = builder.build();
				final Object bean = type.getConstructor().newInstance();
				final Object body = bodyType.getConstructor().newInstance();
				bodyType.getField("title").set(body, "one");
				type.getMethod("setId", Integer.class).invoke(bean, 1);
				type.getMethod("setBody", bodyType).invoke(bean, body);
				type.getMethod("setAttributes", Map.class).invoke(bean, Map.of("items", List.of(body)));
				jdbc.insert(bean);
				Object read = jdbc.find(type, 1).orElseThrow();
				assertEquals("one", bodyType.getField("title").get(type.getMethod("getBody").invoke(read)));
				final Map<?, ?> attributes = (Map<?, ?>) type.getMethod("getAttributes").invoke(read);
				assertEquals("one", bodyType.getField("title").get(((List<?>) attributes.get("items")).getFirst()));
				bodyType.getField("title").set(body, "two");
				jdbc.update(bean);
				read = jdbc.find(type, 1).orElseThrow();
				assertEquals("two", bodyType.getField("title").get(type.getMethod("getBody").invoke(read)));
				final String jsonLiteral = "'{\"title\":\"extra\",\"future\":1}'";
				database.execute("UPDATE APP.DOCUMENT SET BODY = " + (hsql ? "" : "JSON ") + jsonLiteral);
				read = jdbc.find(type, 1).orElseThrow();
				assertEquals("extra", bodyType.getField("title").get(type.getMethod("getBody").invoke(read)));
				jdbc.delete(bean);
				assertTrue(jdbc.find(type, 1).isEmpty());
			}
			final var verified = EntityGenerationOptions.builder("generated")
					.override(new TableOverride(new TableSelector("DOCUMENT"), null, choices))
					.validationClasspath(directory).build();
			assertTrue(EntityGenerator.generate(schema, verified).diagnostics().isEmpty());
		} finally {
			database.shutdown();
		}
	}
	@Test
	void availableBeanMembersUseTheRuntimeJsonRules() {
		final String type = InvalidBody.class.getCanonicalName();
		final var error = assertThrows(EntityGenerationException.class,
				() -> EntityGenerator.generate(schema(DataType.JSON), options(Map.of("BODY", json(type, null)))));
		assertTrue(error.getMessage().contains("Map"), error.getMessage());
	}

	@Test
	void classNamesCannotShadowPackagesInsideGenericArguments() {
		final var choices = Map.of("BODY", json("java.util.Map<java.lang.String, example.Body>", null));
		final var options = EntityGenerationOptions.builder("generated")
				.override(new TableOverride(new TableSelector("DOCUMENT"), "example", choices)).build();
		final var error = assertThrows(EntityGenerationException.class,
				() -> EntityGenerator.generate(schema(DataType.JSON), options));
		assertTrue(error.getErrors().stream().anyMatch(d -> d.code() == Code.NAME_COLLISION));
		assertTrue(error.getDiagnostics().stream().anyMatch(d -> d.code() == Code.UNVERIFIED_TYPE));
	}

	@Test
	void generationDoesNotInstantiateApplicationDeserializers() throws Exception {
		deserializerConstructed = false;
		final var result = EntityGenerator.generate(schema(DataType.JSON),
				options(Map.of("BODY", json(AnnotatedBody.class.getCanonicalName(), null))));
		assertTrue(result.diagnostics().isEmpty());
		assertFalse(deserializerConstructed);
		JsonPropertyCodec.of(JsonEntity.class, "body", JsonEntity.class.getDeclaredField("body"), null)
				.decode("{\"title\":\"ok\"}");
		assertTrue(deserializerConstructed);
	}

}
