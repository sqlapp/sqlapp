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

package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringWriter;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.ColumnRenameDeclaration;
import dev.sqlapp.data.schemas.ColumnRenameDeclarations;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.View;
import dev.sqlapp.jdbc.client.SchemaDeclarationResult.Code;

/**
 * Compiling Java schema declarations; no database is needed except in one test.
 */
class SchemaDeclarationTest {

	@DbTable(value = "dept", primaryKeyName = "pk_dept", remarks = "Departments")
	record Department(@DbId int id, @DbColumn(length = 30, nullable = DbNullability.NOT_NULL) String name) {
	}

	@DbTable(value = "emp", primaryKeyName = "pk_emp")
	@DbUnique(name = "uk_emp_code", properties = "code")
	@DbIndex(name = "ix_emp_name", properties = { "name", "deptId" })
	@DbForeignKey(name = "fk_emp_dept", properties = "deptId", references = Department.class, onDelete = CascadeRule.SetNull)
	record Employee(@DbId @DbGenerated(identity = true) Long id,
			@DbColumn(length = 10, nullable = DbNullability.NOT_NULL) String code, @DbColumn(length = 50) String name,
			Integer deptId, @DbColumn(length = 10, scale = 2) BigDecimal salary,
			@DbColumn(length = 10, defaultValue = "'NEW'") String status) {
	}

	/** The same table with nothing but names, and without most of the columns. */
	@DbTable("emp")
	record EmployeeNames(Long id, String name) {
	}

	@DbTable("emp")
	record WithoutStatus(@DbId @DbGenerated(identity = true) Long id,
			@DbColumn(length = 10, nullable = DbNullability.NOT_NULL) String code, @DbColumn(length = 50) String name,
			Integer deptId) {
	}

	private static SchemaDeclarationResult initial() {
		return SchemaDeclaration.builder().declare(Employee.class, Department.class).build().compile();
	}

	private static Table table(final DbCommonObject<?> candidate, final String name) {
		final Schema schema = candidate instanceof final Schema s ? s : ((Catalog) candidate).getSchemas().get(0);
		return schema.getTables().get(name);
	}

	private static List<Code> codes(final SchemaDeclarationResult result) {
		return result.notes().stream().map(SchemaDeclarationResult.Note::code).toList();
	}

	private static List<String> columns(final Table table) {
		return table.getColumns().stream().map(Column::getName).toList();
	}

	private static String xml(final DbCommonObject<?> object) {
		try {
			final StringWriter writer = new StringWriter();
			object.writeXml(writer);
			return writer.toString();
		} catch (final Exception e) {
			throw new AssertionError(e);
		}
	}

	private static List<String> errors(final SchemaDeclaration.Builder builder, final DbCommonObject<?> baseline,
			final ManagedScope scope) {
		return assertThrows(SchemaDeclarationException.class, () -> builder.build().compile(baseline, scope))
				.getErrors();
	}

	private static void assertError(final List<String> errors, final String... fragments) {
		assertTrue(errors.stream().anyMatch(e -> Arrays.stream(fragments).allMatch(e::contains)),
				() -> "No error with " + List.of(fragments) + " in " + errors);
	}

	@DbTable("t")
	@DbUnique(name = "uk_t", properties = { "name", "name" })
	record RepeatedProperty(@DbId int id, @DbColumn(length = 10) String name) {
	}

	@DbTable("t")
	record NullableKey(@DbId @DbColumn(nullable = DbNullability.NULLABLE) Integer id) {
	}

	@DbTable("t")
	record NullablePrimitive(@DbId int id, @DbColumn(nullable = DbNullability.NULLABLE) int count) {
	}

	@DbTable("t")
	record TypedLength(@DbId int id, @DbColumn(typeName = "varchar(50)") String name,
			@DbColumn(typeName = "numeric(10,2)") BigDecimal price) {
	}

	@Test
	void contradictoryOrRepeatedSettingsAreRejected() {
		assertError(errors(SchemaDeclaration.builder().declare(RepeatedProperty.class), null, ManagedScope.EMPTY),
				"uk_t", "twice");
		assertError(errors(SchemaDeclaration.builder().declare(NullableKey.class), null, ManagedScope.EMPTY), "id",
				"nullable");
		assertError(errors(SchemaDeclaration.builder().declare(NullablePrimitive.class), null, ManagedScope.EMPTY),
				"count", "primitive");
	}

	@Test
	void numbersInsideATypeNameAreKept() {
		final Table table = table(SchemaDeclaration.builder().declare(TypedLength.class).database("H2", 2, 4).build()
				.compile().candidate(), "t");
		assertEquals(50, table.getColumns().get("name").getLength().intValue());
		assertEquals(10, table.getColumns().get("price").getLength().intValue());
		assertEquals(2, table.getColumns().get("price").getScale().intValue());
	}

	@Test
	void createsCompleteTables() {
		final SchemaDeclarationResult result = initial();
		final Table emp = table(result.candidate(), "emp");
		assertEquals(List.of("id", "code", "name", "dept_id", "salary", "status"), columns(emp));
		final Column id = emp.getColumns().get("id");
		assertEquals(DataType.BIGINT, id.getDataType());
		assertTrue(id.isNotNull());
		assertTrue(id.isIdentity());
		final Column salary = emp.getColumns().get("salary");
		assertEquals(DataType.DECIMAL, salary.getDataType());
		assertEquals(10L, salary.getLength());
		assertEquals(2, salary.getScale());
		assertEquals("'NEW'", emp.getColumns().get("status").getDefaultValue());
		assertFalse(emp.getColumns().get("name").isNotNull());
		assertEquals("pk_emp", emp.getPrimaryKeyConstraint().getName());
		assertNotNull(emp.getIndexes().get("ix_emp_name"));
		final var key = emp.getConstraints().getForeignKeyConstraints().get(0);
		assertEquals("dept", key.getRelatedTable().getName());
		assertEquals(CascadeRule.SetNull, key.getDeleteRule());
		assertEquals("Departments", table(result.candidate(), "dept").getRemarks());
		assertEquals(List.of(), result.notes());
		assertEquals(List.of("dept", "emp"), result.managedScope().tables().stream().map(t -> t.name()).toList());
		assertEquals(List.of("pk_emp", "uk_emp_code", "fk_emp_dept"),
				result.managedScope().tables().get(1).constraints());
	}

	@Test
	void compilingItsOwnResultChangesNothing() {
		final SchemaDeclarationResult first = initial();
		final String before = xml(first.candidate());
		final SchemaDeclarationResult second = SchemaDeclaration.builder().declare(Employee.class, Department.class)
				.build().compile(first.candidate(), first.managedScope());
		assertEquals(before, xml(second.candidate()));
		assertEquals(before, xml(first.candidate()), "The baseline is not modified");
		assertEquals(first.managedScope(), second.managedScope());
		assertEquals(xml(initial().candidate()), before, "Compilation is deterministic");
	}

	@Test
	void unstatedAttributesAndUndeclaredObjectsArePreserved() {
		final SchemaDeclarationResult first = initial();
		table(first.candidate(), "emp").getColumns().get("name").setRemarks("kept");
		final Table other = new Table("other");
		other.getColumns().add(new Column("x").setDataType(DataType.INT));
		((Catalog) first.candidate()).getSchemas().get(0).getTables().add(other);
		final String before = xml(first.candidate());
		final SchemaDeclarationResult result = SchemaDeclaration.builder().declare(EmployeeNames.class).build()
				.compile(first.candidate(), ManagedScope.EMPTY);
		assertEquals(before, xml(result.candidate()));
		assertEquals(List.of("id", "name"), result.managedScope().tables().get(0).columns());
		assertEquals(1, result.managedScope().tables().size());
	}

	@Test
	void removedPropertyIsKeptUntilDroppedExplicitly() {
		final SchemaDeclarationResult first = initial();
		final SchemaDeclarationResult kept = SchemaDeclaration.builder().declare(WithoutStatus.class, Department.class)
				.build().compile(first.candidate(), first.managedScope());
		assertNotNull(table(kept.candidate(), "emp").getColumns().get("status"));
		assertTrue(codes(kept).contains(Code.NO_LONGER_DECLARED));
		assertTrue(kept.managedScope().tables().get(1).columns().contains("status"));

		final SchemaDeclarationResult dropped = SchemaDeclaration.builder()
				.declare(WithoutStatus.class, Department.class).drop(SchemaDrop.column("emp", "status")).build()
				.compile(kept.candidate(), kept.managedScope());
		assertNull(table(dropped.candidate(), "emp").getColumns().get("status"));
		assertNotNull(table(dropped.candidate(), "emp").getColumns().get("salary"));
		assertFalse(dropped.managedScope().tables().get(1).columns().contains("status"));

		final SchemaDeclarationResult again = SchemaDeclaration.builder().declare(WithoutStatus.class, Department.class)
				.drop(SchemaDrop.column("emp", "status")).build().compile(dropped.candidate(), dropped.managedScope());
		assertTrue(codes(again).contains(Code.DROP_ALREADY_APPLIED));
	}

	@Test
	void completeScopeDropsOnlyManagedObjects() {
		final SchemaDeclarationResult first = initial();
		final Table emp = table(first.candidate(), "emp");
		emp.getColumns().add(new Column("by_hand").setDataType(DataType.INT));
		final SchemaDeclarationResult result = SchemaDeclaration.builder()
				.declare(WithoutStatus.class, Department.class).completeScope().build()
				.compile(first.candidate(), first.managedScope());
		assertEquals(List.of("id", "code", "name", "dept_id", "by_hand"), columns(table(result.candidate(), "emp")));
		assertNull(table(result.candidate(), "emp").getIndexes().get("ix_emp_name"));
		assertTrue(table(result.candidate(), "emp").getConstraints().getForeignKeyConstraints().isEmpty());

		final SchemaDeclarationResult noEmployee = SchemaDeclaration.builder().declare(Department.class).completeScope()
				.build().compile(first.candidate(), first.managedScope());
		assertNull(table(noEmployee.candidate(), "emp"));
		assertNotNull(table(noEmployee.candidate(), "dept"));
		assertEquals(1, noEmployee.managedScope().tables().size());
		assertFalse(codes(noEmployee).contains(Code.NO_LONGER_EXISTS));
	}

	@Test
	void unsafeDropsAreRejected() {
		final SchemaDeclarationResult first = initial();
		final DbCommonObject<?> baseline = first.candidate();
		final ManagedScope scope = first.managedScope();
		assertError(errors(SchemaDeclaration.builder().declare(Employee.class, Department.class)
				.drop(SchemaDrop.column("emp", "status")), baseline, scope), "still declared");
		assertError(errors(SchemaDeclaration.builder().declare(EmployeeNames.class).drop(SchemaDrop.table("dept")),
				baseline, scope), "Cannot drop table dept", "fk_emp_dept");
		assertError(errors(SchemaDeclaration.builder().declare(EmployeeNames.class).drop(SchemaDrop.table("dept")),
				baseline, ManagedScope.EMPTY), "not managed");
		assertError(
				errors(SchemaDeclaration.builder().declare(EmployeeNames.class).drop(SchemaDrop.column("emp", "code")),
						baseline, scope),
				"uk_emp_code");
		// The constraint and its column can go together, in any order.
		final SchemaDeclarationResult both = SchemaDeclaration.builder().declare(EmployeeNames.class)
				.drop(SchemaDrop.column("emp", "code"), SchemaDrop.constraint("emp", "uk_emp_code")).build()
				.compile(baseline, scope);
		assertNull(table(both.candidate(), "emp").getColumns().get("code"));
	}

	@DbTable("emp")
	record Renamed(Long id, @DbColumn(length = 80) String fullName) {
	}

	@Test
	void renameKeepsTheColumnAndItsReferences() {
		final SchemaDeclarationResult first = initial();
		final SchemaDeclarationResult result = SchemaDeclaration.builder().declare(Renamed.class)
				.columnRenames(ColumnRenameDeclarations
						.of(List.of(new ColumnRenameDeclaration(null, null, "emp", "name", "full_name", null))))
				.build().compile(first.candidate(), first.managedScope());
		final Table emp = table(result.candidate(), "emp");
		assertEquals(List.of("id", "code", "full_name", "dept_id", "salary", "status"), columns(emp));
		assertEquals(80L, emp.getColumns().get("full_name").getLength());
		assertEquals("full_name", emp.getIndexes().get("ix_emp_name").getColumns().get(0).getName());
		final List<String> managed = result.managedScope().tables().get(1).columns();
		assertTrue(managed.contains("full_name"));
		assertFalse(managed.contains("name"));
		// Without the declaration it is a new column, and the old one is kept.
		final SchemaDeclarationResult added = SchemaDeclaration.builder().declare(Renamed.class).build()
				.compile(first.candidate(), first.managedScope());
		assertNotNull(table(added.candidate(), "emp").getColumns().get("name"));
		assertNotNull(table(added.candidate(), "emp").getColumns().get("full_name"));
	}

	record Event(@DbId int id, @DbColumn(scale = 3) LocalDateTime at,
			@DbColumn(typeName = "timestamptz", scale = 0) java.time.OffsetDateTime sent) {
	}

	record WrongDigits(@DbId int id, @DbColumn(length = 3, scale = 6) LocalDateTime at) {
	}

	@Test
	void fractionalSecondsDigitsReachTheDdl() {
		final SchemaDeclarationResult result = SchemaDeclaration.builder().declare(Event.class)
				.database("PostgreSQL", 17, 0).build().compile();
		final Table event = table(result.candidate(), "event");
		final String sql = event.getDialect().createSqlFactoryRegistry()
				.createSql(event, dev.sqlapp.data.db.sql.SqlType.CREATE).get(0).getSqlText().toUpperCase();
		assertTrue(sql.contains("AT TIMESTAMP(3)"), sql);
		assertTrue(sql.contains("SENT TIMESTAMP(0) WITH TIME ZONE"), sql);
		assertError(errors(SchemaDeclaration.builder().declare(WrongDigits.class), null, ManagedScope.EMPTY), ".at",
				"different fractional seconds digits");
	}

	record Incomplete(@DbId int id, String name, BigDecimal amount, LocalDateTime at, byte[] data,
			@DbGenerated Long number) {
	}

	@Test
	void missingInformationIsReportedTogetherAndNeverGuessed() {
		final List<String> errors = errors(SchemaDeclaration.builder().declare(Incomplete.class), null,
				ManagedScope.EMPTY);
		assertError(errors, ".name", "length", "VARCHAR");
		assertError(errors, ".amount", "length and scale");
		assertError(errors, ".at", "scale");
		assertError(errors, ".data", "no column type");
		assertError(errors, ".number", "nothing generates it");
		assertEquals(5, errors.size(), errors.toString());
	}

	@Test
	void supplementCompletesAndConflicts() {
		final Table supplement = new Table("incomplete");
		supplement.getColumns().add(new Column("name").setLength(40).setCheck("name <> ''"));
		supplement.getColumns().add(new Column("amount").setLength(12).setScale(3));
		supplement.getColumns().add(new Column("at").setScale(6));
		supplement.getColumns().add(new Column("data").setDataType(DataType.BLOB));
		supplement.getColumns().add(new Column("number").setDefaultValue("NEXT VALUE FOR seq_number"));
		supplement.getColumns().add(new Column("by_supplement").setDataType(DataType.INT));
		final Schema schema = new Schema();
		schema.getTables().add(supplement);
		schema.getViews().add(new View("v_incomplete"));
		final SchemaDeclarationResult result = SchemaDeclaration.builder().declare(Incomplete.class).supplement(schema)
				.build().compile();
		final Table table = table(result.candidate(), "incomplete");
		assertEquals(40L, table.getColumns().get("name").getLength());
		assertEquals("name <> ''", table.getColumns().get("name").getCheck());
		assertEquals(DataType.VARCHAR, table.getColumns().get("name").getDataType());
		assertEquals(DataType.BLOB, table.getColumns().get("data").getDataType());
		assertNotNull(table.getColumns().get("by_supplement"));
		assertEquals(1, ((Catalog) result.candidate()).getSchemas().get(0).getViews().size());

		final Table conflict = new Table("dept");
		conflict.getColumns().add(new Column("name").setLength(99));
		final Schema conflicts = new Schema();
		conflicts.getTables().add(conflict);
		assertError(errors(SchemaDeclaration.builder().declare(Department.class).supplement(conflicts), null,
				ManagedScope.EMPTY), "Conflict on dept.name", "30", "99");
	}

	@DbTable("emp")
	record Retyped(Long id, @DbColumn(type = DataType.NVARCHAR, length = 60) String name,
			@DbColumn(noDefault = true) String status) {
	}

	@DbTable("emp")
	record RetypedWithoutLength(Long id, @DbColumn(type = DataType.NVARCHAR) String name) {
	}

	@Test
	void statedTypeReplacesTheWholeOldType() {
		final SchemaDeclarationResult first = initial();
		table(first.candidate(), "emp").getColumns().get("name").setOctetLength(200);
		final Table emp = table(SchemaDeclaration.builder().declare(Retyped.class).build()
				.compile(first.candidate(), first.managedScope()).candidate(), "emp");
		assertEquals(DataType.NVARCHAR, emp.getColumns().get("name").getDataType());
		assertEquals(60L, emp.getColumns().get("name").getLength());
		assertNull(emp.getColumns().get("name").getOctetLength());
		assertNull(emp.getColumns().get("status").getDefaultValue());
		assertError(errors(SchemaDeclaration.builder().declare(RetypedWithoutLength.class), first.candidate(),
				first.managedScope()), ".name", "needs length");
	}

	@DbTable("emp")
	@DbUnique(name = "uk_other", properties = "code")
	@DbForeignKey(name = "fk_x", properties = "name", references = Department.class)
	record Wrong(@DbId Long id, @DbColumn(length = 10) String code, @DbColumn(length = 50) String name) {
	}

	@Test
	void invalidKeysAreRejected() {
		final SchemaDeclarationResult first = initial();
		assertError(errors(SchemaDeclaration.builder().declare(Wrong.class, Department.class), first.candidate(),
				first.managedScope()), "already has the unique constraint uk_emp_code");
		assertError(
				errors(SchemaDeclaration.builder().declare(Wrong.class, Department.class), null, ManagedScope.EMPTY),
				"fk_x", "VARCHAR", "INT");
		assertError(errors(SchemaDeclaration.builder().declare(Employee.class), null, ManagedScope.EMPTY),
				"fk_emp_dept", "not declared");
		assertError(errors(SchemaDeclaration.builder().declare(Employee.class, WithoutStatus.class), null,
				ManagedScope.EMPTY), "same table");
	}

	@Test
	void schemaIsNeverGuessed() {
		final Catalog baseline = new Catalog();
		baseline.getSchemas().add(new Schema("a"));
		baseline.getSchemas().add(new Schema("b"));
		assertError(errors(SchemaDeclaration.builder().declare(Department.class), baseline, ManagedScope.EMPTY),
				"several schemas", "[a, b]");
		final SchemaDeclarationResult result = SchemaDeclaration.builder().declare(Department.class).defaultSchema("B")
				.build().compile(baseline, ManagedScope.EMPTY);
		assertEquals("b", result.managedScope().tables().get(0).schema());
		assertEquals(2, ((Catalog) result.candidate()).getSchemas().size());
		final Schema single = new Schema("a");
		assertTrue(SchemaDeclaration.builder().declare(Department.class).build().compile(single, ManagedScope.EMPTY)
				.candidate() instanceof Schema);
	}

	record Document(@DbId int id, @DbColumn(typeName = "jsonb") String body) {
	}

	@Test
	void typeNameIsResolvedByTheDialect() {
		assertError(errors(SchemaDeclaration.builder().declare(Document.class), null, ManagedScope.EMPTY), "jsonb",
				"needs a database");
		final SchemaDeclarationResult result = SchemaDeclaration.builder().declare(Document.class)
				.database("PostgreSQL", 17, 0).nameCase(SchemaDeclaration.NameCase.UPPER).build().compile();
		final Table table = table(result.candidate(), "DOCUMENT");
		assertEquals(DataType.JSONB, table.getColumns().get("BODY").getDataType());
		assertEquals("PostgreSQL", ((Catalog) result.candidate()).getProductName());
		assertError(errors(SchemaDeclaration.builder().declare(Document.class).database("nosuchdb", 1, 0), null,
				ManagedScope.EMPTY), "No dialect");
	}

	@Test
	void candidateCreatesTablesThatTheClientUses() throws Exception {
		final TestDatabase database = TestDatabase.h2();
		try {
			final SchemaDeclarationResult result = SchemaDeclaration.builder().declare(Department.class, Employee.class)
					.database("H2", 2, 3).build().compile();
			final Catalog catalog = (Catalog) result.candidate();
			WriteFixture.create(database, DialectResolver.getInstance().getDialect("H2", 2, 3), catalog);
			final SqlappJdbcClient client = SqlappJdbcClient.builder(database).schema(catalog)
					.register(Department.class, Employee.class).build();
			client.insert(new Department(1, "Sales"));
			client.insert(new Employee(null, "E1", "Ann", 1, new BigDecimal("12.50"), "OK"));
			assertEquals(new Employee(1L, "E1", "Ann", 1, new BigDecimal("12.50"), "OK"),
					client.sql("select * from \"emp\"").query(Employee.class).single());
		} finally {
			database.shutdown();
		}
	}

	@Test
	void dropNeedsConsistentArguments() {
		assertThrows(IllegalArgumentException.class, () -> new SchemaDrop(null, null, "t", SchemaDrop.Kind.TABLE, "x"));
		assertSame(SchemaDrop.Kind.INDEX, SchemaDrop.index("t", "i").inSchema("s").kind());
	}

	@Test
	void identityColumnOnPostgres96KeepsBigserialWithoutGeneratedByDefault() {
		final SchemaDeclarationResult result = SchemaDeclaration.builder().declare(Department.class, Employee.class)
				.database("PostgreSQL", 9, 6).build().compile();
		final Table emp = table(result.candidate(), "emp");
		assertNull(emp.getColumns().get("id").getIdentityGenerationType());
		final String ddl = DialectResolver.getInstance().getDialect("PostgreSQL", 9, 6).createSqlFactoryRegistry()
				.createSql(emp, dev.sqlapp.data.db.sql.SqlType.CREATE).get(0).getSqlText();
		assertTrue(ddl.toLowerCase(java.util.Locale.ROOT).contains("bigserial"), ddl);
		assertFalse(ddl.toUpperCase(java.util.Locale.ROOT).contains("GENERATED BY DEFAULT AS IDENTITY"), ddl);
	}

	// ---- CHECK constraints

	@DbTable("acct")
	@DbCheck(name = "ck_acct_balance", expression = "balance >= 0")
	@DbCheck(name = "ck_acct_name", expression = "name <> ''")
	record Account(@DbId int id, @DbColumn(length = 10, scale = 2) BigDecimal balance,
			@DbColumn(length = 20) String name) {
	}

	@DbTable("acct")
	@DbCheck(name = "ck_acct_balance", expression = "balance > 0")
	@DbCheck(name = "ck_acct_name", expression = "name <> ''")
	record AccountChanged(@DbId int id, @DbColumn(length = 10, scale = 2) BigDecimal balance,
			@DbColumn(length = 20) String name) {
	}

	@DbTable("acct")
	record AccountRenamed(@DbId int id, @DbColumn(length = 10, scale = 2) BigDecimal balance,
			@DbColumn(length = 20) String fullName) {
	}

	@DbTable("acct")
	@DbCheck(name = "ck_blank", expression = "  ")
	record BlankCheck(@DbId int id) {
	}

	@DbTable("acct")
	@DbCheck(name = "ck_keyword", expression = " check (id > 0)")
	record KeywordCheck(@DbId int id) {
	}

	@DbTable("acct")
	@DbUnique(name = "ck_twice", properties = "code")
	@DbCheck(name = "ck_twice", expression = "id > 0")
	record TwiceNamedCheck(@DbId int id, @DbColumn(length = 5) String code) {
	}

	@DbTable("acct")
	@DbCheck(name = "uk_acct", expression = "id > 0")
	record CheckOverUnique(@DbId int id) {
	}

	@DbTable("acct")
	@DbCheck(name = "ck_acct_money", expression = "\"balance\" >= 0")
	record QuotedAccount(@DbId int id, @DbColumn(length = 10, scale = 2) BigDecimal balance) {
	}

	private static dev.sqlapp.data.schemas.CheckConstraint check(final Table table, final String name) {
		return (dev.sqlapp.data.schemas.CheckConstraint) table.getConstraints().get(name);
	}

	private static SchemaDeclarationResult account() {
		return SchemaDeclaration.builder().declare(Account.class).build().compile();
	}

	@Test
	void checkIsCreatedManagedAndReported() {
		final SchemaDeclarationResult result = account();
		final Table acct = table(result.candidate(), "acct");
		assertEquals("balance >= 0", check(acct, "ck_acct_balance").getExpression());
		assertEquals("name <> ''", check(acct, "ck_acct_name").getExpression());
		assertEquals(List.of("PK_acct", "ck_acct_balance", "ck_acct_name"),
				result.managedScope().tables().get(0).constraints());
		final List<SchemaDeclarationResult.Note> notes = result.notes().stream()
				.filter(n -> n.code() == Code.EXPRESSION_AS_WRITTEN).toList();
		assertEquals(List.of("acct.ck_acct_balance", "acct.ck_acct_name"),
				notes.stream().map(SchemaDeclarationResult.Note::object).toList());
		assertTrue(notes.get(0).message().contains("id, balance, name"), notes.toString());

		final String sql = DialectResolver.getInstance().getDialect("PostgreSQL", 17, 0).createSqlFactoryRegistry()
				.createSql(acct, dev.sqlapp.data.db.sql.SqlType.CREATE).get(0).getSqlText();
		assertTrue(sql.contains("CONSTRAINT ck_acct_balance CHECK (balance >= 0"), sql);
		assertTrue(SchemaDeclaration.builder().declare(Account.class).build().structuralFingerprint()
				.equals(SchemaDeclaration.builder().declare(Account.class).build().structuralFingerprint()));
		assertFalse(
				SchemaDeclaration.builder().declare(Account.class).build().structuralFingerprint().equals(
						SchemaDeclaration.builder().declare(AccountRenamed.class).build().structuralFingerprint()),
				"CHECK declarations are part of the declaration fingerprint");
	}

	@Test
	void checkCompiledAgainstItsOwnResultChangesNothing() {
		final SchemaDeclarationResult first = account();
		final String before = xml(first.candidate());
		final SchemaDeclarationResult second = SchemaDeclaration.builder().declare(Account.class).build()
				.compile(first.candidate(), first.managedScope());
		assertEquals(before, xml(second.candidate()));
		assertEquals(first.managedScope(), second.managedScope());
	}

	@Test
	void trivialRewritingKeepsTheBaselineText() {
		final SchemaDeclarationResult first = account();
		check(table(first.candidate(), "acct"), "ck_acct_balance").setExpression("((balance  >=  0))");
		final String before = xml(first.candidate());
		final SchemaDeclarationResult result = SchemaDeclaration.builder().declare(Account.class).build()
				.compile(first.candidate(), first.managedScope());
		assertEquals("((balance  >=  0))", check(table(result.candidate(), "acct"), "ck_acct_balance").getExpression());
		assertEquals(before, xml(result.candidate()), "No change, so no DDL");
	}

	@Test
	void rewrittenOrUnknownBaselineTextFails() {
		final SchemaDeclarationResult first = account();
		check(table(first.candidate(), "acct"), "ck_acct_balance").setExpression("([balance]>=(0))");
		assertError(errors(SchemaDeclaration.builder().declare(Account.class), first.candidate(), first.managedScope()),
				"@DbCheck ck_acct_balance", "differs from the baseline", "([balance]>=(0))", "balance >= 0",
				"new name");

		final SchemaDeclarationResult again = account();
		check(table(again.candidate(), "acct"), "ck_acct_balance").setExpression(null);
		assertError(errors(SchemaDeclaration.builder().declare(Account.class), again.candidate(), again.managedScope()),
				"ck_acct_balance", "no expression in the baseline");
	}

	@Test
	void invalidChecksAreRejected() {
		assertError(errors(SchemaDeclaration.builder().declare(BlankCheck.class), null, ManagedScope.EMPTY), "ck_blank",
				"empty expression");
		assertError(errors(SchemaDeclaration.builder().declare(KeywordCheck.class), null, ManagedScope.EMPTY),
				"ck_keyword", "CHECK keyword");
		assertError(errors(SchemaDeclaration.builder().declare(TwiceNamedCheck.class), null, ManagedScope.EMPTY),
				"ck_twice", "more than once");

		final Table baseline = new Table("acct");
		baseline.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		baseline.getConstraints().addUniqueConstraint("uk_acct", baseline.getColumns().get("id"));
		final Schema schema = new Schema();
		schema.getTables().add(baseline);
		assertError(errors(SchemaDeclaration.builder().declare(CheckOverUnique.class), schema, ManagedScope.EMPTY),
				"uk_acct", "not a CHECK constraint");
	}

	@Test
	void supplementCheckConflictsWithTheDeclaration() {
		final Table supplement = new Table("acct");
		supplement.getConstraints().addCheckConstraint("ck_acct_balance", "balance > 0");
		final Schema conflicts = new Schema();
		conflicts.getTables().add(supplement);
		assertError(errors(SchemaDeclaration.builder().declare(Account.class).supplement(conflicts), null,
				ManagedScope.EMPTY), "Conflict on constraint ck_acct_balance");

		final Table same = new Table("acct");
		same.getConstraints().addCheckConstraint("ck_acct_balance", "balance >= 0");
		final Schema agreeing = new Schema();
		agreeing.getTables().add(same);
		assertEquals("balance >= 0", check(table(
				SchemaDeclaration.builder().declare(Account.class).supplement(agreeing).build().compile().candidate(),
				"acct"), "ck_acct_balance").getExpression());
	}

	@Test
	void renamesDoNotRewriteCheckText() {
		final SchemaDeclarationResult first = account();
		final SchemaDeclarationResult result = SchemaDeclaration.builder().declare(AccountRenamed.class)
				.columnRenames(ColumnRenameDeclarations
						.of(List.of(new ColumnRenameDeclaration(null, null, "acct", "name", "full_name", null))))
				.build().compile(first.candidate(), first.managedScope());
		final Table acct = table(result.candidate(), "acct");
		assertNotNull(acct.getColumns().get("full_name"));
		assertEquals("name <> ''", check(acct, "ck_acct_name").getExpression(), "The text is never rewritten");
		final SchemaDeclarationResult.Note note = result.notes().stream()
				.filter(n -> n.code() == Code.EXPRESSION_ON_RENAMED_TABLE).findFirst().orElseThrow();
		assertEquals("acct", note.object());
		assertTrue(note.message().contains("name -> full_name"), note.message());
		assertTrue(note.message().contains("CHECK ck_acct_name"), note.message());
		assertFalse(codes(account()).contains(Code.EXPRESSION_ON_RENAMED_TABLE));
	}

	@Test
	void checkIsEnforcedOnH2() throws Exception {
		final TestDatabase database = TestDatabase.h2();
		try {
			final SchemaDeclarationResult result = SchemaDeclaration.builder().declare(QuotedAccount.class)
					.database("H2", 2, 3).build().compile();
			final Catalog catalog = (Catalog) result.candidate();
			WriteFixture.create(database, DialectResolver.getInstance().getDialect("H2", 2, 3), catalog);
			final SqlappJdbcClient client = SqlappJdbcClient.builder(database).schema(catalog)
					.register(QuotedAccount.class).build();
			client.insert(new QuotedAccount(1, new BigDecimal("1.00")));
			assertThrows(RuntimeException.class, () -> client.insert(new QuotedAccount(2, new BigDecimal("-1.00"))));
			assertEquals(1L, client.sql("select count(*) from \"acct\"").query(Long.class).single());
		} finally {
			database.shutdown();
		}
	}

	@Test
	void declarationCandidateBaselineReplacesManagedChecks() {
		final SchemaDeclarationResult first = account();
		final SchemaDeclarationResult result = SchemaDeclaration.builder().declare(AccountChanged.class).build()
				.compile(first.candidate(), first.managedScope(), BaselineProvenance.DECLARATION_CANDIDATE);
		final Table acct = table(result.candidate(), "acct");
		assertEquals("balance > 0", check(acct, "ck_acct_balance").getExpression());
		assertEquals("name <> ''", check(acct, "ck_acct_name").getExpression());
		final List<SchemaDeclarationResult.Note> replaced = result.notes().stream()
				.filter(n -> n.code() == Code.EXPRESSION_REPLACED).toList();
		assertEquals(List.of("acct.ck_acct_balance"),
				replaced.stream().map(SchemaDeclarationResult.Note::object).toList());
		assertTrue(
				replaced.get(0).message().contains("balance >= 0") && replaced.get(0).message().contains("balance > 0"),
				replaced.toString());
		assertEquals("balance >= 0", check(table(first.candidate(), "acct"), "ck_acct_balance").getExpression(),
				"The baseline is not modified");

		// The same change against an export, or an expression that the scope does not
		// manage, fails.
		assertError(errors(SchemaDeclaration.builder().declare(AccountChanged.class), first.candidate(),
				first.managedScope()), "differs from the baseline", "baselineReportFile");
		assertError(assertThrows(SchemaDeclarationException.class,
				() -> SchemaDeclaration.builder().declare(AccountChanged.class).build().compile(first.candidate(),
						ManagedScope.EMPTY, BaselineProvenance.DECLARATION_CANDIDATE))
				.getErrors(), "differs from the baseline");
		assertThrows(IllegalArgumentException.class, () -> SchemaDeclaration.builder().declare(Account.class).build()
				.compile(null, ManagedScope.EMPTY, BaselineProvenance.DECLARATION_CANDIDATE));
	}

	// ---- sequences

	@DbTable("orders")
	@DbSequence(name = "order_no_seq", start = 1000, startSpecified = true, increment = 5, incrementSpecified = true)
	record Order(@DbId int id) {
	}

	@DbTable("invoice")
	@DbSequence(name = "order_no_seq", start = 1000, startSpecified = true, increment = 5, incrementSpecified = true)
	record Invoice(@DbId int id) {
	}

	@DbTable("invoice")
	@DbSequence(name = "order_no_seq", start = 1, startSpecified = true)
	record ConflictingInvoice(@DbId int id) {
	}

	@DbTable("orders")
	@DbSequence(name = "order_no_seq")
	record OrderDefaults(@DbId int id) {
	}

	@DbTable("orders")
	@DbSequence(name = "order_no_seq", start = 0, startSpecified = true, increment = -1, incrementSpecified = true)
	record Countdown(@DbId int id) {
	}

	@DbTable("orders")
	@DbSequence(name = "order_no_seq", start = 7)
	record StartWithoutFlag(@DbId int id) {
	}

	@DbTable("orders")
	@DbSequence(name = "order_no_seq", increment = 0, incrementSpecified = true)
	record ZeroIncrement(@DbId int id) {
	}

	@DbTable("orders")
	@DbSequence(name = "order_no_seq", start = 1, startSpecified = true, increment = 10, incrementSpecified = true)
	record OrderRestarted(@DbId int id) {
	}

	@DbTable("orders")
	record OrderWithout(@DbId int id) {
	}

	@DbTable("orders")
	@DbSequence(name = "order_no_seq", start = 1000, startSpecified = true, increment = 5, incrementSpecified = true)
	record OrderUsing(@DbId int id, @DbColumn(defaultValue = "NEXT VALUE FOR order_no_seq") Long no) {
	}

	@DbTable("orders")
	record OrderUsingOnly(@DbId int id, @DbColumn(defaultValue = "NEXT VALUE FOR order_no_seq") Long no) {
	}

	@DbTable("ORDERS")
	@DbSequence(name = "ORDER_NO_SEQ", start = 1000, startSpecified = true, increment = 5, incrementSpecified = true)
	record H2Order(@DbId int id, @DbColumn(defaultValue = "NEXT VALUE FOR ORDER_NO_SEQ") Long no) {
	}

	private static dev.sqlapp.data.schemas.Sequence sequence(final DbCommonObject<?> candidate) {
		final Schema schema = candidate instanceof final Schema s ? s : ((Catalog) candidate).getSchemas().get(0);
		return schema.getSequences().get("order_no_seq");
	}

	private static List<String> notes(final SchemaDeclarationResult result, final Code code) {
		return result.notes().stream().filter(n -> n.code() == code).map(n -> n.object() + ": " + n.message()).toList();
	}

	@Test
	void sequenceIsCreatedManagedAndSharedOnce() {
		final SchemaDeclarationResult result = SchemaDeclaration.builder().declare(Order.class, Invoice.class).build()
				.compile();
		final dev.sqlapp.data.schemas.Sequence sequence = sequence(result.candidate());
		assertEquals(java.math.BigInteger.valueOf(1000), sequence.getStartValue());
		assertEquals(java.math.BigInteger.valueOf(5), sequence.getIncrementBy());
		assertEquals(List.of("order_no_seq"),
				result.managedScope().sequences().stream().map(ManagedScope.ManagedSequence::name).toList());
		assertTrue(notes(result, Code.SEQUENCE_DATABASE_DEFAULTS).isEmpty(), result.notes().toString());

		final String before = xml(result.candidate());
		final SchemaDeclarationResult again = SchemaDeclaration.builder().declare(Order.class, Invoice.class).build()
				.compile(result.candidate(), result.managedScope());
		assertEquals(before, xml(again.candidate()));
		assertEquals(result.managedScope(), again.managedScope());
		assertTrue(notes(again, Code.SEQUENCE_START_KEPT).isEmpty(), again.notes().toString());
		assertFalse(SchemaDeclaration.builder().declare(Order.class).build().structuralFingerprint()
				.equals(SchemaDeclaration.builder().declare(OrderDefaults.class).build().structuralFingerprint()));
	}

	@Test
	void sequenceValuesAreStatedExplicitly() {
		assertError(errors(SchemaDeclaration.builder().declare(StartWithoutFlag.class), null, ManagedScope.EMPTY),
				"states start 7 without startSpecified = true");
		assertError(errors(SchemaDeclaration.builder().declare(ZeroIncrement.class), null, ManagedScope.EMPTY),
				"has increment 0");
		assertError(errors(SchemaDeclaration.builder().declare(Order.class, ConflictingInvoice.class), null,
				ManagedScope.EMPTY), "state different values for sequence order_no_seq");
		assertError(errors(SchemaDeclaration.builder().declare(Order.class).database("MySQL", 8, 0), null,
				ManagedScope.EMPTY), "sqlapp cannot create sequences for");

		final dev.sqlapp.data.schemas.Sequence countdown = sequence(
				SchemaDeclaration.builder().declare(Countdown.class).build().compile().candidate());
		assertEquals(java.math.BigInteger.ZERO, countdown.getStartValue());
		assertEquals(java.math.BigInteger.valueOf(-1), countdown.getIncrementBy());

		final SchemaDeclarationResult defaults = SchemaDeclaration.builder().declare(OrderDefaults.class).build()
				.compile();
		assertNull(sequence(defaults.candidate()).getStartValue());
		assertNull(sequence(defaults.candidate()).getIncrementBy());
		assertEquals(List.of("order_no_seq: The start and increment of the new sequence follow the database default"),
				notes(defaults, Code.SEQUENCE_DATABASE_DEFAULTS));
	}

	@Test
	void existingSequenceKeepsItsStartAndUnstatedValues() {
		final SchemaDeclarationResult first = SchemaDeclaration.builder().declare(Order.class).build().compile();
		final SchemaDeclarationResult restarted = SchemaDeclaration.builder().declare(OrderRestarted.class).build()
				.compile(first.candidate(), first.managedScope());
		assertEquals(java.math.BigInteger.valueOf(1000), sequence(restarted.candidate()).getStartValue());
		assertEquals(java.math.BigInteger.valueOf(10), sequence(restarted.candidate()).getIncrementBy());
		assertEquals(1, notes(restarted, Code.SEQUENCE_START_KEPT).size(), restarted.notes().toString());
		assertTrue(notes(restarted, Code.SEQUENCE_START_KEPT).get(0).contains("start 1000 is kept instead of 1"));

		final SchemaDeclarationResult unstated = SchemaDeclaration.builder().declare(OrderDefaults.class).build()
				.compile(first.candidate(), first.managedScope());
		assertEquals(java.math.BigInteger.valueOf(5), sequence(unstated.candidate()).getIncrementBy());
		assertTrue(notes(unstated, Code.SEQUENCE_DATABASE_DEFAULTS).isEmpty(), unstated.notes().toString());
		assertEquals(java.math.BigInteger.valueOf(5), sequence(first.candidate()).getIncrementBy(),
				"The baseline is not modified");
	}

	@Test
	void supplementStatesBoundsAndMustAgree() {
		final Schema bounds = new Schema();
		bounds.getSequences().add(new dev.sqlapp.data.schemas.Sequence("order_no_seq")
				.setMaxValue(java.math.BigInteger.valueOf(99999)).setIncrementBy(java.math.BigInteger.valueOf(5)));
		final dev.sqlapp.data.schemas.Sequence merged = sequence(
				SchemaDeclaration.builder().declare(Order.class).supplement(bounds).build().compile().candidate());
		assertEquals(java.math.BigInteger.valueOf(99999), merged.getMaxValue());
		assertEquals(java.math.BigInteger.valueOf(1000), merged.getStartValue());

		final Schema conflicting = new Schema();
		conflicting.getSequences().add(
				new dev.sqlapp.data.schemas.Sequence("order_no_seq").setIncrementBy(java.math.BigInteger.valueOf(2)));
		assertError(errors(SchemaDeclaration.builder().declare(Order.class).supplement(conflicting), null,
				ManagedScope.EMPTY), "states increment 5 but the supplemental Schema states 2");
	}

	@Test
	void undeclaredSequenceIsKeptOrDroppedWithCompleteScope() {
		final SchemaDeclarationResult first = SchemaDeclaration.builder().declare(Order.class).build().compile();
		final SchemaDeclarationResult kept = SchemaDeclaration.builder().declare(OrderWithout.class).build()
				.compile(first.candidate(), first.managedScope());
		assertNotNull(sequence(kept.candidate()));
		assertEquals(first.managedScope().sequences(), kept.managedScope().sequences());
		assertTrue(codes(kept).contains(Code.NO_LONGER_DECLARED), kept.notes().toString());

		final SchemaDeclarationResult dropped = SchemaDeclaration.builder().declare(OrderWithout.class).completeScope()
				.build().compile(kept.candidate(), kept.managedScope());
		assertNull(sequence(dropped.candidate()));
		assertTrue(dropped.managedScope().sequences().isEmpty());
		assertTrue(notes(dropped, Code.DROPPED).stream().anyMatch(n -> n.startsWith("drop sequence order_no_seq")),
				dropped.notes().toString());
		assertFalse(codes(dropped).contains(Code.NO_LONGER_EXISTS), dropped.notes().toString());
		assertNotNull(sequence(kept.candidate()), "The baseline is not modified");

		final SchemaDeclarationResult explicit = SchemaDeclaration.builder().declare(OrderWithout.class)
				.drop(SchemaDrop.sequence("ORDER_NO_SEQ")).build().compile(kept.candidate(), kept.managedScope());
		assertNull(sequence(explicit.candidate()));
		final SchemaDeclarationResult again = SchemaDeclaration.builder().declare(OrderWithout.class)
				.drop(SchemaDrop.sequence("order_no_seq")).build()
				.compile(explicit.candidate(), explicit.managedScope());
		assertTrue(codes(again).contains(Code.DROP_ALREADY_APPLIED), again.notes().toString());
	}

	@Test
	void unsafeSequenceDropsAreRejected() {
		final SchemaDeclarationResult first = SchemaDeclaration.builder().declare(OrderUsing.class).build().compile();
		assertError(
				errors(SchemaDeclaration.builder().declare(OrderUsing.class).drop(SchemaDrop.sequence("order_no_seq")),
						first.candidate(), first.managedScope()),
				"still declares it");
		assertError(errors(SchemaDeclaration.builder().declare(OrderUsingOnly.class).completeScope(), first.candidate(),
				first.managedScope()), "drop sequence order_no_seq", "still used by [orders.no]");
		// Dropping the column and the sequence together could run in the wrong order.
		assertError(errors(SchemaDeclaration.builder().declare(OrderWithout.class).completeScope(), first.candidate(),
				first.managedScope()), "in the same run that stops [orders.no]");
		// Two runs: the column first, then the sequence.
		final SchemaDeclarationResult columnDropped = SchemaDeclaration.builder().declare(Order.class).completeScope()
				.build().compile(first.candidate(), first.managedScope());
		assertNull(table(columnDropped.candidate(), "orders").getColumns().get("no"));
		final SchemaDeclarationResult sequenceDropped = SchemaDeclaration.builder().declare(OrderWithout.class)
				.completeScope().build().compile(columnDropped.candidate(), columnDropped.managedScope());
		assertNull(sequence(sequenceDropped.candidate()));

		// A sequence that no Bean declared is not managed.
		final Schema exported = (Schema) ((Catalog) first.candidate()).getSchemas().get(0).clone();
		exported.getSequences().add(new dev.sqlapp.data.schemas.Sequence("legacy_seq"));
		assertError(
				errors(SchemaDeclaration.builder().declare(OrderUsing.class).drop(SchemaDrop.sequence("legacy_seq")),
						exported, first.managedScope()),
				"drop sequence legacy_seq", "not managed");

		assertThrows(IllegalArgumentException.class,
				() -> new SchemaDrop(null, null, "orders", SchemaDrop.Kind.SEQUENCE, "s"));
		assertThrows(IllegalArgumentException.class, () -> SchemaDrop.sequence(null));
		assertEquals("drop sequence app.s", SchemaDrop.sequence("s").inSchema("app").toString());
	}

	@Test
	void sequenceGeneratesValuesOnH2() throws Exception {
		final TestDatabase database = TestDatabase.h2();
		try {
			final SchemaDeclarationResult result = SchemaDeclaration.builder().declare(H2Order.class)
					.database("H2", 2, 3).build().compile();
			final Catalog catalog = (Catalog) result.candidate();
			// The whole schema, so that the sequence is created before its table.
			database.execute(DialectResolver.getInstance().getDialect("H2", 2, 3).createSqlFactoryRegistry()
					.createSql(catalog.getSchemas().get(0), dev.sqlapp.data.db.sql.SqlType.CREATE).stream()
					.map(dev.sqlapp.data.db.sql.SqlOperation::getSqlText).toArray(String[]::new));
			final SqlappJdbcClient client = SqlappJdbcClient.builder(database).schema(catalog).build();
			client.sql("insert into ORDERS (\"id\") values (1)").update();
			client.sql("insert into ORDERS (\"id\") values (2)").update();
			assertEquals(List.of(1000L, 1005L),
					client.sql("select \"no\" from ORDERS order by \"id\"").query(Long.class).list());
		} finally {
			database.shutdown();
		}
	}

	// ---- columns generated by a sequence

	@DbTable("ORDERS")
	@DbSequence(name = "ORDER_NO_SEQ", start = 1000, startSpecified = true, increment = 5, incrementSpecified = true)
	record GeneratedOrder(@DbId int id, @DbGenerated(sequence = "ORDER_NO_SEQ") Long no) {
	}

	@DbTable("ORDERS")
	record OtherSchemaOrder(@DbId int id, @DbGenerated(sequence = "OTHER.ORDER_NO_SEQ") Long no) {
	}

	@DbTable("ORDERS")
	record UnknownSequenceOrder(@DbId int id, @DbGenerated(sequence = "MISSING_SEQ") Long no) {
	}

	@DbTable("ORDERS")
	record IdentityAndSequence(@DbId @DbGenerated(identity = true, sequence = "ORDER_NO_SEQ") Long id) {
	}

	@DbTable("ORDERS")
	record ThreePartSequence(@DbId int id, @DbGenerated(sequence = "A.B.C") Long no) {
	}

	@DbTable("ORDERS")
	@DbSequence(name = "ORDER_NO_SEQ")
	record DefaultingOrder(@DbId int id,
			@DbGenerated(sequence = "ORDER_NO_SEQ") @DbColumn(defaultValue = "NEXT VALUE FOR ORDER_NO_SEQ") Long no) {
	}

	/**
	 * H2 without sequence preallocation, as a database where sqlapp cannot fetch
	 * values first.
	 */
	private static final class NoPreallocationH2 extends dev.sqlapp.data.db.dialect.h2.H2_220 {
		NoPreallocationH2() {
			super(() -> null);
		}

		@Override
		public boolean supportsSequencePreallocation() {
			return false;
		}
	}

	@Test
	void sequenceGeneratesThePropertyOnH2() throws Exception {
		final SchemaDeclarationResult result = SchemaDeclaration.builder().declare(GeneratedOrder.class)
				.database("H2", 2, 3).build().compile();
		final Catalog catalog = (Catalog) result.candidate();
		final Column no = catalog.getSchemas().get(0).getTables().get("ORDERS").getColumns().get("no");
		assertEquals("ORDER_NO_SEQ", no.getSequenceName());
		assertNull(no.getSequenceSchemaName());
		final TestDatabase database = TestDatabase.h2();
		try {
			database.execute(DialectResolver.getInstance().getDialect("H2", 2, 3).createSqlFactoryRegistry()
					.createSql(catalog.getSchemas().get(0), dev.sqlapp.data.db.sql.SqlType.CREATE).stream()
					.map(dev.sqlapp.data.db.sql.SqlOperation::getSqlText).toArray(String[]::new));
			final SqlappJdbcClient client = SqlappJdbcClient.builder(database).schema(catalog)
					.register(GeneratedOrder.class).build();
			final GeneratedOrder first = new GeneratedOrder(1, null);
			assertEquals(1000L, client.insert(first).generatedValuesOf(first).get("no"));
			final GeneratedOrder second = new GeneratedOrder(2, null);
			assertEquals(1005L, client.insert(second).generatedValuesOf(second).get("no"));
		} finally {
			database.shutdown();
		}
	}

	@Test
	void sequenceInAnotherSchemaKeepsItsSchema() throws Exception {
		final Catalog baseline = new Catalog();
		baseline.getSchemas().add(new Schema("PUBLIC"));
		final Schema other = new Schema("OTHER");
		other.getSequences().add(new dev.sqlapp.data.schemas.Sequence("ORDER_NO_SEQ"));
		baseline.getSchemas().add(other);
		final SchemaDeclarationResult result = SchemaDeclaration.builder().declare(OtherSchemaOrder.class)
				.defaultSchema("PUBLIC").build().compile(baseline, ManagedScope.EMPTY);
		final Catalog catalog = (Catalog) result.candidate();
		final Table orders = catalog.getSchemas().get("PUBLIC").getTables().get("ORDERS");
		assertEquals("OTHER", orders.getColumns().get("no").getSequenceSchemaName());
		assertTrue(result.managedScope().sequences().isEmpty(), "Using a sequence does not manage it");

		final TestDatabase database = TestDatabase.h2();
		try {
			database.execute("CREATE SCHEMA OTHER", "CREATE SEQUENCE OTHER.ORDER_NO_SEQ START WITH 7",
					"CREATE TABLE PUBLIC.ORDERS (\"id\" INTEGER PRIMARY KEY, \"no\" BIGINT)");
			final SqlappJdbcClient client = SqlappJdbcClient.builder(database).schema(catalog)
					.register(OtherSchemaOrder.class).build();
			final OtherSchemaOrder order = new OtherSchemaOrder(1, null);
			assertEquals(7L, client.insert(order).generatedValuesOf(order).get("no"));
		} finally {
			database.shutdown();
		}
	}

	@Test
	void sequenceReferencesAreResolvedOrRejected() {
		assertError(errors(SchemaDeclaration.builder().declare(UnknownSequenceOrder.class), null, ManagedScope.EMPTY),
				"names sequence MISSING_SEQ, which is not declared");
		assertError(errors(SchemaDeclaration.builder().declare(IdentityAndSequence.class), null, ManagedScope.EMPTY),
				"states both identity and sequence");
		assertError(errors(SchemaDeclaration.builder().declare(ThreePartSequence.class), null, ManagedScope.EMPTY),
				"use NAME or SCHEMA.NAME");

		final Catalog ambiguous = new Catalog();
		ambiguous.getSchemas().add(new Schema("PUBLIC"));
		for (final String name : List.of("X", "Y")) {
			final Schema schema = new Schema(name);
			schema.getSequences().add(new dev.sqlapp.data.schemas.Sequence("S"));
			ambiguous.getSchemas().add(schema);
		}
		assertError(errors(SchemaDeclaration.builder().declare(UnknownSequenceOrderS.class).defaultSchema("PUBLIC"),
				ambiguous, ManagedScope.EMPTY), "names sequence S, which is ambiguous", "use SCHEMA.NAME");

		// An identity column of the baseline cannot also name a sequence.
		final SchemaDeclarationResult identity = SchemaDeclaration.builder().declare(IdentityOrder.class).build()
				.compile();
		assertError(errors(SchemaDeclaration.builder().declare(GeneratedIdentityOrder.class), identity.candidate(),
				identity.managedScope()), "is an identity column and names sequence");
	}

	@DbTable("ORDERS")
	record UnknownSequenceOrderS(@DbId int id, @DbGenerated(sequence = "S") Long no) {
	}

	@DbTable("ORDERS")
	@DbSequence(name = "ORDER_NO_SEQ")
	record IdentityOrder(@DbId int id, @DbGenerated(identity = true) Long no) {
	}

	@DbTable("ORDERS")
	@DbSequence(name = "ORDER_NO_SEQ")
	record GeneratedIdentityOrder(@DbId int id, @DbGenerated(sequence = "ORDER_NO_SEQ") Long no) {
	}

	@Test
	void databaseWithoutPreallocationNeedsADefault() {
		final Catalog baseline = new Catalog();
		baseline.setProductName("H2").setProductMajorVersion(2).setProductMinorVersion(3)
				.setDialect(new NoPreallocationH2());
		assertError(errors(SchemaDeclaration.builder().declare(GeneratedOrder.class), baseline, ManagedScope.EMPTY),
				"sqlapp cannot take values from sequence ORDER_NO_SEQ before an INSERT",
				"state a defaultValue that uses it");
		final Table orders = table(SchemaDeclaration.builder().declare(DefaultingOrder.class).build()
				.compile(baseline, ManagedScope.EMPTY).candidate(), "ORDERS");
		assertEquals("ORDER_NO_SEQ", orders.getColumns().get("no").getSequenceName());
	}

	// ---- structural fingerprint

	record Versioned(@DbId int id, @DbColumn(length = 10) String name, Long revision) {
	}

	private static String structural(final EntityMapping<?> mapping) {
		return SchemaDeclaration.builder().declare(mapping).build().structuralFingerprint();
	}

	@Test
	void runtimeOnlyMetadataDoesNotChangeTheStructuralFingerprint() {
		final String plain = structural(EntityMapping.of(Versioned.class).table("ver"));
		assertEquals(plain, structural(EntityMapping.of(Versioned.class).table("ver").version("revision")),
				"A version property is runtime-only");
		assertEquals(plain, structural(EntityMapping.of(Versioned.class).table("ver")));

		// Every structural setting does change it.
		for (final EntityMapping<?> changed : List.of(EntityMapping.of(Versioned.class).table("ver2"),
				EntityMapping.of(Versioned.class).table("ver").column("name", "full_name"),
				EntityMapping.of(Versioned.class).table("ver").exclude("revision"),
				EntityMapping.of(Versioned.class).table("ver").id("id", "name"))) {
			assertNotEquals(plain, structural(changed), changed::describe);
		}
		final SchemaDeclarationResult first = SchemaDeclaration.builder()
				.declare(EntityMapping.of(Versioned.class).table("ver")).build().compile();
		final SchemaDeclarationResult versioned = SchemaDeclaration.builder()
				.declare(EntityMapping.of(Versioned.class).table("ver").version("revision")).build()
				.compile(first.candidate(), first.managedScope());
		assertEquals(xml(first.candidate()), xml(versioned.candidate()), "No schema change");
	}

	@Test
	void structuralAnnotationValuesChangeTheFingerprint() {
		final String order = SchemaDeclaration.builder().declare(Order.class).build().structuralFingerprint();
		assertEquals(order, SchemaDeclaration.builder().declare(Order.class).build().structuralFingerprint());
		assertNotEquals(order,
				SchemaDeclaration.builder().declare(Order.class).database("H2", 2, 3).build().structuralFingerprint());
		assertTrue(order.startsWith("sha256:"), order);
		assertEquals(2, SchemaDeclaration.FINGERPRINT_VERSION);
	}

	// ---- index predicates and included columns

	@DbTable("staff")
	@DbIndex(name = "ux_staff_email", properties = "email", unique = true, where = "deleted_at IS NULL")
	@DbIndex(name = "ix_staff_dept", properties = "deptId", includes = { "name", "email" })
	@DbIndex(name = "ix_staff_dept_all", properties = "deptId")
	record Staff(@DbId int id, Integer deptId, @DbColumn(length = 50) String name, @DbColumn(length = 50) String email,
			@DbColumn(scale = 6) java.time.LocalDateTime deletedAt) {
	}

	/** The keys of both indexes change; nothing else is stated. */
	@DbTable("staff")
	@DbIndex(name = "ux_staff_email", properties = { "email", "deptId" }, unique = true)
	@DbIndex(name = "ix_staff_dept", properties = { "deptId", "id" })
	record StaffRekeyed(@DbId int id, Integer deptId, @DbColumn(length = 50) String name,
			@DbColumn(length = 50) String email, @DbColumn(scale = 6) java.time.LocalDateTime deletedAt) {
	}

	@DbTable("staff")
	@DbIndex(name = "ux_staff_email", properties = "email", unique = true, noWhere = true)
	@DbIndex(name = "ix_staff_dept", properties = { "deptId", "name" }, noIncludes = true)
	record StaffCleared(@DbId int id, Integer deptId, @DbColumn(length = 50) String name,
			@DbColumn(length = 50) String email, @DbColumn(scale = 6) java.time.LocalDateTime deletedAt) {
	}

	@DbTable("staff")
	@DbIndex(name = "ux_staff_email", properties = "email", unique = true, where = "deleted_at IS NULL AND id > 0")
	record StaffNarrowed(@DbId int id, Integer deptId, @DbColumn(length = 50) String name,
			@DbColumn(length = 50) String email, @DbColumn(scale = 6) java.time.LocalDateTime deletedAt) {
	}

	@DbTable("staff")
	@DbIndex(name = "ux_staff_email", properties = "email", unique = true, where = "(deleted_at  IS NULL)")
	record StaffSameText(@DbId int id, Integer deptId, @DbColumn(length = 50) String name,
			@DbColumn(length = 50) String email, @DbColumn(scale = 6) java.time.LocalDateTime deletedAt) {
	}

	@DbTable("staff")
	@DbIndex(name = "a", properties = "deptId", where = " ")
	@DbIndex(name = "b", properties = "deptId", where = "WHERE id > 0")
	@DbIndex(name = "c", properties = "deptId", where = "id > 0", noWhere = true)
	@DbIndex(name = "d", properties = "deptId", includes = "name", noIncludes = true)
	@DbIndex(name = "e", properties = "deptId", includes = "deptId")
	@DbIndex(name = "f", properties = "deptId", includes = "missing")
	@DbIndex(name = "g", properties = "deptId", includes = { "name", "name" })
	record StaffInvalid(@DbId int id, Integer deptId, @DbColumn(length = 50) String name) {
	}

	/** Without its payload, ix_staff_dept would repeat ix_staff_dept_all. */
	@DbTable("staff")
	@DbIndex(name = "ix_staff_dept", properties = "deptId", noIncludes = true)
	record StaffRepeated(@DbId int id, Integer deptId, @DbColumn(length = 50) String name,
			@DbColumn(length = 50) String email, @DbColumn(scale = 6) java.time.LocalDateTime deletedAt) {
	}

	/**
	 * ix_staff_dept keeps the baseline payload "name, email" but makes name a key.
	 */
	@DbTable("staff")
	@DbIndex(name = "ix_staff_dept", properties = { "deptId", "name" })
	record StaffOverlap(@DbId int id, Integer deptId, @DbColumn(length = 50) String name,
			@DbColumn(length = 50) String email, @DbColumn(scale = 6) java.time.LocalDateTime deletedAt) {
	}

	@DbTable("staff")
	@DbIndex(name = "ix_one", properties = "deptId", where = "id > 0")
	@DbIndex(name = "ix_two", properties = "deptId", where = "id > 0")
	record StaffDuplicate(@DbId int id, Integer deptId) {
	}

	private static SchemaDeclaration.Builder postgres(final Class<?> type) {
		return SchemaDeclaration.builder().declare(type).database("PostgreSQL", 17, 0);
	}

	private static List<String> includes(final Index index) {
		return index.getIncludedColumns().stream().map(dev.sqlapp.data.schemas.ReferenceColumn::getName).toList();
	}

	@Test
	void predicatesAndIncludedColumnsReachTheIndexAndTheSql() {
		final SchemaDeclarationResult result = postgres(Staff.class).build().compile();
		final Table staff = table(result.candidate(), "staff");
		assertEquals("deleted_at IS NULL", staff.getIndexes().get("ux_staff_email").getWhere());
		assertEquals(List.of("email", "name"), includes(staff.getIndexes().get("ix_staff_dept")),
				"Ordered by column name");
		assertNotNull(staff.getIndexes().get("ix_staff_dept_all"), "Same keys, another payload: distinct");
		assertTrue(codes(result).contains(Code.EXPRESSION_AS_WRITTEN), result.notes()::toString);
		final String sql = staff.getDialect().createSqlFactoryRegistry()
				.createSql(staff, dev.sqlapp.data.db.sql.SqlType.CREATE).stream()
				.map(dev.sqlapp.data.db.sql.SqlOperation::getSqlText).reduce("", String::concat);
		assertTrue(sql.contains("WHERE deleted_at IS NULL"), sql);
		assertTrue(sql.contains("INCLUDE") && sql.contains("email") && sql.contains("name"), sql);
	}

	@Test
	void unstatedPredicateAndPayloadSurviveKeyChanges() {
		final SchemaDeclarationResult first = postgres(Staff.class).build().compile();
		final SchemaDeclarationResult rekeyed = postgres(StaffRekeyed.class).build().compile(first.candidate(),
				first.managedScope());
		final Table staff = table(rekeyed.candidate(), "staff");
		final Index email = staff.getIndexes().get("ux_staff_email");
		assertEquals(List.of("email", "dept_id"), email.getColumns().stream().map(c -> c.getName()).toList());
		assertEquals("deleted_at IS NULL", email.getWhere());
		assertEquals(List.of("email", "name"), includes(staff.getIndexes().get("ix_staff_dept")));

		final Table cleared = table(
				postgres(StaffCleared.class).build().compile(first.candidate(), first.managedScope()).candidate(),
				"staff");
		assertNull(cleared.getIndexes().get("ux_staff_email").getWhere());
		assertTrue(cleared.getIndexes().get("ix_staff_dept").getIncludedColumns().isEmpty());

		assertError(errors(postgres(StaffRepeated.class), first.candidate(), first.managedScope()),
				"already has the index ix_staff_dept_all");
		assertError(errors(postgres(StaffOverlap.class), first.candidate(), first.managedScope()), "ix_staff_dept",
				"[name]", "also as included columns of the baseline");
	}

	@Test
	void invalidPredicatesAndIncludedColumnsAreRejected() {
		final List<String> errors = errors(postgres(StaffInvalid.class), null, ManagedScope.EMPTY);
		assertError(errors, "@DbIndex a ", "blank where");
		assertError(errors, "@DbIndex b ", "WHERE keyword");
		assertError(errors, "@DbIndex c ", "both where and noWhere");
		assertError(errors, "@DbIndex d ", "both includes and noIncludes");
		assertError(errors, "@DbIndex e ", "also as included columns");
		assertError(errors, "@DbIndex f includes", "missing");
		assertError(errors, "@DbIndex g includes", "twice");
		assertError(errors(postgres(StaffDuplicate.class), null, ManagedScope.EMPTY), "ix_one", "ix_two");
	}

	@Test
	void databasesWithoutTheFeatureFailInsteadOfDroppingIt() {
		final List<String> errors = errors(SchemaDeclaration.builder().declare(Staff.class).database("H2", 2, 3), null,
				ManagedScope.EMPTY);
		assertError(errors, "ux_staff_email", "cannot be created on H2", "WHERE predicate");
		assertError(errors, "ix_staff_dept", "cannot be created on H2", "included columns");
		// SQL Server 2008 and later write both.
		final Table staff = table(SchemaDeclaration.builder().declare(Staff.class)
				.database("Microsoft SQL Server", 16, 0).build().compile().candidate(), "staff");
		assertEquals("deleted_at IS NULL", staff.getIndexes().get("ux_staff_email").getWhere());
	}

	@Test
	void changedPredicatesFollowTheBaselineProvenance() {
		final SchemaDeclarationResult first = postgres(Staff.class).build().compile();
		// Exported or unknown baseline: a different text is indeterminate.
		assertError(errors(postgres(StaffNarrowed.class), first.candidate(), first.managedScope()), "ux_staff_email",
				"differs from the baseline predicate");
		// The same text with other spacing keeps the baseline text.
		final SchemaDeclarationResult same = postgres(StaffSameText.class).build().compile(first.candidate(),
				first.managedScope());
		assertEquals("deleted_at IS NULL",
				table(same.candidate(), "staff").getIndexes().get("ux_staff_email").getWhere());
		// The previous reviewed candidate: the managed predicate is replaced.
		final SchemaDeclarationResult changed = postgres(StaffNarrowed.class).build().compile(first.candidate(),
				first.managedScope(), BaselineProvenance.DECLARATION_CANDIDATE);
		assertEquals("deleted_at IS NULL AND id > 0",
				table(changed.candidate(), "staff").getIndexes().get("ux_staff_email").getWhere());
		assertTrue(codes(changed).contains(Code.EXPRESSION_REPLACED), changed.notes()::toString);
	}

	@DbTable("staff")
	record StaffRenamed(@DbId int id, Integer deptId, @DbColumn(length = 50) String fullName,
			@DbColumn(length = 50) String email, @DbColumn(scale = 6) java.time.LocalDateTime deletedAt) {
	}

	@Test
	void renamesFollowIncludedColumnsButNotPredicates() {
		final SchemaDeclarationResult first = postgres(Staff.class).build().compile();
		final SchemaDeclarationResult renamed = postgres(StaffRenamed.class)
				.columnRenames(ColumnRenameDeclarations
						.of(List.of(new ColumnRenameDeclaration(null, null, "staff", "name", "full_name", null))))
				.build().compile(first.candidate(), first.managedScope());
		final Table staff = table(renamed.candidate(), "staff");
		assertEquals(List.of("email", "full_name"),
				includes(staff.getIndexes().get("ix_staff_dept")).stream().sorted().toList());
		assertTrue(codes(renamed).contains(Code.EXPRESSION_ON_RENAMED_TABLE), renamed.notes()::toString);
	}
}
