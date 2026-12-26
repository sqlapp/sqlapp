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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.client.WriteEntities.Employee;
import dev.sqlapp.jdbc.client.WriteEntities.EmployeeName;
import dev.sqlapp.jdbc.client.WriteEntities.EmployeeRecord;
import dev.sqlapp.jdbc.client.WriteEntities.OrderLine;

/** Reads by primary key, and queries of types with persistence mappings. */
class EntityReadH2Test {

	/** Maps employee with renamed, joined, computed and child properties. */
	@DbTable("employee")
	public static class Person {
		private Long id;
		public String code;
		@DbColumn("name")
		public String fullName;
		public Integer deptId;
		public String note;
		@DbTransient
		public String departmentName;
		@DbTransient
		public int visits = 7;
		@DbChildren
		public List<Task> tasks = new ArrayList<>(List.of(new Task(0, 0L)));

		public Long getId() {
			return id;
		}

		public void setId(final Long id) {
			this.id = id;
		}
	}

	public static class Manager extends Person {
		public String office = "none";
	}

	@DbTable("task")
	public record Task(@DbId int taskId, Long employeeId) {
	}

	/** Never registered: only its annotations apply. */
	public record PersonView(Long id, @DbColumn("name") String fullName, @DbTransient int visits,
			@DbChildren List<Task> tasks) {
	}

	/** Each property is mapped to the column that has the other one's name. */
	public record Swapped(@DbColumn("code") String name, @DbColumn("name") String code) {
	}

	public record SameColumn(@DbColumn("name") String first, @DbColumn("name") String second) {
	}

	@DbTable("employee")
	public static class FinalName {
		public Long id;
		public final String name = "fixed";
		@DbTransient
		public String other;
	}

	@DbTable("employee")
	public record PrimitiveDept(Long id, String code, int deptId) {
	}

	@DbTable("log")
	public record Log(String message) {
	}

	private TestDatabase database;
	private SqlappJdbcClient jdbc;

	TestDatabase database() throws Exception {
		return TestDatabase.h2();
	}

	@BeforeEach
	void before() throws Exception {
		database = database();
		final var catalog = WriteFixture.catalog();
		final var tables = catalog.getSchemas().get(0).getTables();
		final Table task = new Table("task");
		task.getColumns().add(new dev.sqlapp.data.schemas.Column("task_id")
				.setDataType(dev.sqlapp.data.db.datatype.DataType.INT).setNotNull(true));
		task.getColumns().add(new dev.sqlapp.data.schemas.Column("employee_id")
				.setDataType(dev.sqlapp.data.db.datatype.DataType.BIGINT));
		task.setPrimaryKey("pk_task", task.getColumns().get("task_id"));
		tables.add(task);
		task.getConstraints().addForeignKeyConstraint("fk_task", task.getColumns().get("employee_id"),
				tables.get("employee").getColumns().get("id"));
		final Table log = new Table("log");
		log.getColumns().add(new dev.sqlapp.data.schemas.Column("message")
				.setDataType(dev.sqlapp.data.db.datatype.DataType.VARCHAR).setLength(20));
		tables.add(log);
		jdbc = SqlappJdbcClient
				.builder(database).schema(catalog).register(Employee.class, EmployeeRecord.class, EmployeeName.class,
						OrderLine.class, Person.class, Task.class, FinalName.class, PrimitiveDept.class, Log.class)
				.build();
		WriteFixture.create(database, jdbc.dialect(), catalog);
		jdbc.batchInsert(
				List.of(new Employee(null, "E1", "Alice", 10, null), new Employee(null, "E2", "Bob", null, "x")));
		jdbc.batchInsert(List.of(new OrderLine(1, 1, "pen", 2), new OrderLine(1, 2, "ink", null)));
		database.preparedSql.clear();
	}

	@AfterEach
	void after() throws Exception {
		database.shutdown();
	}

	private long id(final String code) {
		return jdbc.sql("SELECT id FROM \"employee\" WHERE \"code\" = /*code*/'x'".replace(" id ", " \"id\" "))
				.param("code", code).query(Long.class).single();
	}

	private SqlStatement employees(final String columns) {
		return jdbc.sql("SELECT " + columns + " FROM \"employee\" e ORDER BY e.\"code\"");
	}

	// ---- find ------------------------------------------------------------------

	@Test
	void findReadsTheMappedColumnsOfOneRow() {
		final long id = id("E1");
		database.preparedSql.clear();

		final Employee bean = jdbc.find(Employee.class, id).orElseThrow();
		assertEquals("Alice", bean.getName());
		assertEquals(10, bean.getDeptId());
		assertNull(bean.getNote());
		assertEquals(new EmployeeRecord(id, "E1", "Alice", 10, null), jdbc.find(EmployeeRecord.class, id).get());
		assertEquals("Alice", jdbc.find(EmployeeName.class, id).get().displayName);

		assertEquals(3, database.preparedSql.size());
		assertTrue(!database.preparedSql.get(2).contains("note"), database.preparedSql.get(2));
		assertEquals(database.opened.get(), database.closed.get());
	}

	@Test
	void findReturnsEmptyWithoutARow() {
		assertEquals(Optional.empty(), jdbc.find(Employee.class, -1));
		assertEquals(Optional.empty(), jdbc.find(OrderLine.class, Map.of("orderId", 1, "lineNo", 3)));
	}

	@Test
	void findTakesACompositeKeyByPropertyName() {
		assertEquals(new OrderLine(1, 2, "ink", null),
				jdbc.find(OrderLine.class, Map.of("lineNo", 2, "orderId", "1")).get());
		assertTrue(jdbc.find(Employee.class, Map.of("id", id("E2"))).isPresent());
	}

	@Test
	void findLeavesUnmappedPropertiesAlone() {
		final Person person = jdbc.find(Person.class, id("E1")).get();
		assertEquals("Alice", person.fullName);
		assertEquals(7, person.visits);
		assertEquals(1, person.tasks.size());

		final Manager manager = jdbc.find(Manager.class, id("E1")).get();
		assertEquals("Alice", manager.fullName);
		assertEquals("none", manager.office);
	}

	@Test
	void aFoundEntityCanBeUpdated() {
		final Employee employee = jdbc.find(Employee.class, id("E2")).get();
		employee.setName("Bobby");
		jdbc.update(employee);
		final Employee again = jdbc.find(Employee.class, employee.getId()).get();
		assertEquals("Bobby", again.getName());
		assertEquals("x", again.getNote());
	}

	@Test
	void findTakesPartInTheTransaction() {
		assertThrows(IllegalStateException.class, () -> jdbc.useTransaction(tx -> {
			final Employee employee = new Employee(null, "E3", "Carol", 1, null);
			tx.insert(employee);
			assertEquals("Carol", tx.find(Employee.class, employee.getId()).get().getName());
			throw new IllegalStateException();
		}));
	}

	@Test
	void findRefusesAWrongKeyBeforeRunningSql() {
		final int opened = database.opened.get();
		assertThrows(IllegalArgumentException.class, () -> jdbc.find(Employee.class, null));
		assertThrows(IllegalArgumentException.class, () -> jdbc.find(OrderLine.class, 1));
		assertThrows(IllegalArgumentException.class, () -> jdbc.find(OrderLine.class, Map.of("orderId", 1)));
		assertThrows(IllegalArgumentException.class,
				() -> jdbc.find(OrderLine.class, Map.of("order_id", 1, "line_no", 1)));
		final Map<String, Object> withNull = new HashMap<>(Map.of("orderId", 1));
		withNull.put("lineNo", null);
		assertThrows(IllegalArgumentException.class, () -> jdbc.find(OrderLine.class, withNull));
		assertThrows(IllegalArgumentException.class, () -> jdbc.find(Employee.class, "abc"));
		assertEquals(opened, database.opened.get());
	}

	@Test
	void findRefusesANumberThatTheKeyColumnCannotHold() {
		final long other = (1L << 32) + 1;
		assertThrows(IllegalArgumentException.class,
				() -> jdbc.find(OrderLine.class, Map.of("orderId", other, "lineNo", 1)));
		assertThrows(IllegalArgumentException.class, () -> jdbc.find(Employee.class, new BigDecimal("1.5")));
		assertThrows(IllegalArgumentException.class, () -> jdbc.find(Employee.class, Double.NaN));
		assertTrue(jdbc.find(Employee.class, new BigDecimal(id("E1") + ".0")).isPresent());
	}

	@Test
	void findNeedsAMappingWithAPrimaryKey() {
		assertThrows(MappingException.class, () -> jdbc.find(PersonView.class, 1));
		assertTrue(assertThrows(MappingException.class, () -> jdbc.find(Log.class, "x")).getMessage()
				.contains("no primary key"));
		assertTrue(assertThrows(MappingException.class, () -> jdbc.find(FinalName.class, 1)).getMessage()
				.contains("name"));
	}

	@Test
	void findReportsNullForAPrimitiveProperty() {
		assertThrows(ResultMappingException.class, () -> jdbc.find(PrimitiveDept.class, id("E2")));
		assertEquals(10, jdbc.find(PrimitiveDept.class, id("E1")).get().deptId());
	}

	// ---- query -----------------------------------------------------------------

	@Test
	void queryUsesTheColumnsOfARegisteredType() {
		final List<Person> people = employees("e.*").query(Person.class).list();
		assertEquals(List.of("Alice", "Bob"), people.stream().map(p -> p.fullName).toList());
		assertNotNull(people.get(0).getId());
		assertNull(people.get(0).departmentName);
		assertEquals(7, people.get(0).visits);
		assertEquals(1, people.get(0).tasks.size());
	}

	@Test
	void queryUsesAProgrammaticMapping() {
		final SqlappJdbcClient client = SqlappJdbcClient.builder(database).schema(WriteFixture.catalog()).register(
				EntityMapping.of(PlainPerson.class).table("employee").column("title", "name").exclude("display"))
				.build();
		final PlainPerson person = client.sql("SELECT * FROM \"employee\" WHERE \"code\" = 'E1'")
				.query(PlainPerson.class).single();
		assertEquals("Alice", person.title);
		assertNull(person.display);
	}

	public static class PlainPerson {
		public Long id;
		public String code;
		public String title;
		public String display;
	}

	@Test
	void queryUsesTheAnnotationsOfAnUnregisteredType() {
		final PersonView view = employees("e.*").query(PersonView.class).list().get(0);
		assertEquals("Alice", view.fullName());
		assertEquals(0, view.visits());
		assertNull(view.tasks());
		assertEquals(List.of("E1", "E2"),
				employees("e.*").query(Swapped.class).list().stream().map(Swapped::name).toList());
	}

	@Test
	void queryFillsATransientPropertyFromItsColumn() {
		final Person person = employees("e.*, 'Sales' AS \"department_name\", 3 AS \"visits\"").query(Person.class)
				.list().get(0);
		assertEquals("Sales", person.departmentName);
		assertEquals(3, person.visits);
	}

	@Test
	void queryAcceptsAnAliasWithThePropertyName() {
		assertEquals("Alice",
				employees("e.\"id\", e.\"name\" AS \"full_name\"").query(PersonView.class).list().get(0).fullName());
		assertEquals("Alice", employees("e.\"id\", e.\"name\" AS \"label\"").mapColumn("label", "fullName")
				.query(PersonView.class).list().get(0).fullName());
	}

	@Test
	void queryNeverFillsChildrenByName() {
		assertNull(employees("e.*, 1 AS \"tasks\"").query(PersonView.class).list().get(0).tasks());
	}

	@Test
	void queryRefusesAmbiguousOrMissingColumns() {
		assertTrue(assertThrows(ResultMappingException.class,
				() -> employees("e.*, 'x' AS \"full_name\"").query(PersonView.class).list()).getMessage()
				.contains("both map to property 'fullName'"));
		assertTrue(assertThrows(ResultMappingException.class, () -> employees("e.*").query(SameColumn.class).list())
				.getMessage().contains("both mapped to column"));
		assertTrue(
				assertThrows(ResultMappingException.class, () -> employees("e.\"id\"").query(PersonView.class).list())
						.getMessage().contains("[fullName]"));
	}

	@Test
	void anExcludedPropertyKeepsItsColumn() {
		final Person person = employees("e.*").excludeProperty("fullName").query(Person.class).list().get(0);
		assertNull(person.fullName);
	}

	@Test
	void prepareNamesTheStatedColumns() {
		assertTrue(employees("e.*").query(PersonView.class).prepare().diagnostics()
				.contains("Required properties: id, fullName (column name)"));
	}
}
