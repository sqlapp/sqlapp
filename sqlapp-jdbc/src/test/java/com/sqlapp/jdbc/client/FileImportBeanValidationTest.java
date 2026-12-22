/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Time;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import jakarta.validation.Valid;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * Tests for opt-in Jakarta Bean Validation and custom ImportValueValidator SPI.
 */
class FileImportBeanValidationTest {

	interface OnImport {
	}

	interface WebOnly {
	}

	enum Status {
		ACTIVE, INACTIVE
	}

	@Target({ ElementType.FIELD, ElementType.RECORD_COMPONENT })
	@Retention(RetentionPolicy.RUNTIME)
	@Constraint(validatedBy = PrefixValidator.class)
	@interface StartsWith {
		String value();

		String message() default "must start with {value}";

		Class<?>[] groups() default {};

		Class<? extends Payload>[] payload() default {};
	}

	public static class PrefixValidator implements ConstraintValidator<StartsWith, String> {
		private String prefix;

		@Override
		public void initialize(final StartsWith annotation) {
			this.prefix = annotation.value();
		}

		@Override
		public boolean isValid(final String value, final ConstraintValidatorContext context) {
			return value == null || value.startsWith(prefix);
		}
	}

	@Target(ElementType.TYPE)
	@Retention(RetentionPolicy.RUNTIME)
	@Constraint(validatedBy = AlwaysValidClassValidator.class)
	@interface DummyClassConstraint {
		String message() default "class error";

		Class<?>[] groups() default {};

		Class<? extends Payload>[] payload() default {};
	}

	public static class AlwaysValidClassValidator implements ConstraintValidator<DummyClassConstraint, Object> {
		@Override
		public boolean isValid(final Object value, final ConstraintValidatorContext context) {
			return true;
		}
	}

	@DbTable("product")
	public record ProductRecord(@DbId @NotBlank @StartsWith("P-") @Size(min = 3, max = 10) String code,
			@NotBlank @Size(min = 2, max = 20) String name, @Email String email,
			@Positive @Digits(integer = 5, fraction = 2) BigDecimal price, @Min(1) @Max(99) int qty,
			@NotNull Status status, @NotNull UUID externalId) {
	}

	@DbTable("product")
	public static class ProductBean {
		@DbId
		@NotBlank(groups = { jakarta.validation.groups.Default.class, OnImport.class })
		@Pattern(regexp = "[A-Z]{2}-[0-9]{2}", groups = OnImport.class)
		private String code;
		@NotBlank
		private String name;
		@Min(1)
		private int qty;
		@DbTransient
		@NotBlank
		private String displayName;
		private transient String runtimeOnly;

		public ProductBean() {
		}

		public String getCode() {
			return code;
		}

		public void setCode(final String code) {
			this.code = code;
		}

		public String getName() {
			return name;
		}

		public void setName(final String name) {
			this.name = name;
		}

		public int getQty() {
			return qty;
		}

		public void setQty(final int qty) {
			this.qty = qty;
		}

		public String getDisplayName() {
			return displayName;
		}

		public void setDisplayName(final String displayName) {
			this.displayName = displayName;
		}

		public String getRuntimeOnly() {
			return runtimeOnly;
		}

		public void setRuntimeOnly(final String runtimeOnly) {
			this.runtimeOnly = runtimeOnly;
		}
	}

	@DbTable("product")
	@DummyClassConstraint(groups = WebOnly.class)
	public static class ClassConstrainedBean {
		@DbId
		@NotBlank(groups = { OnImport.class, WebOnly.class })
		private String code;
		private String name;

		public ClassConstrainedBean() {
		}

		public String getCode() {
			return code;
		}

		public void setCode(final String code) {
			this.code = code;
		}

		public String getName() {
			return name;
		}

		public void setName(final String name) {
			this.name = name;
		}
	}

	@DbTable("product")
	public static class GetterCrossCheckBean {
		@DbId
		@NotBlank(groups = { jakarta.validation.groups.Default.class, OnImport.class })
		private String code;
		private String name;

		public GetterCrossCheckBean() {
		}

		public String getCode() {
			return code;
		}

		public void setCode(final String code) {
			this.code = code;
		}

		public String getName() {
			return name;
		}

		public void setName(final String name) {
			this.name = name;
		}

		@AssertTrue(groups = WebOnly.class)
		public boolean isPeriodValid() {
			return true;
		}

		public List<@NotBlank(groups = WebOnly.class) String> getTags() {
			return List.of();
		}
	}

	@DbTable("parent_doc")
	public static class ParentWithChildren {
		@DbId
		@NotBlank
		private String code;
		@Valid
		@NotEmpty
		@DbChildren
		private List<ChildItem> items = new ArrayList<>();

		public ParentWithChildren() {
		}

		public String getCode() {
			return code;
		}

		public void setCode(final String code) {
			this.code = code;
		}

		public List<ChildItem> getItems() {
			return items;
		}

		public void setItems(final List<ChildItem> items) {
			this.items = items;
		}
	}

	@DbTable("child_item")
	public static class ChildItem {
		@DbId
		private Long id;
		private String parentCode;

		public ChildItem() {
		}

		public Long getId() {
			return id;
		}

		public void setId(final Long id) {
			this.id = id;
		}

		public String getParentCode() {
			return parentCode;
		}

		public void setParentCode(final String parentCode) {
			this.parentCode = parentCode;
		}
	}

	@DbTable("product")
	public static class CascadedColumnBean {
		@DbId
		@Valid
		private String code;

		public CascadedColumnBean() {
		}

		public String getCode() {
			return code;
		}

		public void setCode(final String code) {
			this.code = code;
		}
	}

	@DbTable("product")
	public static class ContainerColumnBean {
		@DbId
		private String code;
		@DbColumn("name")
		private List<@NotBlank String> tags;

		public ContainerColumnBean() {
		}

		public String getCode() {
			return code;
		}

		public void setCode(final String code) {
			this.code = code;
		}

		public List<String> getTags() {
			return tags;
		}

		public void setTags(final List<String> tags) {
			this.tags = tags;
		}
	}

	@DbTable("strict_types")
	public record StrictTypesEntity(@DbId @NotBlank String code, @Max(10) Integer intFromDecimal, @NotNull Time sqlTime,
			@NotNull Timestamp sqlTimestamp, Boolean unconstrainedBoolFromChar) {
	}

	@DbTable("numeric_precision")
	public record NumericPrecisionEntity(@DbId @NotBlank String code, @Positive Double doubleFromDecimal,
			@Positive Float floatFromDecimal, @Min(16777217) BigDecimal decimalFromReal) {
	}

	@DbTable("incompatible_types")
	public record IncompatibleConstrainedEntity(@DbId String code,
			@NotNull @DbColumn("unconstrained_bool_from_char") Boolean boolFromChar) {
	}

	@TempDir
	Path root;
	TestDatabase database;
	Catalog catalog;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
		catalog = createCatalog();
		WriteFixture.create(database, SqlappJdbcClient.builder(database).build().dialect(), catalog);
	}

	@AfterEach
	void tearDown() throws Exception {
		database.shutdown();
	}

	private static Catalog createCatalog() {
		final Catalog catalog = new Catalog();
		final Schema schema = new Schema();
		catalog.getSchemas().add(schema);

		final Table product = new Table("product");
		product.getColumns().add(col("code", DataType.VARCHAR, 10, null, true));
		product.getColumns().add(col("name", DataType.VARCHAR, 100, null, false));
		product.getColumns().add(col("email", DataType.VARCHAR, 100, null, false));
		product.getColumns().add(col("price", DataType.DECIMAL, 10, 2, false));
		product.getColumns().add(col("qty", DataType.INT, null, null, false));
		product.getColumns().add(col("status", DataType.VARCHAR, 20, null, false));
		product.getColumns().add(col("external_id", DataType.CHAR, 36, null, false));
		product.getColumns().add(col("unmapped_col", DataType.VARCHAR, 50, null, false));
		product.setPrimaryKey("pk_product", product.getColumns().get("code"));
		schema.getTables().add(product);

		final Table parent = new Table("parent_doc");
		parent.getColumns().add(col("code", DataType.VARCHAR, 20, null, true));
		parent.setPrimaryKey("pk_parent_doc", parent.getColumns().get("code"));
		schema.getTables().add(parent);

		final Table child = new Table("child_item");
		child.getColumns().add(col("id", DataType.BIGINT, null, null, true));
		child.getColumns().add(col("parent_code", DataType.VARCHAR, 20, null, true));
		child.setPrimaryKey("pk_child_item", child.getColumns().get("id"));
		child.getConstraints().addForeignKeyConstraint("fk_child_parent", child.getColumns().get("parent_code"),
				parent.getColumns().get("code"));
		schema.getTables().add(child);

		final Table strict = new Table("strict_types");
		strict.getColumns().add(col("code", DataType.VARCHAR, 20, null, true));
		strict.getColumns().add(col("int_from_decimal", DataType.DECIMAL, 10, 2, false));
		strict.getColumns().add(col("sql_time", DataType.TIME, 3, null, false));
		strict.getColumns().add(col("sql_timestamp", DataType.TIMESTAMP, 3, null, false));
		strict.getColumns().add(col("unconstrained_bool_from_char", DataType.CHAR, 1, null, false));
		strict.setPrimaryKey("pk_strict_types", strict.getColumns().get("code"));
		schema.getTables().add(strict);

		final Table numericPrecision = new Table("numeric_precision");
		numericPrecision.getColumns().add(col("code", DataType.VARCHAR, 20, null, true));
		numericPrecision.getColumns().add(col("double_from_decimal", DataType.DECIMALFLOAT, 34, null, false));
		numericPrecision.getColumns().add(col("float_from_decimal", DataType.DECIMAL, 12, 0, false));
		numericPrecision.getColumns().add(col("decimal_from_real", DataType.REAL, null, null, false));
		numericPrecision.setPrimaryKey("pk_numeric_precision", numericPrecision.getColumns().get("code"));
		schema.getTables().add(numericPrecision);

		final Table incompatible = new Table("incompatible_types");
		incompatible.getColumns().add(col("code", DataType.VARCHAR, 20, null, true));
		incompatible.getColumns().add(col("unconstrained_bool_from_char", DataType.CHAR, 1, null, false));
		incompatible.setPrimaryKey("pk_incompatible_types", incompatible.getColumns().get("code"));
		schema.getTables().add(incompatible);

		return catalog;
	}

	private static Column col(final String name, final DataType type, final Integer length, final Integer scale,
			final boolean notNull) {
		final Column c = new Column(name);
		c.setDataType(type);
		if (length != null) {
			c.setLength(length.longValue());
		}
		if (scale != null) {
			c.setScale(scale);
		}
		c.setNotNull(notNull);
		return c;
	}

	private SqlappJdbcClient client(final Class<?>... types) {
		return SqlappJdbcClient.builder(database).schema(catalog).register(types).build();
	}

	private Path write(final String name, final String content) throws IOException {
		final Path file = root.resolve(name);
		Files.createDirectories(file.getParent());
		return Files.writeString(file, content, StandardCharsets.UTF_8);
	}

	// ---- standard constraints, custom constraint, record, reuse, opt-in --------

	@Test
	void standardAndCustomConstraintsWithRecordAndReuse() throws Exception {
		final SqlappJdbcClient jdbc = client(ProductRecord.class);
		final String validUuid = UUID.randomUUID().toString();
		final Path ok = write("ok.csv", "code,name,email,price,qty,status,external_id,unmapped_col\n"
				+ "P-01,Pen,a@example.com,12.50,5,ACTIVE," + validUuid + ",extra\n");

		final FileImport imp = jdbc.importFile(ok).into(ProductRecord.class).valueValidator(BeanValidation.defaults());
		// Validate then merge on the same FileImport instance (reusable defaults
		// factory).
		assertTrue(imp.validate(ImportOperation.MERGE).isValid());
		final ImportResult result = imp.merge();
		assertEquals(1, result.getReadRows());
		assertEquals(1, jdbc.sql("SELECT COUNT(*) FROM \"product\"").query(Long.class).single());

		// Without valueValidator(...), Bean Validation does not run even with
		// annotations.
		final Path badWithoutBv = write("nobv.csv", "code,name,email,price,qty,status,external_id\n"
				+ "BAD,x,not-email,-5.00,500,ACTIVE," + validUuid + "\n");
		jdbc.importFile(badWithoutBv).into(ProductRecord.class).insert();
		assertEquals(2, jdbc.sql("SELECT COUNT(*) FROM \"product\"").query(Long.class).single());
	}

	@Test
	void reportsViolationsDeterministicallyOmitsValueInToStringAndWritesNothing() throws Exception {
		final SqlappJdbcClient jdbc = client(ProductRecord.class);
		final Path bad = write("bad.csv", "code,name,email,price,qty,status,external_id\n"
				+ "X,A,not-an-email,-1.00,100,ACTIVE," + UUID.randomUUID() + "\n");

		final ImportReport report = jdbc.importFile(bad).into(ProductRecord.class)
				.valueValidator(BeanValidation.defaults()).validate(ImportOperation.INSERT);
		assertFalse(report.isValid());
		assertTrue(report.isComplete());
		// code="X" violates both @Size(min=3) and @StartsWith("P-"), sorted by
		// annotation class name:
		// com.sqlapp...StartsWith comes before jakarta.validation.constraints.Size
		final List<ImportError> codeErrors = report.getErrors().stream().filter(e -> "code".equals(e.column()))
				.toList();
		assertEquals(2, codeErrors.size());
		assertEquals(ImportError.Code.CONSTRAINT_VIOLATION, codeErrors.get(0).code());
		assertTrue(codeErrors.get(0).detail().contains("P-"), codeErrors.get(0).detail());
		assertEquals("X", codeErrors.get(0).value());
		assertFalse(codeErrors.get(0).toString().contains("X"));

		final ImportValidationException ex = assertThrows(ImportValidationException.class, () -> jdbc.importFile(bad)
				.into(ProductRecord.class).valueValidator(BeanValidation.defaults()).insert());
		assertEquals(report.getErrors(), ex.getReport().getErrors());
		assertFalse(ex.getMessage().contains("not-an-email"));
		assertEquals(0, jdbc.sql("SELECT COUNT(*) FROM \"product\"").query(Long.class).single());
	}

	@Test
	void validationGroupsAndCallerSuppliedValidator() throws Exception {
		final SqlappJdbcClient jdbc = client(ProductBean.class);
		final Path file = write("groups.csv", "code,name\nAB-12,Item\nBAD,Item\n");
		try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
			final Validator validator = factory.getValidator();
			// Default group does not check @Pattern(groups = OnImport.class)
			assertTrue(jdbc.importFile(file).into(ProductBean.class).valueValidator(BeanValidation.of(validator))
					.validate(ImportOperation.INSERT).isValid());
			// OnImport group checks @Pattern
			final ImportReport report = jdbc.importFile(file).into(ProductBean.class)
					.valueValidator(BeanValidation.of(validator, OnImport.class)).validate(ImportOperation.INSERT);
			assertFalse(report.isValid());
			assertEquals(1, report.getErrors().size());
			assertEquals(3, report.getErrors().get(0).line());
			assertEquals("code", report.getErrors().get(0).column());
			assertEquals(ImportError.Code.CONSTRAINT_VIOLATION, report.getErrors().get(0).code());
		}
	}

	// ---- partial columns, NULL on primitive vs reference, Schema overlap -------

	@Test
	void partialUpdateAndSparseJsonlDoNotFailOnOmittedNotBlankColumns() throws Exception {
		final SqlappJdbcClient jdbc = client(ProductBean.class);
		final Path init = write("init.csv", "code,name,qty\nAB-01,Initial,5\n");
		jdbc.importFile(init).into(ProductBean.class).valueValidator(BeanValidation.defaults()).insert();

		// Update only qty; name (@NotBlank) is omitted and must not fail.
		final Path upd = write("upd.csv", "code,qty\nAB-01,10\n");
		jdbc.importFile(upd).into(ProductBean.class).valueValidator(BeanValidation.defaults()).update();
		assertEquals(10,
				jdbc.sql("SELECT \"qty\" FROM \"product\" WHERE \"code\" = 'AB-01'").query(Integer.class).single());

		// Sparse JSONL: record 1 omits name, record 2 has blank name -> only record 2
		// fails.
		final Path jsonl = write("sparse.jsonl",
				"{\"code\":\"AB-01\",\"qty\":20}\n{\"code\":\"AB-02\",\"name\":\"   \"}\n");
		final ImportReport report = jdbc.importFile(jsonl).into(ProductBean.class)
				.valueValidator(BeanValidation.defaults()).validate(ImportOperation.MERGE);
		assertFalse(report.isValid());
		assertEquals(1, report.getErrors().size());
		assertEquals(2, report.getErrors().get(0).line());
		assertEquals("name", report.getErrors().get(0).column());
	}

	@Test
	void nullOnNullableColumnTriggersNotNullOnReferenceAndPassesThroughForPrimitive() throws Exception {
		final SqlappJdbcClient jdbc = client(ProductRecord.class);
		// qty is primitive int with @Min(1) on nullable DB column; NULL passes through
		// validateValue.
		// status is reference Status with @NotNull on nullable DB column; NULL triggers
		// CONSTRAINT_VIOLATION.
		final Path file = write("nulls.csv", "code,qty,status\nP-01,,ACTIVE\nP-02,,\n");
		final ImportReport report = jdbc.importFile(file).into(ProductRecord.class)
				.valueValidator(BeanValidation.defaults()).validate(ImportOperation.INSERT);
		assertFalse(report.isValid());
		assertEquals(1, report.getErrors().size());
		assertEquals(3, report.getErrors().get(0).line());
		assertEquals("status", report.getErrors().get(0).column());
		assertEquals(ImportError.Code.CONSTRAINT_VIOLATION, report.getErrors().get(0).code());
	}

	@Test
	void schemaOverlapDoesNotProduceDuplicateErrors() throws Exception {
		final SqlappJdbcClient jdbc = client(ProductRecord.class);
		// code column is VARCHAR(10) NOT NULL; 15-char string fails Schema TOO_LONG
		// only (not also @Size).
		// name column is VARCHAR(100) nullable; 25-char string passes Schema and fails
		// @Size(max=20).
		final Path file = write("overlap.csv", "code,name\nP-1234567890123,OK\nP-01,1234567890123456789012345\n");
		final ImportReport report = jdbc.importFile(file).into(ProductRecord.class)
				.valueValidator(BeanValidation.defaults()).validate(ImportOperation.INSERT);
		assertEquals(2, report.getErrors().size());
		assertEquals(ImportError.Code.TOO_LONG, report.getErrors().get(0).code());
		assertEquals("code", report.getErrors().get(0).column());
		assertEquals(ImportError.Code.CONSTRAINT_VIOLATION, report.getErrors().get(1).code());
		assertEquals("name", report.getErrors().get(1).column());
	}

	// ---- strict property-type conversion ---------------------------------------

	@Test
	void strictEnumUuidDecimalTimeAndDstTimestampConversions() throws Exception {
		// Enum and UUID
		final SqlappJdbcClient productJdbc = client(ProductRecord.class);
		final Path badEnumUuid = write("enum_uuid.csv", "code,status,external_id\nP-01,UNKNOWN,not-a-uuid\n");
		final ImportReport euReport = productJdbc.importFile(badEnumUuid).into(ProductRecord.class)
				.valueValidator(BeanValidation.defaults()).validate(ImportOperation.INSERT);
		assertEquals(2, euReport.getErrors().size());
		assertEquals(ImportError.Code.INVALID_VALUE, euReport.getErrors().get(0).code());
		assertEquals("status", euReport.getErrors().get(0).column());
		assertEquals(ImportError.Code.INVALID_VALUE, euReport.getErrors().get(1).code());
		assertEquals("external_id", euReport.getErrors().get(1).column());

		// Decimal -> Integer (10.5 must NOT truncate to 10), LocalTime -> Time
		// (sub-second rejected),
		// LocalDateTime -> Timestamp (DST gap rejected), unconstrained CHAR(1) ->
		// Boolean allowed
		final SqlappJdbcClient strictJdbc = client(StrictTypesEntity.class);
		final TimeZone original = TimeZone.getDefault();
		try {
			TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"));
			final Path ok = write("strict_ok.csv",
					"code,int_from_decimal,sql_time,sql_timestamp,unconstrained_bool_from_char\n"
							+ "S1,10,12:00:00,2026-03-08 01:30:00,Y\n");
			assertTrue(strictJdbc.importFile(ok).into(StrictTypesEntity.class).valueValidator(BeanValidation.defaults())
					.validate(ImportOperation.INSERT).isValid());

			final Path bad = write("strict_bad.csv",
					"code,int_from_decimal,sql_time,sql_timestamp\n" + "S2,10.5,12:00:00.123,2026-03-08 02:30:00\n");
			final ImportReport badReport = strictJdbc.importFile(bad).into(StrictTypesEntity.class)
					.valueValidator(BeanValidation.defaults()).validate(ImportOperation.INSERT);
			assertEquals(3, badReport.getErrors().size());
			assertEquals(ImportError.Code.OUT_OF_RANGE, badReport.getErrors().get(0).code());
			assertEquals("int_from_decimal", badReport.getErrors().get(0).column());
			assertEquals(ImportError.Code.OUT_OF_RANGE, badReport.getErrors().get(1).code());
			assertEquals("sql_time", badReport.getErrors().get(1).column());
			assertEquals(ImportError.Code.OUT_OF_RANGE, badReport.getErrors().get(2).code());
			assertEquals("sql_timestamp", badReport.getErrors().get(2).column());
		} finally {
			TimeZone.setDefault(original);
		}

		// Incompatible constrained column/property type pair refused before reading
		// rows
		final SqlappJdbcClient badTypeJdbc = client(IncompatibleConstrainedEntity.class);
		final Path anyCsv = write("any.csv", "code\nS1\n");
		final ImportException ex = assertThrows(ImportException.class,
				() -> badTypeJdbc.importFile(anyCsv).into(IncompatibleConstrainedEntity.class)
						.valueValidator(BeanValidation.defaults()).validate(ImportOperation.INSERT));
		assertEquals(ImportException.Reason.UNSUPPORTED, ex.getReason());
	}

	// ---- property classification & unsupported constraints ---------------------

	@Test
	void propertyClassificationAndGroupAwareRefusals() throws Exception {
		final Path csv = write("cls.csv", "code,name\nA,alpha\n");

		// Class-level constraint in active group -> UNSUPPORTED; in inactive group ->
		// allowed
		final SqlappJdbcClient clsJdbc = client(ClassConstrainedBean.class);
		final ImportException clsEx = assertThrows(ImportException.class,
				() -> clsJdbc.importFile(csv).into(ClassConstrainedBean.class)
						.valueValidator(BeanValidation.defaults(WebOnly.class)).validate(ImportOperation.INSERT));
		assertEquals(ImportException.Reason.UNSUPPORTED, clsEx.getReason());
		assertTrue(clsJdbc.importFile(csv).into(ClassConstrainedBean.class)
				.valueValidator(BeanValidation.defaults(OnImport.class)).validate(ImportOperation.INSERT).isValid());

		// Unknown getter constraints (@AssertTrue isPeriodValid, List<@NotBlank String>
		// getTags):
		// refused in WebOnly, allowed in OnImport
		final SqlappJdbcClient getterJdbc = client(GetterCrossCheckBean.class);
		final ImportException getterEx = assertThrows(ImportException.class,
				() -> getterJdbc.importFile(csv).into(GetterCrossCheckBean.class)
						.valueValidator(BeanValidation.defaults(WebOnly.class)).validate(ImportOperation.INSERT));
		assertEquals(ImportException.Reason.UNSUPPORTED, getterEx.getReason());
		assertTrue(getterJdbc.importFile(csv).into(GetterCrossCheckBean.class)
				.valueValidator(BeanValidation.defaults(OnImport.class)).validate(ImportOperation.INSERT).isValid());

		// Known non-column properties (@Valid @NotEmpty @DbChildren) skipped without
		// error
		final SqlappJdbcClient parentJdbc = client(ParentWithChildren.class, ChildItem.class);
		final Path parentCsv = write("parent.csv", "code\nP1\n");
		assertTrue(parentJdbc.importFile(parentCsv).into(ParentWithChildren.class)
				.valueValidator(BeanValidation.defaults()).validate(ImportOperation.INSERT).isValid());

		// Mapped column property with @Valid -> UNSUPPORTED
		final SqlappJdbcClient cascadedJdbc = client(CascadedColumnBean.class);
		final ImportException cascEx = assertThrows(ImportException.class,
				() -> cascadedJdbc.importFile(parentCsv).into(CascadedColumnBean.class)
						.valueValidator(BeanValidation.defaults()).validate(ImportOperation.INSERT));
		assertEquals(ImportException.Reason.UNSUPPORTED, cascEx.getReason());

		// Mapped column property with container-element constraint List<@NotBlank
		// String> -> UNSUPPORTED
		final SqlappJdbcClient containerJdbc = client(ContainerColumnBean.class);
		final ImportException contEx = assertThrows(ImportException.class,
				() -> containerJdbc.importFile(csv).into(ContainerColumnBean.class)
						.valueValidator(BeanValidation.defaults()).validate(ImportOperation.INSERT));
		assertEquals(ImportException.Reason.UNSUPPORTED, contEx.getReason());
	}

	// ---- validation pass only, SPI exceptions, multi-file, maxErrors -----------

	@Test
	void runsOnlyInValidationPassAndHandlesSpiExceptions() throws Exception {
		final SqlappJdbcClient jdbc = client(ProductBean.class);
		final Path p1 = write("m1.csv", "code,name\nA1,alpha\n");
		final Path p2 = write("m2.csv", "code,name\nA2,beta\n");

		final AtomicInteger calls = new AtomicInteger();
		final AtomicBoolean closed = new AtomicBoolean();
		final ImportValueValidator counting = context -> new ImportValueValidator.Session() {
			@Override
			public boolean appliesTo(final String propertyName) {
				return "code".equals(propertyName);
			}

			@Override
			public void validate(final String propertyName, final Object value, final Consumer<String> violations) {
				calls.incrementAndGet();
			}

			@Override
			public void close() {
				closed.set(true);
			}
		};

		jdbc.importFiles(p1, p2).into(ProductBean.class).valueValidator(counting).insert();
		// 2 rows across 2 files -> exactly 2 calls (zero during write pass)
		assertEquals(2, calls.get());
		assertTrue(closed.get());

		// Custom open() throwing RuntimeException -> wrapped as UNSUPPORTED
		final ImportException openEx = assertThrows(ImportException.class,
				() -> jdbc.importFile(p1).into(ProductBean.class).valueValidator(ctx -> {
					throw new IllegalArgumentException("bad config");
				}).validate(ImportOperation.INSERT));
		assertEquals(ImportException.Reason.UNSUPPORTED, openEx.getReason());

		// Session.validate() throwing RuntimeException -> VALIDATOR_FAILED, session
		// closed, nothing written
		final AtomicBoolean closedOnError = new AtomicBoolean();
		final Path p3 = write("m3.csv", "code,name\nSECRET_VAL,gamma\n");
		final ImportException valEx = assertThrows(ImportException.class, () -> jdbc.importFile(p3)
				.into(ProductBean.class).valueValidator(ctx -> new ImportValueValidator.Session() {
					@Override
					public boolean appliesTo(final String propertyName) {
						return "code".equals(propertyName);
					}

					@Override
					public void validate(final String propertyName, final Object value,
							final Consumer<String> violations) {
						throw new IllegalStateException("broken validator for: " + value);
					}

					@Override
					public void close() {
						closedOnError.set(true);
					}
				}).insert());
		assertEquals(ImportException.Reason.VALIDATOR_FAILED, valEx.getReason());
		assertTrue(closedOnError.get());
		assertTrue(valEx.getMessage().contains("m3.csv:2"));
		assertFalse(valEx.getMessage().contains("SECRET_VAL"));
		assertTrue(valEx.getCause() instanceof IllegalStateException);
		assertTrue(valEx.getCause().getMessage().contains("SECRET_VAL"));
		assertEquals(2, jdbc.sql("SELECT COUNT(*) FROM \"product\"").query(Long.class).single());
	}

	@Test
	void floatingPointPrecisionLossAndRowStoredValueAlignment() throws Exception {
		// Direct PropertyValueConverter IEEE 754 exact value & precision / underflow
		// checks
		assertEquals(16777216.0f, PropertyValueConverter.convert(new BigDecimal("16777216"), Float.class));
		assertEquals(12.25d, PropertyValueConverter.convert(new BigDecimal("12.25"), Double.class));
		assertEquals(new BigDecimal("999999984306749440"), PropertyValueConverter.convert(1e18f, BigDecimal.class));
		assertEquals(999999984306749440L, PropertyValueConverter.convert(1e18f, Long.class));
		assertEquals(ImportError.Code.OUT_OF_RANGE, assertThrows(ImportValues.InvalidException.class,
				() -> PropertyValueConverter.convert(new BigDecimal("0.1"), Double.class)).code());
		assertEquals(ImportError.Code.OUT_OF_RANGE, assertThrows(ImportValues.InvalidException.class,
				() -> PropertyValueConverter.convert(new BigDecimal("16777217"), Float.class)).code());
		assertEquals(ImportError.Code.OUT_OF_RANGE, assertThrows(ImportValues.InvalidException.class,
				() -> PropertyValueConverter.convert(new BigDecimal("9007199254740993"), Double.class)).code());
		assertEquals(ImportError.Code.OUT_OF_RANGE, assertThrows(ImportValues.InvalidException.class,
				() -> PropertyValueConverter.convert(new BigDecimal("1e-400"), Double.class)).code());
		assertEquals(ImportError.Code.OUT_OF_RANGE, assertThrows(ImportValues.InvalidException.class,
				() -> PropertyValueConverter.convert(new BigDecimal("1e-50"), Float.class)).code());

		// E2E: DECIMAL -> Double underflow, DECIMAL -> Float precision loss, and
		// REAL -> BigDecimal validating the rounded Row value (16777216 < 16777217)
		final SqlappJdbcClient jdbc = client(NumericPrecisionEntity.class);
		final Path ok = write("num_ok.csv",
				"code,double_from_decimal,float_from_decimal,decimal_from_real\n" + "N1,12.25,16777216,16777218\n");
		assertTrue(jdbc.importFile(ok).into(NumericPrecisionEntity.class).valueValidator(BeanValidation.defaults())
				.validate(ImportOperation.INSERT).isValid());

		final Path bad = write("num_bad.csv",
				"code,double_from_decimal,float_from_decimal,decimal_from_real\n" + "N2,1e-400,16777217,16777217\n");
		final ImportReport report = jdbc.importFile(bad).into(NumericPrecisionEntity.class)
				.valueValidator(BeanValidation.defaults()).validate(ImportOperation.INSERT);
		assertEquals(3, report.getErrors().size());
		assertEquals(ImportError.Code.OUT_OF_RANGE, report.getErrors().get(0).code());
		assertEquals("double_from_decimal", report.getErrors().get(0).column());
		assertEquals(ImportError.Code.OUT_OF_RANGE, report.getErrors().get(1).code());
		assertEquals("float_from_decimal", report.getErrors().get(1).column());
		assertEquals(ImportError.Code.CONSTRAINT_VIOLATION, report.getErrors().get(2).code());
		assertEquals("decimal_from_real", report.getErrors().get(2).column());
	}

	@Test
	void multiFileBeanValidationReportsFileAndRespectsMaxErrors() throws Exception {
		final SqlappJdbcClient jdbc = client(ProductBean.class);
		final Path p1 = write("batch/01.csv", "code,name\nA1,  \n");
		final Path p2 = write("batch/02.csv", "code,name\nA2,  \nA3,  \n");

		final ImportReport report = jdbc.importDirectory(root.resolve("batch")).into(ProductBean.class)
				.valueValidator(BeanValidation.defaults()).maxErrors(2).validate(ImportOperation.INSERT);
		assertFalse(report.isComplete());
		assertEquals(2, report.getErrors().size());
		assertEquals("01.csv", report.getErrors().get(0).file());
		assertEquals("02.csv", report.getErrors().get(1).file());
		assertEquals(ImportError.Code.CONSTRAINT_VIOLATION, report.getErrors().get(1).code());
	}
}
