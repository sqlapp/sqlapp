/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.*;
import static dev.sqlapp.jdbc.client.EntityGenerationResult.Code.*;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.*;
import dev.sqlapp.jdbc.client.EntityGenerationOptions.*;
import dev.sqlapp.jdbc.client.EntityGenerationResult.*;

class EntityGeneratorTest {
	@TempDir
	Path directory;

	static Table table(final String name) {
		final Table table = new Table(name);
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT).setNotNull(true).setIdentity(true));
		table.getColumns().add(new Column("EMPLOYEE_NAME").setDataType(DataType.VARCHAR).setLength(30));
		table.setPrimaryKey("PK_" + name, table.getColumns().get(0));
		return table;
	}

	static Schema schema(final Table... tables) {
		final Schema schema = new Schema("APP");
		for (final Table table : tables)
			schema.getTables().add(table);
		return schema;
	}

	static EntityGenerationOptions options() {
		return EntityGenerationOptions.builder("generated").build();
	}

	static TableOverride override(final String table, final String cls, final Map<String, ColumnOverride> columns) {
		return new TableOverride(new TableSelector(table), cls, columns);
	}

	static ColumnOverride column(final String property, final String type) {
		return new ColumnOverride(property, type, null, false);
	}

	@ParameterizedTest
	@CsvSource({ "EMPLOYEE_NAME,EmployeeName,employeeName", "employee_name,EmployeeName,employeeName",
			"employeeName,EmployeeName,employeeName", "URLName,URLName,urlName", "IPAddress,IPAddress,ipAddress",
			"123_PERSON,_123Person,_123Person", "日本_名前,日本名前,日本名前" })
	void naming(final String input, final String cls, final String property) {
		assertEquals(cls, EntityGenerationNames.camel(input, false));
		assertEquals(property, EntityGenerationNames.camel(input, true));
	}

	@Test
	void deterministicImmutableSourcesCompileAndInputKindsAgree() throws Exception {
		final Schema schema = schema(table("EMPLOYEE"));
		final Catalog catalog = new Catalog("SOURCE");
		catalog.getSchemas().add(schema);
		final Catalog before = catalog.clone();
		final var a = EntityGenerator.generate(schema, options());
		assertEquals(a, EntityGenerator.generate(catalog, options()));
		assertEquals(a, EntityGenerator.generate(catalog.getSchemas(), options()));
		assertEquals(before, catalog);
		final var source = a.sources().getFirst();
		assertEquals("generated/Employee.java", source.relativePath());
		assertFalse(source.source().contains("\r"));
		assertTrue(source.source().endsWith("\n"));
		assertFalse(source.source().startsWith("\uFEFF"));
		assertNull(source.mapping().catalog());
		assertNull(source.mapping().schema());
		assertThrows(UnsupportedOperationException.class, () -> a.sources().clear());
		assertThrows(UnsupportedOperationException.class, () -> source.properties().clear());
		try (final var loader = EntityGenerationCompiler.compile(a, directory.resolve("simple"))) {
			final Class<?> type = loader.loadClass("generated.Employee");
			assertEquals("EMPLOYEE", type.getAnnotation(DbTable.class).value());
			assertEquals("EMPLOYEE_NAME", type.getDeclaredField("employeeName").getAnnotation(DbColumn.class).value());
			assertEquals(Long.class, type.getDeclaredField("id").getType());
			assertNotNull(type.getDeclaredField("id").getAnnotation(DbGenerated.class));
			assertEquals(0, type.getDeclaredField("id").getAnnotation(DbId.class).order());
			assertNotNull(type.getConstructor());
			EntityBinding.compile(EntityMapping.of(type), List.of(schema.getTables().getFirst()));
		}
	}

	@Test
	void unsupportedNullAndEmptyInputsThrowTypedActionableErrors() {
		for (final DbCommonObject<?> input : new DbCommonObject<?>[] { null, new Table("wrong"),
				new Column("wrong") }) {
			final var e = assertThrows(EntityGenerationException.class,
					() -> EntityGenerator.generate(input, options()));
			assertTrue(e.getMessage().contains("Catalog, Schema or SchemaCollection"));
			assertEquals(INVALID_INPUT, e.getErrors().getFirst().code());
		}
		assertTrue(
				assertThrows(EntityGenerationException.class, () -> EntityGenerator.generate(new Schema(), options()))
						.getErrors().stream().anyMatch(e -> e.code() == NO_TABLES));
		assertTrue(assertThrows(EntityGenerationException.class,
				() -> EntityGenerator.generate(schema(table("A")),
						EntityGenerationOptions.builder("generated").table("missing").build()))
				.getErrors().stream().anyMatch(e -> e.code() == NO_TABLES));
		assertThrows(EntityGenerationException.class, () -> EntityGenerator.generate(schema(table("A")), null));
		final var empty = assertThrows(EntityGenerationException.class, () -> EntityGenerator
				.generate(schema(table("A")), EntityGenerationOptions.builder("generated").tables().build()));
		assertTrue(empty.getErrors().stream().anyMatch(e -> e.code() == NO_TABLES));
	}

	@Test
	void aggregatesErrorsAndWarningsAcrossTablesAndColumns() {
		final Table a = table("A");
		a.getColumns().add(new Column("PAYLOAD").setDataType(DataType.STRUCT));
		a.getColumns().add(new Column("STATE").setDataType(DataType.VARCHAR));
		final Table b = table("B");
		b.getColumns().add(new Column("ARRAY").setDataType(DataType.INT).setArrayDimension(1));
		final var opts = EntityGenerationOptions.builder("generated")
				.override(override("A", null, Map.of("STATE", column(null, "app.PendingStatus"))))
				.override(override("B", null, Map.of("EMPLOYEE_NAME", column("class", null)))).build();
		final var e = assertThrows(EntityGenerationException.class, () -> EntityGenerator.generate(schema(a, b), opts));
		assertEquals(3, e.getErrors().size(), e.getMessage());
		for (final String target : List.of("PAYLOAD", "ARRAY", "EMPLOYEE_NAME"))
			assertTrue(e.getMessage().contains(target), e.getMessage());
		assertTrue(e.getMessage().contains("javaType"));
		assertTrue(e.getDiagnostics().stream().anyMatch(d -> d.code() == UNVERIFIED_TYPE));
		assertThrows(UnsupportedOperationException.class, () -> e.getDiagnostics().clear());
	}

	@Test
	void temporalDefaultsAndTypeWideAndColumnOverridesDoNotChangeDataTypeDefaults() throws Exception {
		final Table t = table("T");
		final Map<DataType, Class<?>> defaults = new LinkedHashMap<>();
		for (final DataType dt : List.of(DataType.DATE, DataType.TIME, DataType.TIMESTAMP, DataType.DATETIME,
				DataType.SMALLDATETIME, DataType.TIME_WITH_TIMEZONE, DataType.TIMESTAMP_WITH_TIMEZONE)) {
			defaults.put(dt, dt.getDefaultClass());
			t.getColumns().add(new Column(dt.name()).setDataType(dt));
		}
		t.getColumns().add(new Column("DEC").setDataType(DataType.DECIMAL));
		t.getColumns().add(new Column("BIG").setDataType(DataType.DECIMAL));
		t.getColumns().add(new Column("FLAG").setDataType(DataType.BOOLEAN).setNotNull(true));
		final var opts = EntityGenerationOptions.builder("generated")
				.typeMapping(DataType.DECIMAL, "java.math.BigInteger")
				.override(override("T", null, Map.of("DEC", column(null, "java.math.BigDecimal")))).build();
		final var result = EntityGenerator.generate(schema(t), opts);
		try (final var loader = EntityGenerationCompiler.compile(result, directory.resolve("types"))) {
			final var cls = loader.loadClass("generated.T");
			assertEquals(java.time.LocalDate.class, cls.getDeclaredField("date").getType());
			assertEquals(java.time.LocalTime.class, cls.getDeclaredField("time").getType());
			for (final String n : List.of("timestamp", "datetime", "smalldatetime"))
				assertEquals(java.time.LocalDateTime.class, cls.getDeclaredField(n).getType());
			assertEquals(java.time.OffsetTime.class, cls.getDeclaredField("timeWithTimezone").getType());
			assertEquals(java.time.OffsetDateTime.class, cls.getDeclaredField("timestampWithTimezone").getType());
			assertEquals(java.math.BigDecimal.class, cls.getDeclaredField("dec").getType());
			assertEquals(java.math.BigInteger.class, cls.getDeclaredField("big").getType());
			assertEquals(Boolean.class, cls.getDeclaredField("flag").getType());
			assertNotNull(cls.getMethod("getFlag"));
		}
		defaults.forEach((type, value) -> assertEquals(value, type.getDefaultClass()));
	}

	@Test
	void compositeKeysUseKeyOrderAndUnmappedUnsupportedColumnsAreExcludedBeforeNamesAndTypes() throws Exception {
		final Table t = new Table("COMPOSITE");
		t.getColumns().add(new Column("FIRST").setDataType(DataType.INT));
		t.getColumns().add(new Column("SECOND").setDataType(DataType.INT));
		t.getColumns().add(new Column("!!!").setDataType(DataType.STRUCT).setNotNull(true));
		t.setPrimaryKey("PK", t.getColumns().get(1), t.getColumns().get(0));
		final var opts = EntityGenerationOptions.builder("generated")
				.override(override("COMPOSITE", null, Map.of("!!!", ColumnOverride.excludeColumn()))).build();
		final var result = EntityGenerator.generate(schema(t), opts);
		assertEquals(List.of(1, 0), result.sources().getFirst().properties().stream().map(Property::idOrder).toList());
		assertTrue(result.diagnostics().stream()
				.anyMatch(d -> d.code() == EXCLUDED_COLUMN && d.message().contains("NOT NULL")));
		try (final var loader = EntityGenerationCompiler.compile(result, directory.resolve("composite"))) {
			final var cls = loader.loadClass("generated.Composite");
			assertEquals(0, cls.getDeclaredField("second").getAnnotation(DbId.class).order());
			assertEquals(List.of("SECOND", "FIRST"), EntityBinding.compile(EntityMapping.of(cls), List.of(t)).keys()
					.stream().map(p -> p.column().getName()).toList());
		}
		assertThrows(EntityGenerationException.class,
				() -> EntityGenerator.generate(schema(t), EntityGenerationOptions.builder("generated")
						.override(override("COMPOSITE", null,
								Map.of("FIRST", ColumnOverride.excludeColumn(), "!!!", ColumnOverride.excludeColumn())))
						.build()));
	}

	@Test
	void qualificationUsesTheWholeInputAndExactCaseIdentity() {
		final Catalog c = new Catalog("C");
		final Schema a = new Schema("A"), b = new Schema("B");
		a.getTables().add(table("ITEM"));
		b.getTables().add(table("ITEM"));
		c.getSchemas().add(a);
		c.getSchemas().add(b);
		final var opts = EntityGenerationOptions.builder("generated").table(new TableSelector(null, "A", "ITEM"))
				.build();
		final var result = EntityGenerator.generate(c, opts);
		assertEquals("A", result.sources().getFirst().mapping().schema());
		assertNull(result.sources().getFirst().mapping().catalog());
		assertThrows(EntityGenerationException.class,
				() -> EntityGenerator.generate(c, EntityGenerationOptions.builder("generated").table("ITEM").build()));
		assertThrows(EntityGenerationException.class, () -> EntityGenerator.generate(c, EntityGenerationOptions
				.builder("generated").table(new TableSelector(null, "A", "ITEM")).schema(Qualification.NEVER).build()));
		final var always = EntityGenerator.generate(c,
				EntityGenerationOptions.builder("generated").table(new TableSelector(null, "A", "ITEM"))
						.catalog(Qualification.ALWAYS).schema(Qualification.ALWAYS).build());
		assertEquals("C", always.sources().getFirst().mapping().catalog());
		final Schema caseSchema = schema(table("item"), table("ITEM"));
		assertEquals("item",
				EntityGenerator.generate(caseSchema, EntityGenerationOptions.builder("generated").table("item").build())
						.sources().getFirst().table().name());
		// A SchemaCollection can contain explicit per-schema catalog identities.
		final SchemaCollection catalogs = new Catalog().getSchemas().clone();
		final Schema x = new Schema("S").setCatalogName("X"), y = new Schema("T").setCatalogName("Y");
		x.getTables().add(table("ITEM"));
		y.getTables().add(table("ITEM"));
		catalogs.add(x);
		catalogs.add(y);
		final var qualified = EntityGenerator.generate(catalogs, EntityGenerationOptions.builder("generated")
				.table(new TableSelector("X", "S", "ITEM")).schema(Qualification.NEVER).build());
		assertEquals("X", qualified.sources().getFirst().mapping().catalog());
	}

	@Test
	void contextualNamesUnicodeAndEscapedIdentifiersCompile() throws Exception {
		final Table t = new Table("quote\"\\\n\u0001");
		for (final String n : List.of("record", "sealed", "module", "yield", "var", "true?", "URLName", "IPAddress",
				"日本語", "0id", "x\"\\\n\u0001"))
			t.getColumns().add(new Column(n).setDataType(DataType.VARCHAR));
		final var result = EntityGenerator.generate(schema(t), EntityGenerationOptions.builder("generated.record")
				.override(override(t.getName(), "特殊Entity", Map.of("true?", column("truth", null)))).build());
		try (final var loader = EntityGenerationCompiler.compile(result, directory.resolve("unicode"))) {
			final var cls = loader.loadClass("generated.record.特殊Entity");
			assertEquals(t.getName(), cls.getAnnotation(DbTable.class).value());
			assertEquals(t.getColumns().get(t.getColumns().size() - 1).getName(),
					cls.getDeclaredField("x").getAnnotation(DbColumn.class).value());
			for (final String p : List.of("record", "sealed", "module", "yield", "var", "urlName", "ipAddress", "_0id"))
				assertNotNull(cls.getDeclaredField(p));
		}
		assertTrue(result.diagnostics().stream().anyMatch(d -> d.code() == NO_PRIMARY_KEY));
	}

	@Test
	void invalidNamesPortablePathsAndAccessorCollisionsFailWithoutSuffixes() {
		for (final String name : List.of("record", "var", "yield", "sealed", "permits", "class", "true", "null", "_",
				"a/b", "a.b"))
			assertThrows(EntityGenerationException.class, () -> EntityGenerator.generate(schema(table("T")),
					EntityGenerationOptions.builder("generated").override(override("T", name, Map.of())).build()),
					name);
		for (final String pkg : List.of("", "a..b", "true.p", "a/class", "int"))
			assertThrows(EntityGenerationException.class,
					() -> EntityGenerator.generate(schema(table("T")), EntityGenerationOptions.builder(pkg).build()));
		for (final String[] names : new String[][] { { "Foo", "foo" }, { "É", "E\u0301" } })
			assertTrue(assertThrows(EntityGenerationException.class,
					() -> EntityGenerator.generate(schema(table("A"), table("B")),
							EntityGenerationOptions.builder("generated").override(override("A", names[0], Map.of()))
									.override(override("B", names[1], Map.of())).build()))
					.getErrors().stream().anyMatch(e -> e.code() == NAME_COLLISION));
		assertThrows(EntityGenerationException.class,
				() -> EntityGenerator.generate(schema(table("A")),
						EntityGenerationOptions.builder("generated")
								.override(override("A", null,
										Map.of("ID", column("class", null), "EMPLOYEE_NAME", column("Class", null))))
								.build()));
		assertThrows(EntityGenerationException.class, () -> EntityGenerator.generate(schema(table("A")),
				EntityGenerationOptions.builder("generated").override(
						override("A", null, Map.of("ID", column("x", null), "EMPLOYEE_NAME", column("X", null))))
						.build()));
	}

	@Test
	void customTypesCanCompileTogetherOrValidateWithoutInitializing() throws Exception {
		final Schema schema = schema(table("EMPLOYEE"));
		final var opts = EntityGenerationOptions.builder("generated")
				.override(override("EMPLOYEE", null, Map.of("EMPLOYEE_NAME", column(null, "custom.Status")))).build();
		final var result = EntityGenerator.generate(schema, opts);
		assertTrue(result.diagnostics().stream().anyMatch(d -> d.code() == UNVERIFIED_TYPE));
		try (final var loader = EntityGenerationCompiler.compile(result, directory.resolve("enum"),
				"custom/Status.java",
				"package custom; public enum Status { ACTIVE; static { if (Boolean.parseBoolean(\"true\")) throw new Error(\"must not initialize\"); } }")) {
			assertNotNull(Class.forName("custom.Status", false, loader));
		}
		final var checked = EntityGenerator.generate(schema,
				EntityGenerationOptions.builder("generated").validationClasspath(directory.resolve("enum"))
						.override(override("EMPLOYEE", null, Map.of("EMPLOYEE_NAME", column(null, "custom.Status"))))
						.build());
		assertFalse(checked.diagnostics().stream().anyMatch(d -> d.code() == UNVERIFIED_TYPE));
		assertDoesNotThrow(() -> EntityGenerator.generate(schema,
				EntityGenerationOptions.builder("generated").validationClasspath(directory.resolve("enum"))
						.override(override("EMPLOYEE", null, Map.of("EMPLOYEE_NAME", column(null, "custom.Status[]"))))
						.build()));
		for (final String explicit : List.of("java.lang.Object", "java.sql.Blob")) {
			final var advanced = EntityGenerator.generate(schema, EntityGenerationOptions.builder("generated")
					.override(override("EMPLOYEE", null, Map.of("EMPLOYEE_NAME", column(null, explicit)))).build());
			assertTrue(advanced.diagnostics().stream().anyMatch(d -> d.code() == UNVERIFIED_TYPE));
		}
		for (final String bad : List.of("java.util.List<java.lang.String>", "java.lang.String; class Bad {}", "void"))
			assertThrows(EntityGenerationException.class,
					() -> EntityGenerator.generate(schema, EntityGenerationOptions.builder("generated")
							.override(override("EMPLOYEE", null, Map.of("EMPLOYEE_NAME", column(null, bad)))).build()),
					bad);
	}

	@Test
	void resolvedCustomConversionStaysUnverifiedAndPackageAccessUsesGeneratedPackage() throws Exception {
		final var result = EntityGenerator.generate(schema(table("EMPLOYEE")), options());
		try (final var loader = EntityGenerationCompiler.compile(result, directory.resolve("custom"),
				"custom/Value.java",
				"package custom; public class Value { static { if (Boolean.parseBoolean(\"true\")) throw new Error(\"must not initialize\"); } }",
				"generated/LocalStatus.java",
				"package generated; enum LocalStatus { ACTIVE; static { if (Boolean.parseBoolean(\"true\")) throw new Error(\"must not initialize\"); } }")) {
			assertNotNull(Class.forName("custom.Value", false, loader));
		}
		final Table unknown = table("OTHER_TABLE");
		unknown.getColumns().add(new Column("DATA").setDataType(DataType.OTHER).setDataTypeName("MY_UNKNOWN_TYPE"));
		final var unsupported = assertThrows(EntityGenerationException.class,
				() -> EntityGenerator.generate(schema(unknown), options()));
		assertTrue(unsupported.getMessage().contains("MY_UNKNOWN_TYPE"));
		final var explicit = EntityGenerator.generate(schema(unknown), EntityGenerationOptions.builder("generated")
				.override(override("OTHER_TABLE", null, Map.of("DATA", column(null, "java.lang.String")))).build());
		assertTrue(explicit.diagnostics().stream().anyMatch(d -> d.code() == UNVERIFIED_TYPE));
		final var custom = EntityGenerator.generate(schema(table("EMPLOYEE")),
				EntityGenerationOptions.builder("generated").validationClasspath(directory.resolve("custom"))
						.override(override("EMPLOYEE", null, Map.of("EMPLOYEE_NAME", column(null, "custom.Value"))))
						.build());
		assertTrue(custom.diagnostics().stream()
				.anyMatch(d -> d.code() == UNVERIFIED_TYPE && d.message().contains("runtime converter")));
		final var local = EntityGenerator.generate(schema(table("EMPLOYEE")),
				EntityGenerationOptions.builder("generated").validationClasspath(directory.resolve("custom")).override(
						override("EMPLOYEE", null, Map.of("EMPLOYEE_NAME", column(null, "generated.LocalStatus"))))
						.build());
		assertFalse(local.diagnostics().stream().anyMatch(d -> d.code() == UNVERIFIED_TYPE));
		try (final var loader = EntityGenerationCompiler.compile(local, directory.resolve("localcompiled"),
				"generated/LocalStatus.java", "package generated; enum LocalStatus { ACTIVE }")) {
			assertTrue(loader.loadClass("generated.Employee").getDeclaredField("employeeName").getType().isEnum());
		}
		assertThrows(EntityGenerationException.class, () -> EntityGenerator.generate(schema(table("EMPLOYEE")),
				EntityGenerationOptions.builder("elsewhere").validationClasspath(directory.resolve("custom")).override(
						override("EMPLOYEE", null, Map.of("EMPLOYEE_NAME", column(null, "generated.LocalStatus"))))
						.build()));
	}

	@Test
	void generatedMarkersAndReadOnlyDiagnosticsFollowSchemaOnly() {
		final Table t = table("T");
		t.getColumns().add(new Column("RV").setDataType(DataType.ROWVERSION).setNotNull(true));
		t.getColumns().add(new Column("CALC").setDataType(DataType.INT).setFormula("1"));
		t.getColumns().add(new Column("SEQ").setDataType(DataType.BIGINT).setSequenceName("S"));
		t.getColumns().add(new Column("DEF").setDataType(DataType.INT).setDefaultValue("1").setNotNull(true));
		final var opts = EntityGenerationOptions.builder("generated")
				.override(override("T", null, Map.of("EMPLOYEE_NAME", new ColumnOverride(null, null, true, false))))
				.build();
		final var result = EntityGenerator.generate(schema(t), opts);
		final var props = result.sources().getFirst().properties();
		assertFalse(props.stream().filter(p -> p.column().equals("RV")).findFirst().orElseThrow().generated());
		assertFalse(props.stream().filter(p -> p.column().equals("RV")).findFirst().orElseThrow().writable());
		assertTrue(props.stream().filter(p -> p.column().equals("SEQ")).findFirst().orElseThrow().generated());
		for (final var code : List.of(ROWVERSION, COMPUTED_COLUMN, DATABASE_DEFAULT, TREE_GENERATED_COLUMN,
				IDENTITY_WITH_OTHER_GENERATED))
			assertTrue(result.diagnostics().stream().anyMatch(d -> d.code() == code), code.toString());
		for (final String c : List.of("RV", "ID", "SEQ"))
			assertThrows(EntityGenerationException.class, () -> EntityGenerator.generate(schema(t),
					EntityGenerationOptions.builder("generated")
							.override(override("T", null, Map.of(c, new ColumnOverride(null, null, false, false))))
							.build()));
		assertThrows(EntityGenerationException.class, () -> EntityGenerator.generate(schema(t),
				EntityGenerationOptions.builder("generated")
						.override(override("T", null, Map.of("RV", new ColumnOverride(null, null, true, false))))
						.build()));
	}

	@Test
	void scalarDefaultsArraysAndPrimitiveOverridesCompile() throws Exception {
		final Table table = new Table("SCALARS");
		for (final DataType type : List.of(DataType.CHAR, DataType.CLOB, DataType.NCLOB, DataType.BLOB, DataType.BINARY,
				DataType.DECIMAL, DataType.BOOLEAN, DataType.INT, DataType.INTERVAL_YEAR_TO_MONTH,
				DataType.INTERVAL_DAY_TO_SECOND, DataType.UUID, DataType.JSON))
			table.getColumns().add(new Column(type.name()).setDataType(type));
		final var result = EntityGenerator.generate(schema(table),
				EntityGenerationOptions.builder("generated")
						.override(override("SCALARS", null, Map.of("INT", column("number", "int"), "CHAR",
								column("characterText", null), "BOOLEAN", column("flag", null))))
						.build());
		try (final var loader = EntityGenerationCompiler.compile(result, directory.resolve("scalars"))) {
			final Class<?> type = loader.loadClass("generated.Scalars");
			for (final String field : List.of("characterText", "clob", "nclob", "json"))
				assertEquals(String.class, type.getDeclaredField(field).getType());
			assertEquals(byte[].class, type.getDeclaredField("blob").getType());
			assertEquals(byte[].class, type.getDeclaredField("binary").getType());
			assertEquals(java.math.BigDecimal.class, type.getDeclaredField("decimal").getType());
			assertEquals(Integer.class, type.getDeclaredField("number").getType());
			assertEquals(dev.sqlapp.data.interval.IntervalValue.class,
					type.getDeclaredField("intervalDayToSecond").getType());
		}
	}

	@Test
	void sourceOrderFingerprintsAndNoFilesAreDeterministic() throws Exception {
		final Schema schema = schema(table("B"), table("A"));
		final var a = EntityGenerator.generate(schema, options());
		java.util.Collections.swap(schema.getTables(), 0, 1);
		final var b = EntityGenerator.generate(schema, options());
		assertEquals(a, b);
		assertEquals(List.of("A", "B"), a.sources().stream().map(s -> s.table().name()).toList());
		final var custom = EntityGenerationOptions.builder("generated").validationClasspath(directory.resolve("absent"))
				.override(override("A", null, Map.of("EMPLOYEE_NAME", column(null, "custom.NotYetCompiled")))).build();
		assertTrue(EntityGenerator.generate(schema, custom).diagnostics().stream()
				.anyMatch(d -> d.code() == UNVERIFIED_TYPE));
		try (final var files = java.nio.file.Files.list(directory)) {
			assertEquals(0, files.count());
		}
		assertFalse(java.nio.file.Files.exists(directory.resolve("absent")));
	}

	@Test
	void selectionOverrideAndEmptyMappingValidation() {
		final Schema s = schema(table("A"));
		final View v = new View("V");
		s.getViews().add(v);
		s.getTables().add(new Table("TMP").setTableType(Table.TableType.Temporary));
		assertTrue(EntityGenerator.generate(s, options()).diagnostics().stream()
				.anyMatch(d -> d.code() == EXCLUDED_TABLE && d.message().contains("View")));
		assertTrue(assertThrows(EntityGenerationException.class,
				() -> EntityGenerator.generate(s, EntityGenerationOptions.builder("generated").table("TMP").build()))
				.getMessage().contains("Temporary"));
		assertThrows(EntityGenerationException.class,
				() -> EntityGenerator.generate(s, EntityGenerationOptions.builder("generated").table("V").build()));
		for (final var opts : List.of(EntityGenerationOptions.builder("generated").table("A").table("A").build(),
				EntityGenerationOptions.builder("generated")
						.override(override("A", null, Map.of("unknown", column(null, "java.lang.String")))).build(),
				EntityGenerationOptions.builder("generated").typeMapping(DataType.INT, "java.lang.Integer")
						.typeMapping(DataType.INT, "java.lang.Long").build(),
				EntityGenerationOptions.builder("generated").override(override("A", null, Map.of()))
						.override(override("A", null, Map.of())).build(),
				EntityGenerationOptions.builder("generated")
						.override(
								override("A", null, Map.of("EMPLOYEE_NAME", new ColumnOverride("x", null, null, true))))
						.build()))
			assertThrows(EntityGenerationException.class, () -> EntityGenerator.generate(s, opts));
		final Table noColumns = new Table("EMPTY");
		assertThrows(EntityGenerationException.class, () -> EntityGenerator.generate(schema(noColumns), options()));
		final Table only = new Table("ONLY");
		only.getColumns().add(new Column("X").setDataType(DataType.STRUCT));
		assertThrows(EntityGenerationException.class,
				() -> EntityGenerator.generate(schema(only), EntityGenerationOptions.builder("generated")
						.override(override("ONLY", null, Map.of("X", ColumnOverride.excludeColumn()))).build()));
	}

	private static List<Code> codes(final EntityGenerationResult result, final String column) {
		return result.diagnostics().stream().filter(d -> column.equals(d.column())).map(Diagnostic::code).toList();
	}

	private static List<String> columns(final EntityGenerationResult result) {
		return result.sources().getFirst().properties().stream().map(Property::column).toList();
	}

	@Test
	void hiddenColumnsAreOmittedWithoutValidationUnlessOverriddenOrKeys() {
		final Table table = table("T");
		table.getColumns().add(new Column("SECRET").setDataType(DataType.INT).setHidden(true));
		// Neither the derived name nor the type of an omitted column is checked.
		table.getColumns().add(new Column("CLASS").setDataType(DataType.VARCHAR).setHidden(true));
		table.getColumns().add(new Column("PAYLOAD").setDataType(DataType.STRUCT).setHidden(true));
		final var omitted = EntityGenerator.generate(schema(table), EntityGenerationOptions.builder("generated")
				.typeMapping(DataType.INT, "java.lang.Long").override(override("T", "Renamed", Map.of())).build());
		assertEquals(List.of("ID", "EMPLOYEE_NAME"), columns(omitted));
		for (final String column : List.of("SECRET", "CLASS", "PAYLOAD")) {
			assertEquals(List.of(HIDDEN_COLUMN_EXCLUDED), codes(omitted, column), column);
		}
		final var included = EntityGenerator.generate(schema(table), EntityGenerationOptions.builder("generated")
				.override(override("T", null, Map.of("SECRET", column(null, null)))).build());
		assertEquals(List.of("ID", "EMPLOYEE_NAME", "SECRET"), columns(included));
		assertEquals(List.of(HIDDEN_COLUMN_INCLUDED), codes(included, "SECRET"));
		final var excluded = EntityGenerator.generate(schema(table), EntityGenerationOptions.builder("generated")
				.override(override("T", null, Map.of("SECRET", ColumnOverride.excludeColumn()))).build());
		assertEquals(List.of(EXCLUDED_COLUMN), codes(excluded, "SECRET"));
		table.getColumns().get("ID").setHidden(true);
		final var key = EntityGenerator.generate(schema(table), options());
		assertEquals(List.of("ID", "EMPLOYEE_NAME"), columns(key));
		assertTrue(codes(key, "ID").contains(HIDDEN_COLUMN_INCLUDED));
		assertThrows(EntityGenerationException.class,
				() -> EntityGenerator.generate(schema(table), EntityGenerationOptions.builder("generated")
						.override(override("T", null, Map.of("ID", ColumnOverride.excludeColumn()))).build()));
	}

	@Test
	void explicitDefaultTypesAreNotReportedAsUnverified() {
		final Table table = table("T");
		table.getColumns().add(new Column("AMOUNT").setDataType(DataType.DECIMAL));
		table.getColumns().add(new Column("DAY").setDataType(DataType.DATE));
		table.getColumns().add(new Column("QTY").setDataType(DataType.INT));
		table.getColumns().add(new Column("OLD_DAY").setDataType(DataType.DATE));
		final var result = EntityGenerator
				.generate(schema(table),
						EntityGenerationOptions.builder("generated")
								.typeMapping(DataType.DECIMAL, "java.math.BigDecimal")
								.typeMapping(DataType.DATE, "java.time.LocalDate")
								.override(override("T", null,
										Map.of("QTY", column(null, "int"), "OLD_DAY", column(null, "java.sql.Date"))))
								.build());
		for (final String column : List.of("AMOUNT", "DAY", "QTY")) {
			assertFalse(codes(result, column).contains(UNVERIFIED_TYPE), column);
		}
		// The legacy DataType default is not the generator default.
		assertTrue(codes(result, "OLD_DAY").contains(UNVERIFIED_TYPE));
	}

	@Test
	void autoIncrementTypesWithoutGenerationMetadataAreReportedButNotInferred() {
		final Table table = table("T");
		table.getColumns().add(new Column("PLAIN").setDataType(DataType.BIGSERIAL));
		table.getColumns().add(new Column("SEQ").setDataType(DataType.SERIAL).setSequenceName("S"));
		final var plain = EntityGenerator.generate(schema(table), options());
		assertTrue(codes(plain, "PLAIN").contains(AUTO_INCREMENT_TYPE_WITHOUT_GENERATION));
		assertFalse(codes(plain, "SEQ").contains(AUTO_INCREMENT_TYPE_WITHOUT_GENERATION));
		assertEquals(List.of(true, false, false, true),
				plain.sources().getFirst().properties().stream().map(Property::generated).toList());
		for (final boolean generated : new boolean[] { true, false }) {
			final var stated = EntityGenerator.generate(schema(table),
					EntityGenerationOptions.builder("generated").override(
							override("T", null, Map.of("PLAIN", new ColumnOverride(null, null, generated, false))))
							.build());
			assertFalse(codes(stated, "PLAIN").contains(AUTO_INCREMENT_TYPE_WITHOUT_GENERATION));
			assertEquals(generated, stated.sources().getFirst().properties().get(2).generated());
		}
	}
}
